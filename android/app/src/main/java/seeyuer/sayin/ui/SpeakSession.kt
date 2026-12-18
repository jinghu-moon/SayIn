package seeyuer.sayin.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.io.Closeable
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.ConfigStoreState
import seeyuer.sayin.config.PolishPreferences
import seeyuer.sayin.config.RefinementProcessing
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration
import seeyuer.sayin.asr.*
import seeyuer.sayin.data.AutoSendDestination
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.OutboxKey
import seeyuer.sayin.data.ReceptionScope
import seeyuer.sayin.data.receptionScope
import seeyuer.sayin.data.SavedSpeakingDraft
import seeyuer.sayin.data.SPEAKING_DRAFT_MAX_LENGTH
import seeyuer.sayin.data.selectedTarget
import seeyuer.sayin.data.autoSendDestination
import seeyuer.sayin.polish.*
import seeyuer.sayin.translation.*
import seeyuer.sayin.models.*
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.SayInApplication

/** One process-local speaking session, independent of any page, Activity or entry point.
 * A send ticket is deliberately ephemeral: changing visibility can never restore it.
 */
internal class SpeakSession(
    context: Context,
    initialDraft: TextFieldValue = TextFieldValue(),
    private val onDraftChanged: (TextFieldValue) -> Unit = {},
    private val capture: PunctuationInputCapture? = PunctuationInputCapture.forBuild(context),
    val recognition: RecognitionEngine = SpeechRecognition(context, onLocalDraft = capture?.let { it::record }),
    translator: Translator? = null,
    private val catalog: TranslationCatalog = TranslationCatalog.read(context),
    translationModel: TranslationModel = catalog.models.firstOrNull {
        it.id == context.userConfiguration.committed?.config?.core?.translation?.modelId
    } ?: catalog.defaultModel,
    modelStore: TranslationModelStore? = null,
    private val polishClient: (PolishConfig) -> PolishClient = { PolishClient(it) },
) : Closeable {
    private val configuration = context.userConfiguration
    private var settings by mutableStateOf(configuration.committed?.config ?: AppConfig())
    private var configurationReady by mutableStateOf(configuration.committed != null)
    private var applyingConfiguration by mutableStateOf(false)
    private var recognitionModelBeforeApply: String? = null
    private var availableRecognitionId by mutableStateOf(settings.core.asr.modelId)
    private var availableTranslationId by mutableStateOf(settings.core.translation.modelId)
    private val configurationAvailable get() = configurationReady && !applyingConfiguration
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gguf = SerialGguf()
    private val usesSharedGguf = translator == null
    private val translator = translator ?: SerialTranslator(gguf)
    val polish = PolishManager(appContext, scope)
    var polishState by mutableStateOf(PolishState()); private set
    private var polishRequest: RefinementCancellation? = null
    private var localRefinementRequest: Job? = null
    private var voiceOrigin = false
    private var typedSinceVoice = false
    private var recordingStartedEmpty = false
    // A single completed local utterance can be corrected before sending. Never infer a pair from timestamps.
    private var captureSession: Long? = null
    private val localCatalog = LocalModelCatalog(context, catalog)
    private val storage = LocalModelStorage(context, localCatalog)
    private val cloudTranslator by lazy { CloudTranslationClient() }
    private val translationApiSettings = CloudTranslationProvider.entries.filter { it.usesDedicatedKey }
        .associateWith { TranslationApiSettings(appContext, scope, it) }

    fun translationApiSettingsFor(provider: CloudTranslationProvider) = translationApiSettings[provider]
    var currentRecognitionModel by mutableStateOf(
        localCatalog.recognition.firstOrNull { it.id == settings.core.asr.modelId }
            ?: localCatalog.recognition.first { it.id == localCatalog.defaultRecognitionId },
    ); private set
    var currentTranslationModel by mutableStateOf(translationModel); private set
    private val localTranslationDirection get() = currentTranslationModel.languageProfile.resolve(
        TranslationDirection.decode(settings.core.translation.direction) ?: TranslationDirection.Default,
    )
    val cloudTranslationSelected get() = settings.core.translation.cloud
    val cloudTranslationProvider get() = settings.core.translation.provider
    private val cloudTranslationAccounts get() = settings.core.translation.accounts
    fun translationAccounts(provider: CloudTranslationProvider) =
        polish.configurations.filter { provider.endpoint(it) != null }
    fun translationAccountFor(provider: CloudTranslationProvider) = polish.configurations.firstOrNull {
        it.id == cloudTranslationAccounts[provider] && provider.endpoint(it) != null
    }
    fun translationServiceReady(provider: CloudTranslationProvider) = when {
        provider.usesDedicatedKey -> translationApiCredentialsFor(provider) != null
        else -> provider.endpoint(translationAccountFor(provider)) != null
    }

    private fun translationApiCredentialsFor(provider: CloudTranslationProvider) =
        translationApiSettingsFor(provider)?.takeUnless { it.busy }?.credentials

    suspend fun verifyTranslationService(
        provider: CloudTranslationProvider,
        account: PolishConfig?,
    ): TranslationEnd {
        val credentials = translationApiCredentialsFor(provider)
        return cloudTranslator.translate(
            provider, account, "你好，今天过得怎么样？", TranslationDirection.ChineseToEnglish, credentials,
        ).end
    }
    val translationDirection get() = translationDirectionFor(cloudTranslationSelected)
    fun translationDirectionFor(cloud: Boolean) =
        if (cloud) cloudTranslationProvider.languages.resolve(
            TranslationDirection.decode(settings.core.translation.cloudDirections[cloudTranslationProvider]) ?: TranslationDirection.Default,
        ) else localTranslationDirection
    fun translationProfileFor(cloud: Boolean) =
        if (cloud) cloudTranslationProvider.languages else currentTranslationModel.languageProfile
    val translationModels get() = catalog.models
    private var translationStore = modelStore ?: createTranslationStore(translationModel)
    val localModels = LocalModelManager(localCatalog, storage, scope,
        { !applyingConfiguration && !polishState.running }, ::refreshModels)
    var changingModel by mutableStateOf(false); private set

    private fun createTranslationStore(model: TranslationModel): TranslationModelStore {
        val directory = storage.directory(localCatalog.translation.single { it.id == model.id })
        return TranslationModelStore(appContext, model, importedFile = directory.resolve(model.fileName))
    }

    private fun refreshModels(imported: List<LocalModel>) {
        translationModelReady = translationStore.ready && availableTranslationId.let { it == null || it == currentTranslationModel.id }
        if (!applyingConfiguration && !translationModelReady && settings.core.translation.modelId == null) {
            val candidates = imported.filter { it.category == ModelCategory.Translation }
            val preferred = candidates.firstOrNull { it.id == localCatalog.defaultTranslationId } ?: candidates.firstOrNull()
            preferred?.let { setTranslationModel(it.id) }
        }
        if (!applyingConfiguration && !recognitionInstalled && settings.core.asr.modelId == null) {
            val candidates = imported.filter { it.category == ModelCategory.Recognition }
            val preferred = candidates.firstOrNull { it.id == localCatalog.defaultRecognitionId } ?: candidates.firstOrNull()
            preferred?.let { setRecognitionModel(it) }
        }
        prepareVisibleLocalModel()
    }

    val recognitionInstalled get() = (availableRecognitionId == null || availableRecognitionId == currentRecognitionModel.id) &&
        (currentRecognitionModel.id in localModels.installed || BuildConfig.LOCAL_MODEL_FIXTURES)
    private val batchRecognition get() = source == SpeakInputSource.Local && currentRecognitionModel.id != localCatalog.defaultRecognitionId
    val recordingCanFinish get() = recordingHasText || batchRecognition
    val canChangeModels get() = configurationAvailable && !busy && !requestLocked && !translation.running && !translationStopping &&
        !polishState.running && !changingModel && !localModels.busy
    val refinementProcessing get() = settings.core.polish.processing
    val selectedRefinementModelId get() = settings.core.polish.localModelId
    val selectedRefinementModel get() = localCatalog.refinement.firstOrNull {
        it.id == selectedRefinementModelId && it.id in localModels.installed
    }
    val refinementReady get() = when (refinementProcessing) {
        RefinementProcessing.Local -> selectedRefinementModel != null
        RefinementProcessing.Cloud -> polish.ready
    }
    val autoRefinementEnabled get() = refinementReady && settings.core.polish.auto

    var draft by mutableStateOf(initialDraft); private set
    var draftId by mutableStateOf(UUID.randomUUID().toString()); private set
    val source get() = settings.core.asr.source
    val lastVoiceSource get() = settings.core.asr.lastVoiceSource
    val sendMode get() = settings.core.send.mode
    val continuousDictation get() = settings.core.asr.continuous
    val localSilenceMillis get() = settings.core.asr.silenceMillis
    val autoSendSeconds get() = settings.core.send.seconds
    val appSendPolicies get() = settings.core.send.rules
    var interaction by mutableStateOf(SpeakInteraction()); private set
    var asr by mutableStateOf(RecognitionState()); private set
    var model by mutableStateOf(LocalModelPhase.Unloaded); private set
    var recordingStartedAtMillis by mutableStateOf(0L); private set
    var autoStopped by mutableStateOf(false); private set
    var recordingDurationMillis by mutableStateOf(0L); private set
    private val history = DraftHistory<SpeakingSnapshot>()
    private var historyRevision by mutableIntStateOf(0)
    private var recordingSnapshot: SpeakingSnapshot? = null
    private var recordingDurationBefore = 0L
    private var preparationGeneration = 0L
    private var sendAfterFinal: ReceptionScope? = null
    private var expectedRecognitionSession = 0L
    private val historyEnabled get() = !busy && !requestLocked && !draftRestoring && !draftStorageIssue &&
        !translation.running && !translationStopping && !translationPreparing && !polishState.running &&
        displayedDraft.composition == null
    val canUndo get() = historyRevision.let { historyEnabled && history.canUndo }
    val canRedo get() = historyRevision.let { historyEnabled && history.canRedo }
    val recordingHasText get() = recognitionHadText && asr.transcript.isNotBlank()
    var receiver by mutableStateOf(ClientState()); private set
    var secondsRemaining by mutableStateOf(SpeakInteraction.DEFAULT_DELAY_SECONDS); private set
    var preparingToRecord by mutableStateOf(false); private set
    var microphoneDenied by mutableStateOf(false)
    private var draftRemoval by mutableStateOf<DraftRemoval?>(null)
    val lastDraftRemoval get() = draftRemoval?.takeIf { it.historyRevision == historyRevision }
    var submitted by mutableStateOf<SubmittedDraft?>(null); private set
    var draftStorageIssue by mutableStateOf(false)
    var draftRestoring by mutableStateOf(false)
    private var translationState by mutableStateOf(DraftTranslation())
    /** Content revision of [translation]; every translation mutation advances it independently of [interaction]. */
    var translationRevision by mutableStateOf(0L); private set
    var translation: DraftTranslation
        get() = translationState
        private set(value) {
            if (translationState == value) return
            translationState = value
            translationRevision++
            invalidateAssist()
        }
    var translationShown by mutableStateOf(false); private set
    /** Monotonic generation of the single active insertion ticket. */
    var assistEpoch by mutableStateOf(0L); private set
    var translationModelReady by mutableStateOf(translationStore.ready); private set
    var translationStopping by mutableStateOf(false); private set
    val translationPreparing get() = changingModel || localModels.deleting != null
    val canShowCachedTranslation get() = translation.complete && translation.ticket?.let {
        it.matches(draftId, interaction.version) && it.direction == translationDirection &&
            if (cloudTranslationSelected) {
                it.modelSha256 == cloudTranslationProvider.identity(
                    translationAccountFor(cloudTranslationProvider), translationApiCredentialsFor(cloudTranslationProvider),
                )
            } else {
                it.modelSha256 == currentTranslationModel.sha256 && it.templateRevision == currentTranslationModel.templateRevision
            }
    } == true
    val canTranslateDraft get() = configurationAvailable && !busy && !requestLocked && !draftRestoring && !draftStorageIssue &&
        draft.text.isNotBlank() && draft.composition == null && !translation.running && !translationStopping && !translationPreparing &&
        !polishState.running && model !in setOf(LocalModelPhase.Loading, LocalModelPhase.Warming)
    val displayedDraft get() = if (translationShown) translation.value else draft
    val displayedSelectionRange get() = displayedDraft.let { value ->
        value.selection.takeUnless { it.collapsed }?.let { DraftAssist.selection(value.text, it.start, it.end) }
    }
    val canCopyDraftText get() = !translation.running && !translationStopping &&
        displayedDraft.text.isNotEmpty() && (displayedDraft.selection.collapsed || displayedSelectionRange != null)
    val canRemoveDraftText get() = if (!translationShown && displayedDraft.selection.collapsed) {
        !busy && !requestLocked && !draftRestoring && !translation.running && !translationStopping &&
            displayedDraft.composition == null && displayedDraft.text.isNotEmpty()
    } else {
        draftEditable && displayedDraft.text.isNotEmpty() &&
            (displayedDraft.selection.collapsed || displayedSelectionRange != null)
    }
    val sendingTranslation get() = translationShown

    val canOpenPolish get() = configurationAvailable && visible && !busy && !requestLocked && !draftRestoring && !draftStorageIssue &&
        !translation.running && !translationStopping && !translationPreparing && !polishState.running &&
        displayedDraft.composition == null && displayedDraft.text.isNotBlank() && !translationShown
    val canPolish get() = canOpenPolish && refinementReady && !changingModel &&
        (refinementProcessing == RefinementProcessing.Cloud || !localModels.busy)
    val polishConfirmationPending get() = polishState.confirmationPending
    fun suggestedPolishMode(): PolishMode = when {
        draft.selection.min != draft.selection.max -> PolishMode.Text
        voiceOrigin && !typedSinceVoice -> PolishMode.Voice
        else -> PolishMode.Text
    }

    val canSendRepresentation get() = !translationStopping && !translation.running && !translationPreparing && !polishState.running &&
        (!translationShown || translation.complete && translation.ticket!!.matches(draftId, interaction.version))
    /** The displayed draft can be edited outside the keyboard without racing another operation. */
    val draftEditable get() = visible && !busy && !requestLocked && !draftRestoring && !draftStorageIssue &&
        !translation.running && !translationStopping && !translationPreparing && !polishState.running &&
        displayedDraft.composition == null && (!translationShown || translation.complete)

    private fun newlineRange(value: TextFieldValue): TextRange? =
        DraftAssist.selection(value.text, value.selection.start, value.selection.end)?.takeIf {
            value.text.length - it.length < SPEAKING_DRAFT_MAX_LENGTH
        }

    val canInsertNewline get() = draftEditable && newlineRange(displayedDraft) != null
    val canSelectParagraph get() = draftEditable && paragraphAtCaret(displayedDraft) != null

    fun insertNewline() {
        if (!draftEditable) return
        val value = displayedDraft
        val range = newlineRange(value) ?: return
        val text = DraftAssist.compose(value.text, range, "\n")
        // A toolbar edit is a separate undo step even when the keyboard was just used.
        history.breakGroup()
        changeDisplayedDraft(TextFieldValue(text, TextRange(range.min + 1)))
        history.breakGroup()
    }

    fun toggleParagraphSelection(): Boolean {
        if (!draftEditable) return false
        val value = displayedDraft
        val range = paragraphAtCaret(value) ?: return false
        val selection = value.selection
        val next = if (selection.min == range.min && selection.max == range.max) TextRange(range.end) else range
        changeDisplayedDraft(value.copy(selection = next))
        return true
    }

    private fun paragraphAtCaret(value: TextFieldValue): TextRange? {
        val text = value.text
        var caret = value.selection.end
        if (text.getOrNull(caret - 1) == '\r' && text.getOrNull(caret) == '\n') caret--
        fun isBreak(char: Char) = char == '\n' || char == '\r' || char == '\u2029'
        var start = caret
        while (start > 0 && !isBreak(text[start - 1])) start--
        var end = caret
        while (end < text.length && !isBreak(text[end])) end++
        return TextRange(start, end).takeIf { (start until end).any { index -> !text[index].isWhitespace() } }
    }

    private val assistRepresentation get() = if (translationShown) DraftRepresentation.Translation else DraftRepresentation.Original
    private fun assistRevision(value: DraftRepresentation) =
        if (value == DraftRepresentation.Translation) translationRevision else interaction.version

    /** Captures the frozen position and advances the generation; only the newest ticket is accepted. */
    fun beginAssistInsertion(): AssistInsertion? {
        if (!draftEditable) return null
        invalidateAssist()
        val value = displayedDraft
        // A missing editable position is resolved at open time, never guessed again during insert.
        val range = DraftAssist.selection(value.text, value.selection.start, value.selection.end)
            ?: TextRange(value.text.length, value.text.length)
        val representation = assistRepresentation
        return AssistInsertion(draftId, representation, assistRevision(representation), range.min, range.max, assistEpoch)
    }

    /** Executes exactly one undoable edit. Every check and the full-result validation run before any state changes. */
    fun insertAssist(ticket: AssistInsertion, text: String): AssistInsertResult {
        if (!draftEditable) return AssistInsertResult.NotEditable
        val representation = assistRepresentation
        if (ticket.epoch != assistEpoch || ticket.representation != representation || ticket.draftId != draftId ||
            ticket.revision != assistRevision(representation)) return AssistInsertResult.Stale
        val value = displayedDraft
        val range = DraftAssist.selection(value.text, ticket.start, ticket.end) ?: return AssistInsertResult.Stale
        return insertDraftText(value, range, text)
    }

    fun pasteDraftText(text: String): AssistInsertResult {
        if (!draftEditable) return AssistInsertResult.NotEditable
        val value = displayedDraft
        val range = DraftAssist.selection(value.text, value.selection.start, value.selection.end)
            ?: return AssistInsertResult.Rejected
        return insertDraftText(value, range, text)
    }

    private fun insertDraftText(value: TextFieldValue, range: TextRange, text: String): AssistInsertResult {
        val result = DraftAssist.compose(value.text, range, text)
        if (!DraftAssist.acceptable(result)) return AssistInsertResult.Rejected
        val caret = DraftAssist.caret(range, text)
        cancelAutoSend()
        draftRemoval = null
        submitted = null
        history.breakGroup()
        record(snapshot())
        history.breakGroup()
        if (!translationShown) {
            interaction = interaction.inputChanged()
            captureSession = null
            draftId = UUID.randomUUID().toString()
            typedSinceVoice = true
            voiceOrigin = false
            invalidateTranslation()
            draft = TextFieldValue(result, TextRange(caret))
            onDraftChanged(draft)
        } else {
            translation = translation.copy(value = TextFieldValue(result, TextRange(caret)))
        }
        invalidateAssist()
        return AssistInsertResult.Inserted(caret)
    }

    /** Any edit, recording, visibility, request or translation change makes captured tickets stale. */
    fun invalidateAssist() { assistEpoch++ }
    val savedState get(): SavedSpeakingDraft {
        val request = submitted?.takeIf { it.state != "injected" }
        return SavedSpeakingDraft(draftId, draft.text, draft.selection.start, draft.selection.end,
            request?.id, request?.text, request?.state,
            translation.takeIf { it.complete }?.value?.text,
            translation.takeIf { it.complete }?.ticket?.modelSha256,
            translation.takeIf { it.complete }?.ticket?.templateRevision,
            translationShown && translation.complete, request?.translated ?: false,
            request?.hostId, request?.pairId, request?.selection,
            translation.takeIf { it.complete }?.ticket?.direction)
    }
    var onSendReady: (ReceptionScope, AutoSendDestination?) -> Unit = { _, _ -> }
    var requestMicrophoneService: ((Long) -> Unit)? = null
    private var insertion: RecognitionInsertion? = null
    private var originalDraft: TextFieldValue? = null
    private var acceptRecognition = false
    private var recognitionHadText = false
    private var recordingActionsAllowed = false
    private data class ResumeRecording(val owner: Any, val cloud: CloudConfiguration?)
    private var resumeRecording: ResumeRecording? = null
    private var recordingScope: ReceptionScope? = null
    private var recordingMode = SpeakSendMode.Manual
    val recordingUsesAutoSend get() = recordingMode == SpeakSendMode.Automatic
    private var recordingDestination: AutoSendDestination? = null
    private var finishOnSilence = false
    private var recordingSilenceMillis = LocalSilence.DefaultMillis
    private var imeDestination by mutableStateOf<AutoSendDestination?>(null)
    val waitingForImeCommit get() = imeDestination != null
    private var pendingCloud: CloudConfiguration? = null
    private var countdownJob: Job? = null
    private var translationJob: Job? = null
    private var backgroundRelease: Job? = null
    private var waitingForTranslationStop = false
    private var uiLanguage = context.resources.configuration.locales.toLanguageTags()
    private val visibleOwners = mutableSetOf<Any>()
    private val visible get() = visibleOwners.isNotEmpty()
    val busy get() = asr.busy || preparingToRecord
    val requestLocked get() = submitted?.state in setOf("saved", "accepted", "held", "executing", "review", "uncertain")

    init {
        (recognition as? SpeechRecognition)?.localArtifact = {
            currentRecognitionModel.takeIf { it.id in localModels.installed }
                ?.let { LocalVoiceArtifact(it.id, storage.directory(it)) }
        }
        (recognition as? SpeechRecognition)?.beforeLocalPrepare = this::releaseGguf
        (recognition as? SpeechRecognition)?.hotwords = {
            (context.applicationContext as? SayInApplication)?.cloudSettings?.state?.value?.profiles?.hotwords.orEmpty()
        }
        scope.launch { recognition.state.collect { result ->
            if (result.phase == RecognitionPhase.Listening && asr.phase != RecognitionPhase.Listening) recordingStartedAtMillis = SystemClock.elapsedRealtime()
            if (acceptRecognition && asr.phase == RecognitionPhase.Listening && result.phase != RecognitionPhase.Listening)
                recordingDurationMillis = recordingDurationBefore + (SystemClock.elapsedRealtime() - recordingStartedAtMillis).coerceAtLeast(0)
            asr = result
            val range = insertion
            if (acceptRecognition && range != null && result.session == expectedRecognitionSession && result.session != 0L) {
                if (result.transcript.isNotEmpty() || recognitionHadText) {
                    recognitionHadText = result.transcript.isNotEmpty()
                    val value = if (result.transcript.isEmpty()) originalDraft ?: TextFieldValue(range.original, TextRange(range.start, range.end))
                        else TextFieldValue(range.text(result.transcript), TextRange(range.cursor(result.transcript)))
                    changeDraft(value, fromRecognition = true)
                }
                if (!result.busy) {
                    acceptRecognition = false
                    if (capture != null && result.finished && result.end?.canSend == true &&
                        result.transcript.isNotBlank() && range.original.isEmpty() && source == SpeakInputSource.Local
                    ) captureSession = result.session
                    recordingSnapshot?.takeIf { it.draft.text != draft.text }?.let { record(it) }
                    recordingSnapshot = null
                    val direct = sendAfterFinal?.takeIf { result.end == RecordingEnd.Manual }
                    sendAfterFinal = null
                    autoStopped = result.finished && result.end == RecordingEnd.Silence
                    val resume = resumeRecording
                    resumeRecording = null
                    if (resume != null && result.finished && resume.owner in visibleOwners) {
                        start(resume.cloud)
                    } else if (result.finished && result.end?.canSend == true && recordingActionsAllowed &&
                        result.transcript.isNotBlank() && visible
                    ) {
                        when {
                            direct != null -> onSendReady(direct, null)
                            recordingMode == SpeakSendMode.Automatic -> completeInput(
                                recordingMode, recordingDestination, fromRecording = true,
                            )
                            else -> {
                                completeInput(SpeakSendMode.Manual)
                                if (shouldAutoPolish(recordingStartedEmpty, typedSinceVoice, autoRefinementEnabled)) {
                                    startPolish(PolishMode.Voice)
                                }
                            }
                        }
                    }
                }
            }
        } }
        scope.launch { recognition.model.collect {
            model = it
        } }
        scope.launch {
            configuration.state.collect { state ->
                val ready = state as? ConfigStoreState.Ready
                configurationReady = ready != null
                if (ready != null) applyCommittedSettings(ready.envelope.config)
                else {
                    cancelRecording()
                    cancelAutoSend()
                    invalidateTranslation()
                    cancelPolish()
                }
            }
        }
        localModels.start()
    }

    private fun applyCommittedSettings(next: AppConfig) {
        val previous = settings
        if (previous == next) return
        val old = previous.core
        val core = next.core
        settings = next
        if (old.send != core.send || old.asr != core.asr || old.translation != core.translation ||
            old.polish != core.polish || previous.accounts != next.accounts) cancelAutoSend()
        if (old.asr.source != core.asr.source && !busy) recognition.clearResult()
        if (!translation.complete && (old.translation != core.translation || previous.accounts != next.accounts)) {
            invalidateTranslation()
        }
        if (old.polish.refinementParameters() != core.polish.refinementParameters() ||
            previous.activeRefinementAccount()?.copy(name = "") != next.activeRefinementAccount()?.copy(name = "") ||
            previous.lexicon.polishHotwords != next.lexicon.polishHotwords) cancelPolish()
        if (old.polish.processing == RefinementProcessing.Local &&
            (core.polish.processing != RefinementProcessing.Local || old.polish.localModelId != core.polish.localModelId)
        ) scope.launch { gguf.release() }
        if (availableRecognitionId != core.asr.modelId) {
            availableRecognitionId = core.asr.modelId
            val id = availableRecognitionId ?: localCatalog.defaultRecognitionId
            localCatalog.recognition.firstOrNull { it.id == id }?.let { currentRecognitionModel = it }
        }
        if (availableTranslationId != core.translation.modelId) {
            availableTranslationId = core.translation.modelId
            val id = availableTranslationId ?: catalog.defaultModel.id
            catalog.models.firstOrNull { it.id == id }?.let { selected ->
                if (selected != currentTranslationModel) {
                    currentTranslationModel = selected
                    translationStore = createTranslationStore(selected)
                }
            }
            translationModelReady = translationStore.ready && id == currentTranslationModel.id
        }
        invalidateAssist()
        if (!applyingConfiguration) prepareVisibleLocalModel()
    }

    val configurationModelIds: Set<String>
        get() = buildSet {
            addAll(localModels.installed.keys)
            catalog.models.filter { it.bundled }.forEach { add(it.id) }
        }

    val configurationBusy get() = busy || changingModel || localModels.busy ||
        recognition.model.value in setOf(LocalModelPhase.Loading, LocalModelPhase.Warming) ||
        translationStopping || (!cloudTranslationSelected && (translation.running || translationJob?.isActive == true))

    fun beginConfigurationApply(): Boolean {
        if (configurationBusy || applyingConfiguration) return false
        recognitionModelBeforeApply = availableRecognitionId
        applyingConfiguration = true
        return true
    }

    private suspend fun finishConfigurationApply(committed: Boolean) {
        try {
            if (committed) {
                configuration.committed?.config?.let(::applyCommittedSettings)
                cancelAutoSend()
                invalidateTranslation()
                cancelPolish()
                invalidateAssist()
                if (recognitionModelBeforeApply != availableRecognitionId) recognition.releaseLocal()
            }
        } finally {
            applyingConfiguration = false
        }
    }

    fun finishConfigurationOperation(operation: Deferred<Result<seeyuer.sayin.config.ConfigEnvelope>>) {
        scope.launch {
            try { finishConfigurationApply(operation.await().isSuccess) }
            catch (cancelled: CancellationException) {
                finishConfigurationApply(false)
                throw cancelled
            }
        }
    }

    fun setVisible(owner: Any, value: Boolean) {
        if (value) {
            visibleOwners.add(owner)
            backgroundRelease?.cancel()
            prepareVisibleLocalModel()
        } else {
            visibleOwners.remove(owner)
            if (resumeRecording?.owner == owner) resumeRecording = null
            if (busy) recordingActionsAllowed = false
            invalidateAssist()
            cancelAutoSend()
            if (!visible) preparingToRecord = false
            if (!visible) {
                backgroundRelease?.cancel()
                backgroundRelease = scope.launch {
                    // Allows an Activity/quick-card handover to retain the same task owner.
                    delay(500)
                    if (!visible) {
                        cancelPolish(); stopTranslation(); releaseGguf()
                    }
                }
            }
        }
    }

    private fun prepareVisibleLocalModel() {
        if (configurationAvailable && visible && source == SpeakInputSource.Local && recognitionInstalled && recognition is SpeechRecognition &&
            !busy && !translationPreparing && !translation.running && !translationStopping && !polishState.running &&
            model == LocalModelPhase.Unloaded
        ) recognition.prepareLocal()
    }

    fun updateReceiver(value: ClientState) {
        val hadCountdown = interaction.countdown != null || waitingForImeCommit
        val receptionChanged = receiver.receptionScope != value.receptionScope
        if (receptionChanged) {
            recordingScope = null
            cancelAutoSend()
        }
        if (receiver.autoSendDestination != value.autoSendDestination) {
            if (!receptionChanged) cancelCountdown()
            if (hadCountdown) interaction = interaction.copy(review = DraftReview.TargetChanged)
            recordingDestination = null
        }
        receiver = value
        var request = submitted ?: return
        // Older drafts had a globally unique request id and no saved pair.
        // Restore their scope only when there is one matching ledger entry.
        if (request.hostId == null) {
            value.history.singleOrNull { it.id == request.id }?.let {
                request = request.copy(hostId = it.hostId, pairId = it.deviceId)
                submitted = request
            }
        }
        val selected = value.selectedTarget
        if (request.hostId != null && selected != null &&
            (request.hostId != selected.hostId || request.pairId != selected.pairId)) {
            submitted = null
            if (draftId == request.id) renewDraftId()
            invalidateAssist()
            return
        }
        val rejectedScope = value.rejectedDraftScope
        if (value.rejectedDraft == request.id && request.hostId == rejectedScope?.hostId &&
            request.pairId == rejectedScope?.pairId) {
            submitted = request.copy(state = "failed")
            if (submitted != request) invalidateAssist()
            return
        }
        val item = value.history.singleOrNull {
            it.key == request.key
        } ?: return
        submitted = request.copy(state = item.state, reason = item.reason)
        if (submitted != request) invalidateAssist()
        if (item.state == "injected" && request.state != "injected") { history.clear(); historyRevision++; draftRemoval = null }
        if (item.state == "injected" && request.selection != null) {
            captureSession = null
            if (request.state != "injected" && draftId == request.id) removeSentSelection(request, request.selection)
            return
        }
        if (item.state == "injected" && request.translated && draftId == request.id) {
            captureSession = null
            // Retaining the original must not retain an already consumed request identity after restart.
            renewDraftId()
        }
        if (item.state == "injected" && !request.translated && draftId == request.id && draft.text == request.text) {
            captureSession?.let { capture?.recordSent(it, request.text) }
            changeDraft(TextFieldValue(), fromRecognition = true)
            recordingDurationMillis = 0L
        }
    }

    private fun removeSentSelection(request: SubmittedDraft, selection: IntRange) {
        val source = if (request.translated) translation.value.text else draft.text
        if (selection.last >= source.length || source.substring(selection) != request.text) {
            renewDraftId()
            return
        }
        val remaining = TextFieldValue(source.removeRange(selection), TextRange(selection.first))
        if (request.translated) {
            translation = translation.copy(value = remaining)
            renewDraftId()
        } else {
            changeDraft(remaining, fromRecognition = true)
            if (remaining.text.isEmpty()) recordingDurationMillis = 0L
        }
    }

    fun restore(saved: SavedSpeakingDraft) {
        captureSession = null
        invalidateTranslation(); cancelAutoSend(); history.clear(); historyRevision++; draftId = saved.id
        voiceOrigin = false; typedSinceVoice = saved.text.isNotBlank()
        polishState = PolishState()
        draft = TextFieldValue(saved.text, TextRange(saved.start, saved.end))
        if (saved.translationText != null) {
            translation = DraftTranslation(TranslationTicket(UUID.randomUUID().toString(), draftId, interaction.version, draft.text,
                checkNotNull(saved.translationModelSha256), checkNotNull(saved.translationTemplate),
                saved.translationDirection ?: TranslationDirection.ChineseToEnglish), TextFieldValue(saved.translationText), end = TranslationEnd.Complete)
            translationShown = saved.translationShown
        }
        submitted = saved.requestId?.let {
            SubmittedDraft(it, saved.requestText.orEmpty(), saved.requestState ?: "saved",
                saved.requestTranslated, hostId = saved.requestHostId, pairId = saved.requestPairId,
                selection = saved.requestSelection)
        }
        // The ledger, not this snapshot, remains authoritative about execution.
        updateReceiver(receiver)
        invalidateAssist()
    }

    fun changeDraft(value: TextFieldValue, fromRecognition: Boolean = false) {
        if (draft == value || !fromRecognition && (requestLocked || draftRestoring)) return
        if (!fromRecognition) autoStopped = false
        if (!fromRecognition && value.text != draft.text) {
            if (!requestLocked) submitted = null
            val composing = draft.composition != null || value.composition != null
            record(snapshot(), if (composing) "composition" else if (value.text.length < draft.text.length) "delete" else "edit",
                composing = draft.composition != null)
        }
        if (value.text != draft.text) {
            // A full replacement has no unchanged prefix or suffix to tie it to the spoken draft.
            if (captureSession != null && (value.text.isBlank() || draft.selection.length == draft.text.length ||
                    draft.text.firstOrNull() != value.text.firstOrNull() && draft.text.lastOrNull() != value.text.lastOrNull())
            ) captureSession = null
            invalidateTranslation()
            if (fromRecognition && recordingStartedEmpty) {
                voiceOrigin = true
                typedSinceVoice = false
            } else if (!fromRecognition) {
                voiceOrigin = false
                typedSinceVoice = true
            }
        }
        if (!fromRecognition) { cancelAutoSend(); if (asr.busy) cancelRecording(restore = false) }
        if (value.text != draft.text) {
            interaction = interaction.inputChanged()
            draftId = UUID.randomUUID().toString()
        }
        val compositionEnded = draft.composition != null && value.composition == null
        draft = value
        if (compositionEnded) history.breakGroup()
        if (!fromRecognition) draftRemoval = null
        onDraftChanged(value)
        invalidateAssist()
    }

    fun selectSource(value: SpeakInputSource) {
        if (!configurationAvailable || busy || requestLocked || value == source) return
        stopTranslation()
        cancelAutoSend()
        configuration.updateCore { core -> core.copy(asr = core.asr.copy(
            source = value, lastVoiceSource = if (value.isRecognition) value else core.asr.lastVoiceSource,
        )) }
    }

    fun changeSendMode(value: SpeakSendMode) {
        if (!configurationAvailable || busy || requestLocked) return
        cancelAutoSend()
        configuration.updateCore { it.copy(send = it.send.copy(mode = value)) }
    }

    fun changeContinuousDictation(value: Boolean) {
        if (!configurationAvailable || busy || requestLocked) return
        cancelAutoSend()
        configuration.updateCore { it.copy(asr = it.asr.copy(continuous = value)) }
    }

    fun changeLocalSilenceMillis(value: Int) {
        if (!configurationAvailable || busy || requestLocked || value !in LocalSilence.options) return
        configuration.updateCore { it.copy(asr = it.asr.copy(silenceMillis = value)) }
    }

    fun changeAutoSendSeconds(value: Int) {
        if (!configurationAvailable || busy || requestLocked) return
        val clamped = value.coerceIn(SpeakInteraction.MIN_DELAY_SECONDS, SpeakInteraction.MAX_DELAY_SECONDS)
        if (clamped == autoSendSeconds) return
        cancelAutoSend()
        configuration.updateCore { it.copy(send = it.send.copy(seconds = clamped)) }
    }

    /** Per-app rules are a local delivery preference, never a target/authorization boundary. */
    fun setAppSendPolicy(application: String, policy: AppSendPolicy) {
        if (!configurationAvailable || application.isBlank()) return
        cancelAutoSend()
        configuration.updateCore { core ->
            val rules = if (policy == AppSendPolicy.Inherit) core.send.rules - application else core.send.rules + (application to policy)
            core.copy(send = core.send.copy(rules = rules))
        }
    }

    fun clearAppSendPolicies() {
        if (!configurationAvailable || appSendPolicies.isEmpty()) return
        cancelAutoSend()
        configuration.updateCore { it.copy(send = it.send.copy(rules = emptyMap())) }
    }

    val currentAppSendPolicy: AppSendPolicy
        get() = receiver.foregroundApplication?.name?.let { appSendPolicies[it] } ?: AppSendPolicy.Inherit

    /** The current rule only picks auto/manual delivery; scope and target validation still run at send time. */
    fun effectiveSendMode(): SpeakSendMode =
        when (currentAppSendPolicy) {
            AppSendPolicy.Automatic -> SpeakSendMode.Automatic
            AppSendPolicy.Manual -> SpeakSendMode.Manual
            AppSendPolicy.Inherit -> sendMode
        }

    fun start(cloud: CloudConfiguration?, holdToSpeak: Boolean = false) {
        if (!configurationAvailable || !visible || busy || translationPreparing || requestLocked || draftRestoring || !source.isRecognition || (source == SpeakInputSource.Cloud && cloud == null)) return
        if (source == SpeakInputSource.Local && recognition is SpeechRecognition && !recognitionInstalled) return
        val mustStopTranslation = source == SpeakInputSource.Cloud || translation.running || translationStopping ||
            localRefinementRequest?.isActive == true
        autoStopped = false
        cancelPolish()
        invalidateAssist()
        recordingStartedEmpty = draft.text.isBlank()
        captureSession = null
        recordingSnapshot = snapshot()
        invalidateTranslation(); cancelAutoSend(); draftRemoval = null; submitted = null; recordingActionsAllowed = true
        history.breakGroup(); recordingDurationBefore = recordingDurationMillis
        val generation = ++preparationGeneration
        val selection = draft.selection
        originalDraft = draft.copy(composition = null)
        insertion = RecognitionInsertion(draft.text, selection.min, selection.max)
        recordingScope = receiver.receptionScope
        recordingMode = effectiveSendMode()
        recordingDestination = receiver.autoSendDestination
        finishOnSilence = RecordingEndpointPolicy.finishOnSilence(holdToSpeak, continuousDictation)
        recordingSilenceMillis = localSilenceMillis
        pendingCloud = if (source == SpeakInputSource.Cloud) cloud else null
        preparingToRecord = true
        waitingForTranslationStop = mustStopTranslation
        if (mustStopTranslation) {
            scope.launch {
                releaseGguf()
                if (generation != preparationGeneration) return@launch
                waitingForTranslationStop = false
                requestRecording()
            }
        } else requestRecording()
    }

    private fun requestRecording() {
        if (waitingForTranslationStop) return
        if (!preparingToRecord || !visible) { preparingToRecord = false; return }
        requestMicrophoneService?.invoke(preparationGeneration) ?: startPreparedRecording(preparationGeneration)
    }

    /** Called only after Android has accepted the microphone foreground service. */
    fun startPreparedRecording(generation: Long): Boolean {
        if (!configurationAvailable || generation != preparationGeneration || !preparingToRecord || !visible) return false
        preparingToRecord = false; recognitionHadText = false; acceptRecognition = true
        recognition.start(pendingCloud, autoFinish = finishOnSilence, localSilenceMillis = recordingSilenceMillis)
        expectedRecognitionSession = recognition.state.value.session
        pendingCloud = null
        return true
    }

    fun microphoneServiceFailed(generation: Long) {
        if (generation != preparationGeneration || !preparingToRecord) return
        preparingToRecord = false
        acceptRecognition = false
        asr = asr.copy(issue = RecognitionIssue.Microphone)
    }
    fun resumeAfterFinal(owner: Any, cloud: CloudConfiguration?) {
        if (owner !in visibleOwners || requestLocked || asr.phase != RecognitionPhase.Finishing) return
        cancelAutoSend()
        recordingActionsAllowed = false
        resumeRecording = ResumeRecording(owner, cloud)
    }

    fun finishRecording(andSend: Boolean = false) {
        if (asr.phase != RecognitionPhase.Listening) return
        invalidateAssist()
        sendAfterFinal = recordingScope?.takeIf {
            andSend && recordingMode == SpeakSendMode.Manual && recordingCanFinish && visible &&
                it == receiver.receptionScope
        }
        recognition.finish()
    }

    fun cancelRecording(restore: Boolean = true) {
        invalidateAssist()
        autoStopped = false
        resumeRecording = null
        acceptRecognition = false; recordingActionsAllowed = false; preparingToRecord = false; pendingCloud = null
        preparationGeneration++; waitingForTranslationStop = false
        cancelAutoSend(); recognition.cancel()
        if (restore) recordingSnapshot?.let { restoreSnapshot(it) }
        recordingSnapshot = null; insertion = null; originalDraft = null
    }

    fun draftTextToCopy(): String? {
        if (!canCopyDraftText) return null
        val value = displayedDraft
        val range = displayedSelectionRange
        return if (range == null) value.text else value.text.substring(range.min, range.max)
    }

    fun removeDraftText() {
        if (!canRemoveDraftText) return
        val value = displayedDraft
        if (!translationShown && value.selection.collapsed) {
            clearDraft()
            return
        }
        val range = displayedSelectionRange ?: TextRange(0, value.text.length)
        history.breakGroup()
        changeDisplayedDraft(TextFieldValue(value.text.removeRange(range.min, range.max), TextRange(range.min)))
        history.breakGroup()
        draftRemoval = DraftRemoval(selectionOnly = !value.selection.collapsed, historyRevision = historyRevision)
    }

    fun clearDraft() {
        if (busy || requestLocked || draftRestoring) return
        cancelPolish()
        val hadText = draft.text.isNotEmpty()
        history.breakGroup()
        changeDraft(TextFieldValue()); recordingDurationMillis = 0L
        history.breakGroup()
        draftRemoval = if (hadText) DraftRemoval(selectionOnly = false, historyRevision = historyRevision) else null
        submitted = null
        voiceOrigin = false; typedSinceVoice = false
        polishState = PolishState()
        invalidateAssist()
    }
    fun undoDraftRemoval() { if (lastDraftRemoval != null) undo() }
    fun undo() {
        if (canUndo) history.undo(snapshot())?.let {
            restoreSnapshot(it); historyRevision++
            polishState = polishState.copy(confirmationPending = false)
        }
    }
    fun redo() {
        if (canRedo) history.redo(snapshot())?.let {
            restoreSnapshot(it); historyRevision++
            polishState = polishState.copy(confirmationPending = false)
        }
    }
    fun startPolish(mode: PolishMode, targetLanguage: String? = null,
                    translateStyle: PolishTranslateStyle? = null) {
        if (!canPolish) return
        val committed = configuration.committed?.config ?: return
        val config = committed.activeRefinementAccount()
        val local = if (committed.core.polish.processing == RefinementProcessing.Local) {
            selectedRefinementModel?.takeIf { it.id == committed.core.polish.localModelId }
        } else null
        if (config == null && local == null) return
        val selection = draft.selection
        val selected = selection.min != selection.max
        val start = if (selected) selection.min else 0
        val end = if (selected) selection.max else draft.text.length
        if (start !in 0..end || end > draft.text.length) return
        val sourceText = draft.text.substring(start, end)
        if (sourceText.isBlank()) return
        val source = when {
            selected -> PolishSource.Selection
            voiceOrigin && !typedSinceVoice -> PolishSource.Speech
            voiceOrigin && typedSinceVoice -> PolishSource.Mixed
            else -> PolishSource.Ime
        }
        val prepared = RefinementRequest.prepare(sourceText, mode, source, targetLanguage, translateStyle,
            receiver.foregroundApplication?.name, committed.core.polish, committed.lexicon.polishHotwords) ?: run {
            val reason = committed.core.polish.refinementPreferenceProblem(committed.lexicon.polishHotwords)
            polishState = polishState.copy(outcome = PolishOutcome.Failure(reason ?: PolishFailure.InvalidResponse))
            return
        }
        cancelAutoSend()
        val ticket = PolishTicket(draftId, interaction.version, start, end, sourceText)
        val cancellation = RefinementCancellation()
        val progress = MutableStateFlow<GgufProgress?>(null)
        val localBackend = local?.let { entry ->
            val model = localCatalog.refinementModels.single { it.id == entry.id }
            LocalRefinementBackend(gguf, model, storage.directory(entry).resolve(model.fileName),
                recognition::releaseLocal, { progress.value = it })
        }
        val backend = localBackend ?: polish.cloudBackend(checkNotNull(config), polishClient)
        polishRequest = cancellation
        polishState = polishState.copy(running = true, outcome = null, preview = null, progress = null)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val previews = Channel<String>(Channel.CONFLATED)
            val progressJob = launch {
                progress.collect {
                    if (polishRequest === cancellation) polishState = polishState.copy(progress = it)
                }
            }
            val previewJob = launch {
                for (preview in previews) {
                    if (polishRequest === cancellation) polishState = polishState.copy(preview = preview.ifEmpty { null })
                    delay(50)
                }
            }
            val result = try {
                backend.run(prepared, cancellation) { previews.trySend(it) }
            } catch (cancelled: CancellationException) {
                if (polishRequest === cancellation) cancelPolish()
                throw cancelled
            } catch (_: Exception) {
                RefinementResult.Failed(PolishFailure.Unknown)
            } finally {
                previews.cancel()
                previewJob.cancel()
                progressJob.cancel()
            }
            if (polishRequest !== cancellation || cancellation.cancelled || !isActive) return@launch
            polishRequest = null
            polishState = polishState.copy(running = false, preview = null, progress = null)
            val current = configuration.committed?.config
            if (current == null || !visible || !ticket.matches(draftId, interaction.version) ||
                draft.selection != selection || draft.composition != null ||
                ticket.start !in 0..ticket.end || ticket.end > draft.text.length ||
                draft.text.substring(ticket.start, ticket.end) != ticket.sourceText ||
                current.core.polish.refinementParameters() != committed.core.polish.refinementParameters() ||
                current.lexicon.polishHotwords != committed.lexicon.polishHotwords ||
                current.activeRefinementAccount()?.copy(name = "") != config?.copy(name = "")
            ) {
                polishState = polishState.copy(outcome = PolishOutcome.Cancelled)
                return@launch
            }
            when (result) {
                is RefinementResult.Completed -> {
                    if (localBackend != null && !localBackend.matchesLoadedFile()) {
                        polishState = polishState.copy(outcome = PolishOutcome.Failure(PolishFailure.ModelUnavailable))
                        return@launch
                    }
                    val original = draft.text
                    if (original.length - (ticket.end - ticket.start) + result.text.length > SPEAKING_DRAFT_MAX_LENGTH) {
                        polishState = polishState.copy(outcome = PolishOutcome.Failure(PolishFailure.TooLarge))
                        return@launch
                    }
                    if (result.text == ticket.sourceText) {
                        polishState = polishState.copy(outcome = PolishOutcome.NoChange)
                        return@launch
                    }
                    val next = original.replaceRange(ticket.start, ticket.end, result.text)
                    val caret = ticket.start + result.text.length
                    captureSession = null
                    history.breakGroup()
                    changeDraft(TextFieldValue(next, TextRange(caret)))
                    history.breakGroup()
                    polishState = PolishState(
                        outcome = PolishOutcome.Success(mode, result.durationMillis),
                        confirmationPending = true, originalText = original, resultText = next,
                    )
                }
                is RefinementResult.Failed -> polishState = polishState.copy(outcome = PolishOutcome.Failure(result.reason))
            }
        }
        if (localBackend != null) localRefinementRequest = job
        job.start()
    }

    fun cancelPolish() {
        if (!polishState.running) return
        polishRequest?.cancel()
        polishRequest = null
        polishState = polishState.copy(running = false, outcome = PolishOutcome.Cancelled, preview = null, progress = null)
    }

    private fun snapshot() = SpeakingSnapshot(draft.copy(composition = null),
        translation.takeIf { it.complete }?.let { it.copy(value = it.value.copy(composition = null)) } ?: DraftTranslation(), translationShown && translation.complete, recordingDurationMillis)
    private fun record(value: SpeakingSnapshot, kind: String? = null, composing: Boolean = false) {
        history.record(value, kind, SystemClock.elapsedRealtime(), composing); historyRevision++
    }
    private fun restoreSnapshot(value: SpeakingSnapshot) {
        captureSession = null
        cancelAutoSend(); invalidateTranslation(); draftRemoval = null
        interaction = interaction.inputChanged(); draftId = UUID.randomUUID().toString()
        polishState = polishState.copy(confirmationPending = false)
        voiceOrigin = false; typedSinceVoice = value.draft.text.isNotBlank()
        draft = value.draft; recordingDurationMillis = value.duration
        translation = value.translation.let { old -> old.copy(ticket = old.ticket?.copy(
            id = UUID.randomUUID().toString(), draftId = draftId, version = interaction.version)) }
        translationShown = value.translationShown
        onDraftChanged(draft)
        invalidateAssist()
    }
    fun edit() { cancelAutoSend(); interaction = interaction.edit() }
    private fun cancelCountdown() {
        imeDestination = null
        countdownJob?.cancel()
        countdownJob = null
        interaction = interaction.cancelCountdown()
    }

    fun cancelAutoSend() {
        sendAfterFinal = null
        recordingDestination = null
        cancelCountdown()
    }

    fun requestAutoSend() {
        cancelAutoSend()
        if (!canPrepareSend ||
            polishState.confirmationPending || effectiveSendMode() != SpeakSendMode.Automatic) return
        val destination = receiver.autoSendDestination
        if (displayedDraft.composition != null && destination != null) imeDestination = destination
        else completeInput(SpeakSendMode.Automatic, destination)
    }

    fun cancelImeSend() {
        imeDestination = null
    }

    fun completeInput(
        mode: SpeakSendMode = effectiveSendMode(),
        destination: AutoSendDestination? = receiver.autoSendDestination,
        fromRecording: Boolean = false,
    ) {
        cancelAutoSend()
        if (!canPrepareSend || !configurationAvailable && mode == SpeakSendMode.Automatic) return
        if (fromRecording && translationShown) return
        // An AI-rewritten draft may be sent by an explicit user action, but must never
        // re-enter the automatic countdown without that action.
        val effectiveMode = if (mode == SpeakSendMode.Automatic && polishState.confirmationPending) SpeakSendMode.Manual else mode
        val value = displayedDraft
        val currentDestination = destination?.takeIf { it == receiver.autoSendDestination }
        interaction = interaction.finish(value.text, value.composition != null, effectiveMode, currentDestination,
            SystemClock.elapsedRealtime(), autoSendSeconds * 1000L)
        invalidateAssist()
        val ticket = interaction.countdown ?: return
        countdownJob = scope.launch {
            while (visible && interaction.countdown == ticket) {
                if (applyingConfiguration) {
                    delay(25)
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val current = displayedDraft
                if (!ticket.matches(current.text, interaction.version, current.composition != null, receiver.autoSendDestination)) {
                    cancelCountdown()
                    return@launch
                }
                secondsRemaining = ticket.secondsRemaining(now)
                val consumed = interaction.consumeDue(current.text, current.composition != null, receiver.autoSendDestination, now)
                if (consumed != null) {
                    interaction = consumed
                    countdownJob = null
                    onSendReady(ticket.destination.scope, ticket.destination)
                    return@launch
                }
                delay(minOf(100, ticket.deadlineMillis - now))
            }
        }
    }

    private val canPrepareSend get() = visible && !busy && !requestLocked && !draftRestoring &&
        !draftStorageIssue && canSendRepresentation

    val canSendSelection get() = canPrepareSend && receiver.receptionScope != null &&
        displayedDraft.let { value ->
            !value.selection.collapsed && value.composition == null &&
                validSendText(value.text.substring(value.selection.min, value.selection.max))
        }

    private fun validSendText(text: String): Boolean =
        text.isNotBlank() && runCatching { seeyuer.sayin.data.normalizedText(text) }.isSuccess

    fun markSubmitted(
        expectedScope: ReceptionScope? = receiver.receptionScope,
        destination: AutoSendDestination? = null,
        latestReceiver: ClientState = receiver,
        selectionOnly: Boolean = false,
    ): Boolean {
        val value = displayedDraft
        if (!canPrepareSend || expectedScope == null || expectedScope != receiver.receptionScope ||
            expectedScope != latestReceiver.receptionScope ||
            destination != null && (destination != receiver.autoSendDestination || destination != latestReceiver.autoSendDestination) ||
            value.composition != null) return false
        if (selectionOnly && (value.selection.collapsed || destination != null)) return false
        val selection = if (selectionOnly) value.selection.min until value.selection.max else null
        val text = if (selection != null) value.text.substring(selection) else value.text
        if (!validSendText(text)) return false
        if (!selectionOnly) polishState = polishState.copy(confirmationPending = false)
        if (submitted != null) renewDraftId()
        val target = receiver.selectedTarget
        cancelAutoSend()
        submitted = SubmittedDraft(draftId, text, translated = sendingTranslation,
            hostId = target?.hostId, pairId = target?.pairId, selection = selection)
        invalidateAssist()
        return true
    }

    private fun renewDraftId() {
        draftId = UUID.randomUUID().toString()
        translation.ticket?.let { translation = translation.copy(ticket = it.copy(draftId = draftId)) }
    }

    fun toggleTranslation() {
        if (!translation.running && !canTranslateDraft) return
        when {
            translation.running -> stopTranslation()
            translationShown || canShowCachedTranslation -> {
                cancelAutoSend(); translationShown = !translationShown; invalidateAssist()
            }
            else -> translateDraft()
        }
    }

    fun changeDisplayedDraft(value: TextFieldValue) {
        val committedDestination = imeDestination.takeIf { displayedDraft.composition != null && value.composition == null }
        if (!translationShown) {
            changeDraft(value)
            committedDestination?.let { completeInput(SpeakSendMode.Automatic, it) }
            return
        }
        if (!translation.complete || requestLocked || draftRestoring) return
        if (value.text != translation.value.text) {
            detachTranslatedSelectionRequest()
            record(snapshot(),
                if (value.composition != null || translation.value.composition != null) "translated-composition" else "translated-edit",
                composing = translation.value.composition != null)
        }
        val compositionEnded = translation.value.composition != null && value.composition == null
        cancelAutoSend(); translation = translation.copy(value = value)
        if (compositionEnded) history.breakGroup()
        committedDestination?.let { completeInput(SpeakSendMode.Automatic, it) }
    }

    fun translateDraft() {
        if (!canTranslateDraft) return
        cancelAutoSend()
        val provider = cloudTranslationProvider.takeIf { cloudTranslationSelected }
        val account = provider?.let(::translationAccountFor)
        val credentials = provider?.let(::translationApiCredentialsFor)
        val cloudIdentity = provider?.identity(account, credentials)
        if (provider != null && cloudIdentity == null) {
            translation = DraftTranslation(end = TranslationEnd.CloudNotConfigured)
            translationShown = false
            return
        }
        detachTranslatedSelectionRequest()
        val before = snapshot()
        val model = currentTranslationModel
        val store = translationStore
        val ticket = TranslationTicket(UUID.randomUUID().toString(), draftId, interaction.version, draft.text,
            cloudIdentity ?: model.sha256,
            provider?.model ?: model.templateRevision, translationDirection)
        translation = DraftTranslation(ticket = ticket, running = true)
        translationShown = false
        translationJob = scope.launch {
            val updates = MutableStateFlow<TranslationProgress?>(null)
            val observer = launch {
                updates.collect { update ->
                    if (translation.running && translation.accepts(ticket.id, draftId, interaction.version)) {
                        translation = translation.copy(progress = update)
                    }
                }
            }
            try {
                val result = if (provider != null) {
                    cloudTranslator.translate(provider, account, ticket.source, ticket.direction, credentials)
                } else {
                    recognition.releaseLocal()
                    translateLocally(store, model, ticket) { updates.value = it }
                }
                if (translation.running && translation.accepts(ticket.id, draftId, interaction.version)) {
                    if (provider != null && cloudIdentity != provider.identity(
                            translationAccountFor(provider), translationApiCredentialsFor(provider),
                        )
                    ) {
                        translation = DraftTranslation(end = TranslationEnd.Cancelled)
                        return@launch
                    }
                    translation = translation.copy(running = false, end = result.end,
                        value = TextFieldValue(if (result.end == TranslationEnd.Complete) result.text else ""))
                    translationShown = translation.complete
                    if (translation.complete) record(before)
                    if (provider == null && model == currentTranslationModel &&
                        (result.end == TranslationEnd.ModelMissing || result.end == TranslationEnd.Integrity)
                    ) translationModelReady = false
                }
            } catch (cancelled: CancellationException) {
                if (translation.running && translation.ticket?.id == ticket.id) {
                    translation = DraftTranslation(end = TranslationEnd.Cancelled); translationShown = false
                }
                throw cancelled
            } catch (_: Exception) {
                if (translation.running && translation.accepts(ticket.id, draftId, interaction.version)) {
                    translation = DraftTranslation(end = TranslationEnd.Error); translationShown = false
                }
            } finally { observer.cancel(); if (translation.ticket?.id == ticket.id) translation = translation.copy(running = false) }
        }
    }

    private suspend fun translateLocally(
        store: TranslationModelStore,
        model: TranslationModel,
        ticket: TranslationTicket,
        onProgress: (TranslationProgress) -> Unit,
    ): TranslationResult {
        val bundled = if (store.prepared) null else store.openBundled()
        if (bundled != null && translator is BundledTranslator) {
            return translator.translate(bundled, model, ticket.source, direction = ticket.direction, onProgress = onProgress)
        }
        bundled?.close()
        return translator.translate(store.file, model, ticket.source, direction = ticket.direction, onProgress = onProgress)
    }

    fun stopTranslation() {
        if (!translation.running && translationJob?.isActive != true) return
        translationJob?.cancel()
        if (!cloudTranslationSelected) translator.cancel()
        translation = DraftTranslation(end = TranslationEnd.Cancelled)
        translationShown = false
        if (!cloudTranslationSelected) {
            translationStopping = true
            scope.launch { try { translator.release() } finally { translationStopping = false } }
        }
    }

    private fun invalidateTranslation() {
        stopTranslation()
        if (requestLocked && submitted?.translated == true) return
        translation = DraftTranslation(); translationShown = false
        invalidateAssist()
    }

    private fun detachTranslatedSelectionRequest() {
        val request = submitted ?: return
        if (request.translated && request.selection != null && draftId == request.id) {
            submitted = null
            renewDraftId()
        }
    }

    private suspend fun releaseGguf() {
        translator.release()
        if (!usesSharedGguf) gguf.release()
    }

    fun releaseLanguageModels() {
        if (localRefinementRequest?.isActive == true) cancelPolish()
        stopTranslation()
        scope.launch { releaseGguf() }
    }

    fun uiLanguageChanged(tags: String) {
        if (tags == uiLanguage) return
        uiLanguage = tags; cancelAutoSend(); releaseLanguageModels()
    }

    fun selectTranslationDirection(direction: TranslationDirection): Boolean {
        val cloud = cloudTranslationSelected
        if (!canChangeModels || !translationProfileFor(cloud).supports(direction)) return false
        if (direction != translationDirection) {
            cancelAutoSend()
            configuration.updateCore { core ->
                val translation = core.translation
                val next = if (cloud) translation.copy(cloudDirections = translation.cloudDirections + (cloudTranslationProvider to direction.encode()))
                    else translation.copy(direction = direction.encode())
                core.copy(translation = next)
            }
        }
        return true
    }

    fun selectCloudTranslation(cloud: Boolean) {
        if (!canChangeModels || cloud == cloudTranslationSelected) return
        cancelAutoSend()
        configuration.updateCore { it.copy(translation = it.translation.copy(cloud = cloud)) }
        if (!translation.complete) translation = DraftTranslation()
    }

    fun selectCloudTranslationProvider(provider: CloudTranslationProvider) {
        if (!canChangeModels || provider.credentialProvider != null && polish.saving || !translationServiceReady(provider)) return
        if (provider == cloudTranslationProvider) return
        cancelAutoSend()
        configuration.updateCore { it.copy(translation = it.translation.copy(provider = provider)) }
        if (!translation.complete) translation = DraftTranslation()
    }

    fun selectTranslationAccount(provider: CloudTranslationProvider, id: String) {
        if (!canChangeModels || polish.saving || translationAccounts(provider).none { it.id == id }) return
        if (id == cloudTranslationAccounts[provider]) return
        cancelAutoSend()
        configuration.updateCore { core ->
            core.copy(translation = core.translation.copy(accounts = core.translation.accounts + (provider to id)))
        }
        if (!translation.complete) translation = DraftTranslation()
    }

    fun saveTranslationApiCredentials(
        provider: CloudTranslationProvider,
        value: TranslationApiCredentials?,
        onSaved: (Boolean) -> Unit,
    ) {
        if (!canChangeModels) return
        cancelAutoSend()
        translationApiSettings.getValue(provider).save(value) { saved ->
            if (saved && cloudTranslationSelected && cloudTranslationProvider == provider && !translation.complete) {
                translation = DraftTranslation()
            }
            onSaved(saved)
        }
    }

    fun selectTranslationModel(id: String): Boolean {
        if (!canChangeModels) return false
        if (id == currentTranslationModel.id && (availableTranslationId == null || availableTranslationId == id)) return true
        val save = setTranslationModel(id) ?: return false
        changingModel = true
        scope.launch {
            try {
                translator.release()
                save.await().getOrNull()?.config?.let(::applyCommittedSettings)
            } finally { changingModel = false }
        }
        return true
    }

    private fun setTranslationModel(id: String): Deferred<Result<seeyuer.sayin.config.ConfigEnvelope>>? {
        val model = catalog.models.firstOrNull { it.id == id } ?: return null
        cancelAutoSend()
        return configuration.updateCore { core ->
            val translation = core.translation
            val direction = model.languageProfile.resolve(TranslationDirection.decode(translation.direction) ?: TranslationDirection.Default)
            core.copy(translation = translation.copy(modelId = id, direction = direction.encode()))
        }
    }

    fun selectRecognitionModel(model: LocalModel): Boolean {
        if (!canChangeModels || model.id !in localModels.installed) return false
        if (model == currentRecognitionModel && (availableRecognitionId == null || availableRecognitionId == model.id)) return true
        cancelAutoSend()
        changingModel = true
        scope.launch {
            try {
                recognition.releaseLocal()
                setRecognitionModel(model).await().getOrNull()?.config?.let(::applyCommittedSettings)
            } finally {
                changingModel = false
                prepareVisibleLocalModel()
            }
        }
        return true
    }

    private fun setRecognitionModel(model: LocalModel) =
        configuration.updateCore { it.copy(asr = it.asr.copy(modelId = model.id)) }

    fun selectRefinementProcessing(value: RefinementProcessing): Boolean {
        if (value == settings.core.polish.processingOverride) return true
        return updateRefinementSelection { current ->
            current.copy(processingOverride = value, auto = current.auto && current.processing == value)
        }
    }

    fun selectRefinementModel(id: String): Boolean {
        if (id !in localModels.installed || localCatalog.refinement.none { it.id == id }) return false
        if (id == selectedRefinementModelId) return true
        return updateRefinementSelection { current ->
            if (current.localModelId == id) current else current.copy(localModelId = id,
                auto = current.auto && current.processing == RefinementProcessing.Cloud)
        }
    }

    fun setAutoLocalRefinement(enabled: Boolean) {
        if (enabled && selectedRefinementModel == null) return
        val modelId = selectedRefinementModelId
        configuration.updateCore { core ->
            val preferences = core.polish
            if (preferences.processing != RefinementProcessing.Local || preferences.localModelId != modelId) core
            else core.copy(polish = preferences.copy(auto = enabled))
        }
    }

    private fun updateRefinementSelection(change: (PolishPreferences) -> PolishPreferences): Boolean {
        if (!canChangeModels || polish.saving) return false
        cancelAutoSend()
        changingModel = true
        scope.launch {
            try {
                configuration.updateCore { it.copy(polish = change(it.polish)) }
                    .await().getOrNull()?.config?.let(::applyCommittedSettings)
            } finally { changingModel = false }
        }
        return true
    }

    fun deleteLocalModel(model: LocalModel) {
        if (!canChangeModels) return
        cancelAutoSend()
        localModels.delete(model, afterDelete = {
            if (model.category == ModelCategory.Refinement && selectedRefinementModelId == model.id) {
                configuration.updateCore { core ->
                    val preferences = core.polish
                    if (preferences.localModelId != model.id) core else core.copy(polish = preferences.copy(localModelId = null,
                        auto = preferences.auto && preferences.processing == RefinementProcessing.Cloud))
                }.await().getOrThrow()
            }
        }) {
            when (model.category) {
                ModelCategory.Recognition -> if (model.id == currentRecognitionModel.id) recognition.releaseLocal()
                ModelCategory.Translation -> if (model.id == currentTranslationModel.id) translator.release()
                ModelCategory.Refinement -> if (model.id == selectedRefinementModelId) gguf.release()
            }
        }
    }

    /** The uncertain request stays immutable in the ledger; this does not retry it or release the desktop gate. */
    fun newDraft() {
        if (busy || submitted?.state != "uncertain" || !receiver.ready) return
        submitted = null; changeDraft(TextFieldValue(), fromRecognition = true)
        recordingDurationMillis = 0L
        history.clear(); historyRevision++; draftRemoval = null
        voiceOrigin = false; typedSinceVoice = false
        polishState = PolishState()
        invalidateAssist()
    }

    override fun close() {
        cancelAutoSend(); polishRequest?.cancel(); translator.close(); gguf.close(); recognition.close(); scope.cancel()
    }
}

internal data class SubmittedDraft(
    val id: String,
    val text: String,
    val state: String = "saved",
    val translated: Boolean = false,
    val reason: String? = null,
    val hostId: String? = null,
    val pairId: String? = null,
    val selection: IntRange? = null,
) {
    val key: OutboxKey?
        get() = hostId?.let { host -> pairId?.let { pair -> OutboxKey(host, pair, id) } }
}

internal data class DraftRemoval(val selectionOnly: Boolean, val historyRevision: Int)

private data class SpeakingSnapshot(val draft: TextFieldValue, val translation: DraftTranslation, val translationShown: Boolean, val duration: Long)
