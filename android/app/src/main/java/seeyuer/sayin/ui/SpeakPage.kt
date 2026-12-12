package seeyuer.sayin.ui

import seeyuer.sayin.data.OutboxKey
import seeyuer.sayin.data.receiptTitle

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import seeyuer.miuix.foundation.shape.CapsuleShapes
import seeyuer.miuix.theme.YuePalette
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import seeyuer.sayin.R
import seeyuer.sayin.models.ModelCategory
import seeyuer.sayin.asr.*
import seeyuer.sayin.data.AndroidClipboard
import seeyuer.sayin.data.ClipboardRead
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.ClearTargetPhase
import seeyuer.sayin.data.clearTargetBusy
import seeyuer.sayin.data.DesktopInputAction
import seeyuer.sayin.data.receptionScope
import seeyuer.sayin.data.PhraseLibrary
import seeyuer.sayin.data.PhraseWriteResult
import seeyuer.sayin.data.normalizedText
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.ui.assist.AssistDismissReason
import seeyuer.sayin.ui.assist.AssistPanel
import seeyuer.sayin.ui.assist.AssistTab
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SpeakPage(
    state: ClientState,
    session: SpeakSession,
    phrases: PhraseLibrary,
    onSend: () -> Unit,
    onConnect: () -> Unit,
    cloudConfig: CloudConfiguration? = null,
    onConfigureCloud: () -> Unit = {},
    connectionOpen: Boolean = false,
    quick: Boolean = false,
    onExpand: () -> Unit = {},
    onDismiss: () -> Unit = {},
    onRequestAction: (OutboxKey, String) -> Unit = { _, _ -> },
    onImage: () -> Unit = {},
    onConfigurePolish: () -> Unit = {},
    pageActive: Boolean = true,
    autoRecordVersion: Int = 0,
    onRecognitionSettings: () -> Unit = onConfigureCloud,
    onSendPolicySettings: () -> Unit = {},
    openPhrases: Boolean = false,
    onPhrasesOpened: () -> Unit = {},
    onSendSelection: (() -> Unit)? = null,
    clearTargetRepository: seeyuer.sayin.data.SayInRepository? = null,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val view = LocalView.current
    val toolSurface = if (quick) DraftToolSurface.Quick else DraftToolSurface.Page
    val toolEntries by DraftTools.entriesFor(toolSurface).collectAsStateWithLifecycle()
    val toolSide by DraftTools.sideFor(toolSurface).collectAsStateWithLifecycle()
    val draftHeader by DraftTools.headerFor(toolSurface).collectAsStateWithLifecycle()
    val draftText by DraftTextAppearance.settingsFor(toolSurface).collectAsStateWithLifecycle()
    // Membership and the row/overflow split come from the saved order; the row stays one line.
    val visibleTools = remember(toolEntries) { visibleDraftTools(toolEntries) }
    val owner = remember { Any() }
    var showPreview by remember { mutableStateOf(false) }
    var modelPreparationCategory by remember { mutableStateOf<ModelCategory?>(null) }
    var showPolish by remember { mutableStateOf(false) }
    var showAssist by remember { mutableStateOf(false) }
    var assistGeneration by remember { mutableIntStateOf(0) }
    var assistTicket by remember { mutableStateOf<AssistInsertion?>(null) }
    var assistTab by remember { mutableStateOf(AssistTab.Clipboard) }
    var assistNotice by remember { mutableStateOf<Int?>(null) }
    var toolNotice by remember { mutableStateOf<Int?>(null) }
    var clearTargetId by remember { mutableStateOf<String?>(null) }
    var desktopInputAction by remember { mutableStateOf(DesktopInputAction.Clear) }
    val clearResult = state.clearTarget
    LaunchedEffect(clearResult?.id, clearResult?.phase, clearTargetId) {
        if (clearTargetId == null && clearResult != null) {
            toolNotice = when (clearResult.phase) {
                ClearTargetPhase.Cleared -> R.string.clear_target_cleared
                ClearTargetPhase.ClearRequested -> R.string.clear_target_requested
                ClearTargetPhase.SubmitRequested -> R.string.submit_target_requested
                ClearTargetPhase.Unknown, ClearTargetPhase.Uncertain ->
                    if (clearResult.action == DesktopInputAction.Submit) R.string.submit_target_unknown else R.string.clear_target_unknown
                else -> toolNotice
            }
        }
    }
    var showSendMode by remember(toolSurface) { mutableStateOf(false) }
    var openSendSettingsOnDismiss by remember(toolSurface) { mutableStateOf(false) }
    var showEngine by remember { mutableStateOf(false) }
    var onEnginePickerClosed by remember { mutableStateOf<(() -> Unit)?>(null) }
    var assistWasOpen by remember { mutableStateOf(false) }
    var toolsShown by remember { mutableStateOf(true) }
    var assistEntryFocused by remember { mutableStateOf(false) }
    val assistEntryFocus = remember { FocusRequester() }
    val presentation = remember(context) { context.getSharedPreferences("presentation", 0) }
    val phrasesReady by phrases.ready.collectAsStateWithLifecycle()
    val phrasesIssue by phrases.issue.collectAsStateWithLifecycle()
    var focused by remember { mutableStateOf(false) }
    var permissionPending by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(false) }
    var startAfterPermission by remember { mutableStateOf(false) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val clearTargetAvailable = pageActive && resumed && !connectionOpen
    val draft = session.displayedDraft
    val draftCount = remember(draft.text, draft.selection) { draftCharacterCount(draft) }
    val asr = session.asr
    val currentCloud by rememberUpdatedState(cloudConfig)
    val source = session.source
    val normalized = remember(draft.text) { runCatching { normalizedText(draft.text) }.getOrNull() }
    val effectiveSendMode = session.effectiveSendMode()
    val automaticPolicy = effectiveSendMode == SpeakSendMode.Automatic
    val sendable = !state.clearTargetBusy && normalized != null && draft.text.isNotBlank() && (draft.composition == null || automaticPolicy) && !session.requestLocked && !session.draftRestoring &&
        !session.draftStorageIssue && session.canSendRepresentation
    val preparing = session.preparingToRecord
    val activeCountdown = session.interaction.countdown
    val countdownProgress by produceState(0f, activeCountdown) {
        val ticket = activeCountdown
        if (ticket == null) {
            value = 0f
            return@produceState
        }
        while (true) {
            val remaining = (ticket.deadlineMillis - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            value = (remaining / ticket.durationMillis.toFloat()).coerceIn(0f, 1f)
            if (remaining <= 0L) break
            kotlinx.coroutines.delay(40)
        }
    }
    val draftLabel = stringResource(R.string.mobile_draft)
    var recordingSeconds by remember { mutableIntStateOf(0) }
    var cancelArmed by remember { mutableStateOf(false) }
    LaunchedEffect(asr.phase, session.recordingStartedAtMillis, session.recordingDurationMillis) {
        if (asr.phase != RecognitionPhase.Listening) recordingSeconds = (session.recordingDurationMillis / 1000).toInt()
        while (asr.phase == RecognitionPhase.Listening) {
            recordingSeconds = ((session.recordingDurationMillis + android.os.SystemClock.elapsedRealtime() - session.recordingStartedAtMillis) / 1000).toInt()
            kotlinx.coroutines.delay(250)
        }
    }
    DisposableEffect(lifecycle, session, connectionOpen, pageActive) {
        fun update() { resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED); session.setVisible(owner, resumed && !connectionOpen && pageActive) }
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer); update()
        onDispose { lifecycle.removeObserver(observer); session.setVisible(owner, false) }
    }
    fun start(holdToSpeak: Boolean = false) {
        focusManager.clearFocus(); keyboard?.hide(); showPreview = false
        if (session.source == SpeakInputSource.Cloud && currentCloud == null) onConfigureCloud()
        else session.start(currentCloud, holdToSpeak)
    }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        session.microphoneDenied = !granted
        permissionGranted = granted
        if (!granted) permissionPending = false
    }
    LaunchedEffect(permissionPending, permissionGranted, resumed, connectionOpen) {
        if (permissionPending && permissionGranted && resumed && !connectionOpen) {
            permissionPending = false
            permissionGranted = false
            if (startAfterPermission) start()
        }
    }
    fun connect() {
        session.cancelAutoSend(); focusManager.clearFocus(); keyboard?.hide(); onConnect()
    }
    fun savedAssistTab(): AssistTab =
        if (presentation.getString("assist_tab", null) == "phrases") AssistTab.Phrases else AssistTab.Clipboard
    fun openAssist(initialTab: AssistTab = savedAssistTab()) {
        if (!session.draftEditable) return
        val ticket = session.beginAssistInsertion() ?: return
        session.cancelAutoSend(); focusManager.clearFocus(); keyboard?.hide()
        assistTicket = ticket
        assistTab = initialTab
        assistGeneration++
        showAssist = true
    }
    LaunchedEffect(openPhrases, pageActive) {
        if (openPhrases && pageActive) {
            openAssist(AssistTab.Phrases)
            if (!showAssist) assistNotice = R.string.assist_not_editable
            onPhrasesOpened()
        }
    }
    fun closeAssist(reason: AssistDismissReason) {
        if (!showAssist) return
        showAssist = false
        assistTicket = null
        session.invalidateAssist()
        assistNotice = when (reason) {
            AssistDismissReason.User -> null
            AssistDismissReason.DraftChanged -> R.string.assist_draft_changed
            AssistDismissReason.NotEditable -> R.string.assist_not_editable
        }
    }
    LaunchedEffect(assistNotice) {
        val current = assistNotice
        if (current != null) { kotlinx.coroutines.delay(4_000); if (assistNotice == current) assistNotice = null }
    }
    LaunchedEffect(toolNotice) {
        val current = toolNotice
        if (current != null) { kotlinx.coroutines.delay(4_000); if (toolNotice == current) toolNotice = null }
    }
    LaunchedEffect(showAssist) {
        if (showAssist) { assistWasOpen = true; return@LaunchedEffect }
        if (!assistWasOpen) return@LaunchedEffect
        assistWasOpen = false
        if (!session.draftEditable) return@LaunchedEffect
        // The sheet is torn down in its own overlay window; the Activity regains input focus a few
        // frames later, so retry briefly instead of assuming one frame is enough.
        if (!toolsShown) return@LaunchedEffect
        var attempts = 0
        while (attempts++ < 40) {
            withFrameNanos { }
            if (assistEntryFocused) return@LaunchedEffect
            runCatching { assistEntryFocus.requestFocus() }
            if (assistEntryFocused) return@LaunchedEffect
            kotlinx.coroutines.delay(16)
        }
    }
    LaunchedEffect(connectionOpen, modelPreparationCategory) {
        if (showAssist && (connectionOpen || modelPreparationCategory != null)) closeAssist(AssistDismissReason.User)
    }
    DisposableEffect(Unit) { onDispose { if (showAssist) session.invalidateAssist() } }
    fun edit() { session.edit(); showPreview = false; focus.requestFocus(); keyboard?.show() }
    fun translate() {
        session.cancelAutoSend(); focusManager.clearFocus(); keyboard?.hide(); showPreview = false
        if (session.translationShown || session.canShowCachedTranslation ||
            session.cloudTranslationSelected || session.translationModelReady) session.toggleTranslation()
        else modelPreparationCategory = ModelCategory.Translation
    }
    val hint = when {
        session.draftRestoring -> stringResource(R.string.speak_restoring_draft)
        session.translationStopping -> stringResource(R.string.translation_stopping)
        session.translation.running -> {
            val progress = session.translation.progress
            when (progress?.stage) {
                seeyuer.sayin.translation.TranslationStage.Verifying -> stringResource(R.string.translation_verifying, (progress.fraction * 100).toInt())
                seeyuer.sayin.translation.TranslationStage.Loading -> stringResource(R.string.translation_loading, (progress.fraction * 100).toInt())
                else -> stringResource(if (session.cloudTranslationSelected) R.string.translation_cloud_running
                    else R.string.translation_generating)
            }
        }
        session.translation.end != null && !session.translation.complete -> stringResource(translationEndText(session.translation.end))
        preparing && source == SpeakInputSource.Cloud -> stringResource(R.string.cloud_connecting)
        preparing -> stringResource(if (session.model == LocalModelPhase.Warming) R.string.speak_model_warming else R.string.speak_model_loading)
        asr.busy -> stringResource(when (asr.phase) {
            RecognitionPhase.Loading -> if (source == SpeakInputSource.Cloud) R.string.cloud_connecting else R.string.asr_loading
            RecognitionPhase.Listening -> if (source == SpeakInputSource.Cloud) R.string.speak_cloud_listening else R.string.speak_local_listening
            RecognitionPhase.Finishing -> R.string.asr_finishing
            else -> R.string.asr_cancelling
        })
        session.microphoneDenied && source.isRecognition -> stringResource(R.string.asr_permission_denied)
        source == SpeakInputSource.Local && !session.recognitionInstalled -> stringResource(R.string.local_model_asr_missing)
        source == SpeakInputSource.Local && session.model == LocalModelPhase.Failed -> stringResource(R.string.asr_model_error)
        asr.issue == RecognitionIssue.TooSlow && source == SpeakInputSource.Cloud -> stringResource(R.string.cloud_too_slow)
        asr.issue != null && source.isRecognition -> stringResource(recognitionIssueText(checkNotNull(asr.issue)))
        asr.finished && asr.transcript.isEmpty() && source.isRecognition -> stringResource(R.string.asr_no_speech)
        draft.text.isNotEmpty() && normalized == null -> stringResource(R.string.mobile_invalid_draft)
        source == SpeakInputSource.Cloud && cloudConfig == null -> stringResource(R.string.cloud_setup_hint)
        source == SpeakInputSource.Cloud -> stringResource(R.string.speak_cloud_idle)
        source == SpeakInputSource.Local && session.model == LocalModelPhase.Ready -> stringResource(R.string.speak_local_ready)
        source == SpeakInputSource.Local -> stringResource(R.string.speak_local_cold)
        else -> stringResource(R.string.speak_keyboard_idle)
    }
    val haptics = LocalHapticFeedback.current
    var previousRecordingPhase by remember { mutableStateOf(asr.phase) }
    LaunchedEffect(asr.phase) {
        if (asr.phase == RecognitionPhase.Listening || previousRecordingPhase == RecognitionPhase.Listening)
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        previousRecordingPhase = asr.phase
    }
    val clipboard = LocalClipboard.current
    val uiScope = rememberCoroutineScope()
    var injectedFeedback by remember { mutableStateOf(false) }
    LaunchedEffect(session.submitted?.id, session.submitted?.state) {
        injectedFeedback = session.submitted?.state == "injected"
        if (injectedFeedback) { kotlinx.coroutines.delay(900); injectedFeedback = false }
    }
    val currentReceiptTitle = session.submitted?.let { request ->
        if (request.state == "saved" && state.ready) R.string.speak_sending
        else receiptTitle(request.state)
    }
    val draftRemoval = session.lastDraftRemoval
    var removalNoticeVisible by remember(draftRemoval) { mutableStateOf(draftRemoval != null) }
    LaunchedEffect(draftRemoval) {
        if (draftRemoval != null) {
            kotlinx.coroutines.delay(6000)
            removalNoticeVisible = false
        }
    }
    val voiceSource = if (source.isRecognition) source else session.lastVoiceSource
    fun microphone(holdToSpeak: Boolean = false) {
        when {
            session.asr.phase == RecognitionPhase.Listening -> session.finishRecording()
            session.asr.phase == RecognitionPhase.Finishing && !holdToSpeak -> session.resumeAfterFinal(owner, currentCloud)
            session.busy -> Unit
            else -> {
                session.cancelAutoSend()
                val engine = if (session.source.isRecognition) session.source else session.lastVoiceSource
                if (!session.source.isRecognition) session.selectSource(engine)
                if (engine == SpeakInputSource.Local && !session.recognitionInstalled) {
                    modelPreparationCategory = ModelCategory.Recognition
                } else if (engine == SpeakInputSource.Cloud && currentCloud == null) onConfigureCloud()
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    session.microphoneDenied = false; start(holdToSpeak)
                } else {
                    startAfterPermission = !holdToSpeak
                    permissionPending = true
                    microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }
    var autoRecordConsumed by remember { mutableIntStateOf(0) }
    LaunchedEffect(autoRecordVersion, resumed, connectionOpen, pageActive, permissionPending) {
        if (autoRecordVersion <= 0 || autoRecordConsumed >= autoRecordVersion) return@LaunchedEffect
        if (!resumed || connectionOpen || !pageActive || permissionPending) return@LaunchedEffect
        if (session.busy || session.requestLocked || session.draftRestoring || session.translation.running ||
            session.translationStopping || session.translationPreparing) return@LaunchedEffect
        autoRecordConsumed = autoRecordVersion
        microphone()
    }
    val busy = session.busy
    val locked = session.requestLocked || session.draftRestoring
    val canChangeDelivery = !busy && !locked && !session.translation.running &&
        !session.translationStopping && !session.translationPreparing
    val cloudProvider = cloudConfig?.provider
    val currentEngine = session.lastVoiceSource
    val localEngineReady = session.recognitionInstalled
    LaunchedEffect(canChangeDelivery, pageActive, connectionOpen, DraftTool.Engine in visibleTools) {
        if (!canChangeDelivery || !pageActive || connectionOpen || DraftTool.Engine !in visibleTools) {
            showEngine = false
            onEnginePickerClosed = null
        }
    }
    fun closeEnginePicker(action: (() -> Unit)? = null) {
        if (!showEngine) return
        onEnginePickerClosed = action
        showEngine = false
    }
    fun selectEngine(engine: SpeakInputSource, announce: Boolean = false) {
        if (!canChangeDelivery) return
        session.selectSource(engine)
        if (announce) toolNotice = if (engine == SpeakInputSource.Cloud) {
            R.string.draft_tool_engine_switched_cloud
        } else {
            R.string.draft_tool_engine_switched_local
        }
    }
    val shareChooserTitle = stringResource(R.string.draft_tool_share_chooser)
    fun toolLabel(tool: DraftTool): Int = when (tool) {
        DraftTool.Copy -> if (draft.selection.collapsed) tool.labelRes else R.string.draft_tool_copy_selection
        DraftTool.Clear -> if (draft.selection.collapsed) tool.labelRes else R.string.draft_tool_delete_selection
        DraftTool.Translate -> when {
            session.translation.running || session.translationPreparing -> R.string.translation_cancel
            session.translationShown -> R.string.translation_show_original
            session.canShowCachedTranslation -> R.string.translation_show_cached
            else -> R.string.translation_action
        }
        else -> tool.labelRes
    }
    fun toolEnabled(tool: DraftTool): Boolean = when (tool) {
        DraftTool.Assist -> session.draftEditable && !busy && !locked
        DraftTool.Image -> state.paired && state.storageHealthy && !busy && !locked
        DraftTool.Translate -> session.canTranslateDraft || session.translation.running
        DraftTool.Polish -> session.canOpenPolish
        DraftTool.Copy -> session.canCopyDraftText
        DraftTool.Clear -> session.canRemoveDraftText
        DraftTool.SendMode -> canChangeDelivery && pageActive && resumed && !connectionOpen
        DraftTool.Engine -> canChangeDelivery
        DraftTool.SavePhrase -> draft.text.isNotBlank() && !busy && !locked &&
            !session.translation.running && !session.translationStopping && phrasesReady && !phrasesIssue
        DraftTool.Share -> draft.text.isNotEmpty() && !session.translation.running && !session.translationStopping
        DraftTool.SendSelection -> onSendSelection != null && pageActive && resumed && !connectionOpen &&
            state.ready && session.canSendSelection
        DraftTool.InsertNewline -> pageActive && resumed && !connectionOpen && session.canInsertNewline
        DraftTool.SelectParagraph -> pageActive && resumed && !connectionOpen && session.canSelectParagraph
        DraftTool.Paste -> pageActive && resumed && !connectionOpen && session.draftEditable
        DraftTool.ClearTarget, DraftTool.SubmitTarget -> clearTargetRepository != null && clearTargetAvailable && !busy && !locked &&
            !state.imageBusy && !state.imagePreparing && !state.clearTargetBusy
    }
    fun toolProgress(tool: DraftTool): Boolean = when (tool) {
        DraftTool.Translate -> session.translation.running || session.translationPreparing
        DraftTool.Polish -> session.polishState.running
        else -> false
    }
    fun toolSelected(tool: DraftTool): Boolean = tool == DraftTool.Translate && session.translationShown
    suspend fun savedPhraseMessage(): Int = when (phrases.add(draft.text)) {
        PhraseWriteResult.SAVED -> R.string.draft_tool_phrase_saved
        PhraseWriteResult.DUPLICATE -> R.string.assist_phrase_duplicate
        PhraseWriteResult.FULL -> R.string.assist_phrase_full
        PhraseWriteResult.TOO_LONG -> R.string.assist_phrase_too_long
        PhraseWriteResult.INVALID -> R.string.assist_phrase_invalid
        PhraseWriteResult.EMPTY -> R.string.assist_phrase_empty
        PhraseWriteResult.UNAVAILABLE, PhraseWriteResult.CONFLICT -> R.string.assist_library_issue
    }
    fun shareDraft() {
        val text = draft.text
        if (text.isEmpty()) return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        val chooser = Intent.createChooser(send, shareChooserTitle)
        runCatching { context.startActivity(chooser) }
            .onFailure { toolNotice = R.string.draft_tool_share_failed }
    }
    fun pasteDraft() {
        toolNotice = when (val clip = AndroidClipboard(context).read(view.hasWindowFocus())) {
            ClipboardRead.Empty -> R.string.assist_clipboard_empty_title
            ClipboardRead.NoText -> R.string.assist_clipboard_notext_title
            ClipboardRead.Unavailable -> R.string.assist_clipboard_unavailable_title
            ClipboardRead.TooLong -> R.string.assist_clipboard_toolong_title
            is ClipboardRead.Invalid -> R.string.assist_clipboard_invalid_title
            is ClipboardRead.Text -> when (session.pasteDraftText(clip.text)) {
                is AssistInsertResult.Inserted -> R.string.assist_pasted
                AssistInsertResult.NotEditable -> R.string.assist_not_editable
                AssistInsertResult.Rejected, AssistInsertResult.Stale -> R.string.assist_insert_failed
            }
        }
    }
    fun runTool(tool: DraftTool) {
        session.cancelAutoSend()
        when (tool) {
            DraftTool.Assist -> openAssist()
            DraftTool.Image -> onImage()
            DraftTool.Translate -> when {
                session.translation.running -> session.stopTranslation()
                else -> translate()
            }
            DraftTool.Polish -> showPolish = true
            DraftTool.Copy -> {
                val text = session.draftTextToCopy() ?: return
                uiScope.launch {
                    clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("", text)))
                }
            }
            DraftTool.Clear -> session.removeDraftText()
            DraftTool.SendMode -> if (toolEnabled(tool)) showSendMode = true
            DraftTool.Engine -> showEngine = true
            DraftTool.SavePhrase -> uiScope.launch { toolNotice = savedPhraseMessage() }
            DraftTool.Share -> shareDraft()
            DraftTool.SendSelection -> if (toolEnabled(tool)) onSendSelection?.invoke()
            DraftTool.InsertNewline -> if (toolEnabled(tool)) session.insertNewline()
            DraftTool.SelectParagraph -> if (toolEnabled(tool) && session.toggleParagraphSelection()) focus.requestFocus()
            DraftTool.Paste -> if (toolEnabled(tool)) pasteDraft()
            DraftTool.ClearTarget, DraftTool.SubmitTarget -> if (toolEnabled(tool)) {
                session.cancelAutoSend()
                keyboard?.hide()
                focusManager.clearFocus()
                desktopInputAction = if (tool == DraftTool.SubmitTarget) DesktopInputAction.Submit else DesktopInputAction.Clear
                clearTargetId = java.util.UUID.randomUUID().toString().also {
                    clearTargetRepository?.prepareDesktopInput(it, state.receptionScope, desktopInputAction)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = DraftCardMaxWidth).fillMaxSize().testTag("page-Speak")) {
        val fontScale = LocalDensity.current.fontScale
        val compact = maxHeight < 300.dp * fontScale
        val minimal = maxHeight < 170.dp * fontScale
        val inlineEditingActions = maxHeight < 144.dp * fontScale
        val controlSize = if (minimal) 48.dp else 56.dp
        val showHeader = maxHeight >= 260.dp * fontScale
        val showTools = maxHeight >= 240.dp * fontScale
        val toolsRow = showTools && visibleTools.isNotEmpty()
        val sendModeAvailable = toolsRow && DraftTool.SendMode in visibleTools && toolEnabled(DraftTool.SendMode)
        LaunchedEffect(sendModeAvailable) {
            if (!sendModeAvailable) {
                showSendMode = false
                openSendSettingsOnDismiss = false
            }
        }
        val inlineAssist = !toolsRow && DraftTool.Assist in visibleTools
        val inlineSelectionSend = !toolsRow && DraftTool.SendSelection in visibleTools && !draft.selection.collapsed
        val showDraftCount = !draft.selection.collapsed || draftCount >= 3600
        val showDraftHeader = !inlineEditingActions &&
            (draftHeader.visibleEntries.isNotEmpty() || inlineAssist || inlineSelectionSend || showDraftCount)
        val headerActionCount = (if (inlineAssist) 1 else 0) + (if (inlineSelectionSend) 1 else 0) +
            (if (draftHeader.isVisible(DraftHeaderItem.Undo)) 1 else 0) +
            (if (draftHeader.isVisible(DraftHeaderItem.Redo)) 1 else 0)
        val selectionTool = DraftTool.SendSelection
        val draftWidth = maxWidth - DraftCardMargin * 2 - DraftCardStartInset - DraftCardEndInset
        // Only the in-card Assist entry carries the focus requester used after the sheet closes.
        SideEffect { toolsShown = toolsRow && DraftTool.Assist in visibleTools }
        val color = MiuixTheme.colorScheme
        // Share the draft appearance between editing, normalized text and the settings preview.
        val draftStyle = draftTextStyle(quick, draftText)
        Column(Modifier.fillMaxSize()) {
            if (showHeader) SmallTopAppBar(
                title = "",
                navigationIcon = {
                    Text(if (quick) stringResource(R.string.app_name) else stringResource(R.string.nav_speak),
                        style = MiuixTheme.textStyles.title3,
                        fontSize = if (quick) 20.sp else 30.sp,
                        fontWeight = if (quick) FontWeight.SemiBold else FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                actions = {
                    if (!quick) {
                        ConnectionStatusButton(state, ::connect)
                    } else {
                        ConnectionStatusBadge(state)
                        DraftIcon(SayInIcon.ArrowsDiagonal, R.string.quick_expand, "expand-quick") {
                            session.cancelAutoSend(); onExpand()
                        }
                        DraftIcon(SayInIcon.Close, R.string.quick_collapse, "collapse-quick") {
                            session.cancelAutoSend(); onDismiss()
                        }
                    }
                },
                color = MiuixTheme.colorScheme.background,
                defaultWindowInsetsPadding = false,
                titlePadding = 8.dp,
                navigationIconPadding = 20.dp,
                actionIconPadding = 20.dp,
            )
            Column(Modifier.weight(1f).fillMaxWidth()
                .padding(start = DraftCardMargin, end = DraftCardMargin,
                    top = if (minimal) 0.dp else if (quick) 0.dp else 16.dp,
                    bottom = if (minimal) 0.dp else if (quick) 16.dp else 16.dp)
                .clip(RoundedCornerShape(DraftCardCornerRadius)).background(color.surface)
                .padding(start = DraftCardStartInset, end = DraftCardEndInset,
                    top = if (toolsRow || !minimal && !showDraftHeader) 10.dp else 0.dp,
                    bottom = if (minimal) 0.dp else 6.dp)) {
                if (showDraftHeader) DraftInformation(
                    state, draft, draftCount, showDraftCount, effectiveSendMode, draftHeader,
                    canUndo = session.canUndo, canRedo = session.canRedo,
                    onUndo = session::undo, onRedo = session::redo,
                    actionCount = headerActionCount,
                ) {
                    if (inlineAssist) DraftIcon(
                        SayInIcon.Clipboard, R.string.assist_open, "open-assist-fallback",
                        session.draftEditable && !busy && !locked,
                    ) { openAssist() }
                    if (inlineSelectionSend) DraftIcon(selectionTool.icon(toolSurface), selectionTool.labelRes, selectionTool.testTag(),
                        toolEnabled(selectionTool)) { runTool(selectionTool) }
                }
                if (showDraftHeader && !minimal) Spacer(Modifier.height(6.dp))
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val draftFormatting = rememberDraftTextFormatting(draftText, draftStyle, constraints.maxWidth)
                    if (showPreview && normalized != null) {
                        val previewText = remember(normalized, draftFormatting) {
                            draftFormatting.filter(AnnotatedString(normalized)).text
                        }
                        Text(previewText,
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("draft-preview"),
                            style = draftStyle)
                    }
                    else BasicTextField(draft, session::changeDisplayedDraft,
                        Modifier.fillMaxSize().focusRequester(focus).onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused) session.edit() else session.cancelImeSend()
                        }.onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.Z) {
                                if (event.isShiftPressed) session.redo() else session.undo(); true
                            } else false
                        }.testTag("draft").semantics { contentDescription = draftLabel },
                        readOnly = busy || locked || session.translationShown && !session.translation.complete,
                        cursorBrush = SolidColor(color.primary),
                        textStyle = draftStyle,
                        visualTransformation = draftFormatting,
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxSize()) {
                                if (draft.text.isEmpty() && !focused) Box(
                                    Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(stringResource(R.string.speak_draft_placeholder),
                                        Modifier.testTag("draft-placeholder"),
                                        fontSize = 13.sp, lineHeight = 19.sp,
                                        color = color.onSurfaceSecondary.copy(alpha = .85f),
                                        textAlign = TextAlign.Center, maxLines = 2)
                                }
                                inner()
                            }
                        })
                }
                val exceptional = session.draftRestoring || session.draftStorageIssue || session.microphoneDenied || asr.issue != null ||
                    preparing || source == SpeakInputSource.Local && (session.model == LocalModelPhase.Failed || !session.recognitionInstalled) || session.translation.running || session.translationStopping || session.translationPreparing ||
                    session.translation.end != null && !session.translation.complete || draft.text.isNotEmpty() && normalized == null
                if (exceptional) Text(if (session.draftStorageIssue) stringResource(R.string.speak_draft_storage_issue) else hint,
                    Modifier.fillMaxWidth().testTag("draft-hint").semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 12.sp,
                    color = color.onSurfaceSecondary)
                if (!compact) PolishStatus(session)
                if (session.microphoneDenied && !compact) TextButton(stringResource(R.string.asr_open_settings), {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }, minHeight = 48.dp, colors = plainTextButtonColors())
                session.submitted?.takeIf { it.state != "injected" || injectedFeedback }?.let { request ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(checkNotNull(currentReceiptTitle)),
                            Modifier.weight(1f).testTag("current-receipt").semantics { liveRegion = LiveRegionMode.Polite },
                            fontSize = 12.sp)
                        if (request.state in setOf("saved", "accepted", "held", "executing", "review")) TextButton(
                            stringResource(R.string.speak_query), { request.key?.let { onRequestAction(it, "query") } }, minHeight = 48.dp,
                            enabled = state.connection == Connection.ONLINE, colors = plainTextButtonColors())
                        if (request.state == "held" && state.ready) TextButton(stringResource(R.string.release_request),
                            { request.key?.let { onRequestAction(it, "release") } }, minHeight = 48.dp, colors = plainTextButtonColors())
                        if (request.state == "uncertain" && state.ready) TextButton(stringResource(R.string.speak_new_draft),
                            session::newDraft, minHeight = 48.dp, colors = plainTextButtonColors())
                    }
                    if (request.state == "review") TextButton(stringResource(R.string.speak_keep_draft), {
                        request.key?.let { onRequestAction(it, "discard") }
                    }, modifier = Modifier.testTag("keep-draft"), minHeight = 48.dp, colors = plainTextButtonColors())
                    if (request.state == "uncertain") Text(stringResource(R.string.uncertain_warning), fontSize = 12.sp, color = color.onSurfaceSecondary)
                    if (request.reason == "automatic_target_changed") Text(
                        stringResource(R.string.receipt_automatic_target_changed), fontSize = 12.sp, color = color.onSurfaceSecondary,
                    )
                }
                if (toolsRow) {
                    DraftToolRows(
                        visibleTools, toolSide, draftWidth,
                        Modifier.testTag("draft-tools"),
                    ) { tool ->
                        when (tool) {
                            DraftTool.Engine -> RecognitionEngineShortcut(
                                currentEngine, toolEnabled(tool), tool.testTag(),
                                onClick = { runTool(tool) },
                                onLongClick = {
                                    if (localEngineReady && cloudProvider != null) {
                                        val next = if (currentEngine == SpeakInputSource.Local) {
                                            SpeakInputSource.Cloud
                                        } else {
                                            SpeakInputSource.Local
                                        }
                                        selectEngine(next, announce = true)
                                    } else {
                                        runTool(tool)
                                    }
                                },
                            )
                            else -> DraftIcon(tool.icon(toolSurface), toolLabel(tool), tool.testTag(), toolEnabled(tool),
                                progress = toolProgress(tool), selected = toolSelected(tool),
                                modifier = if (tool == DraftTool.Assist) Modifier.focusRequester(assistEntryFocus)
                                    .onFocusChanged { assistEntryFocused = it.isFocused }.focusable() else Modifier) {
                                runTool(tool)
                            }
                        }
                    }
                }
            }
            if (inlineEditingActions && inlineSelectionSend) {
                Box(Modifier.fillMaxWidth().padding(horizontal = DraftCardMargin), contentAlignment = Alignment.CenterEnd) {
                    DraftIcon(selectionTool.icon(toolSurface), selectionTool.labelRes, selectionTool.testTag(),
                        toolEnabled(selectionTool)) { runTool(selectionTool) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = if (minimal) 0.dp else 10.dp).height(controlSize), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (inlineEditingActions) 0.dp else 10.dp)) {
                if (inlineEditingActions) {
                    if (inlineAssist) DraftIcon(
                        SayInIcon.Clipboard, R.string.assist_open, "open-assist-fallback",
                        session.draftEditable && !busy && !locked,
                    ) { openAssist() }
                    if (draftHeader.isVisible(DraftHeaderItem.Undo)) DraftIcon(
                        SayInIcon.Undo, R.string.speak_undo, "undo-draft", session.canUndo, onClick = session::undo,
                    )
                    if (draftHeader.isVisible(DraftHeaderItem.Redo)) DraftIcon(
                        SayInIcon.Redo, R.string.speak_redo, "redo-draft", session.canRedo, onClick = session::redo,
                    )
                }
                Button({
                    if (busy) session.cancelRecording() else if (focused) { focusManager.clearFocus(); keyboard?.hide() } else edit()
                }, Modifier.size(controlSize).testTag(if (busy) "cancel-recording" else "open-keyboard"), enabled = !locked &&
                        (busy || !session.translation.running && !session.translationStopping && !session.translationPreparing),
                    cornerRadius = 28.dp, insideMargin = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(color = if (color.background == YuePalette.Neutral100) YuePalette.Neutral200 else YuePalette.Neutral850,
                        contentColor = color.onSurfaceSecondary)) {
                    Icon((if (busy) SayInIcon.Close else if (focused) SayInIcon.Microphone else SayInIcon.Input).vector,
                        stringResource(if (busy) R.string.speak_abort else if (focused) R.string.speak_finish_input else R.string.mobile_open_keyboard), Modifier.size(22.dp))
                }
                val empty = draft.text.isEmpty() && !busy && !session.requestLocked && !injectedFeedback
                val listening = asr.phase == RecognitionPhase.Listening
                val pending = session.submitted?.state in setOf("saved", "accepted", "held", "executing", "review")
                val waitingForReceipt = session.submitted?.state in setOf("saved", "accepted", "executing")
                val uncertain = session.submitted?.state == "uncertain"
                var slowFinal by remember { mutableStateOf(false) }
                LaunchedEffect(asr.phase) {
                    slowFinal = false
                    if (asr.phase == RecognitionPhase.Finishing) { kotlinx.coroutines.delay(450); slowFinal = true }
                }
                Row(Modifier.weight(1f).height(controlSize).clip(CapsuleShapes.Long)
                    .background(if (cancelArmed) YuePalette.Neutral700 else color.primary).padding(if (minimal) 0.dp else 4.dp).testTag("voice-bar"),
                    verticalAlignment = Alignment.CenterVertically) {
                    val micLabel = when { preparing || asr.phase == RecognitionPhase.Loading -> R.string.speak_preparing
                        listening -> R.string.asr_finish; else -> R.string.speak_start_short }
                    val micDescription = stringResource(micLabel)
                    val tag = if (voiceSource == SpeakInputSource.Cloud) "start-cloud-asr" else "start-local-asr"
                    val micEnabled = !locked && !permissionPending && !session.translation.running && !session.translationStopping &&
                        (!busy || listening || asr.phase == RecognitionPhase.Finishing)
                    val callbacks = rememberUpdatedState(Triple<(Boolean) -> Unit, () -> Unit, () -> Unit>(::microphone,
                        { session.finishRecording() }, { session.cancelRecording() }))
                    val armedCallback = rememberUpdatedState<(Boolean) -> Unit>({ cancelArmed = it })
                    val enabledCallback = rememberUpdatedState(micEnabled)
                    val gesture = Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!enabledCallback.value) return@awaitEachGesture
                            down.consume()
                            var held = false
                            var armed = false
                            try {
                                val released = withTimeoutOrNull(300) { waitForUpOrCancellation() != null }
                                if (released == true) callbacks.value.first(false)
                                else if (released == null && !session.busy &&
                                    currentEvent.changes.any { it.id == down.id && it.pressed }
                                ) {
                                    held = true
                                    callbacks.value.first(true)
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        armed = change.position.y - down.position.y < -56.dp.toPx()
                                        armedCallback.value(armed)
                                        if (change.isConsumed) { callbacks.value.third(); held = false; break }
                                        change.consume()
                                        if (!change.pressed) {
                                            if (armed || session.asr.phase != RecognitionPhase.Listening) callbacks.value.third() else callbacks.value.second()
                                            held = false; break
                                        }
                                    }
                                }
                            } finally {
                                if (held) callbacks.value.third()
                                armedCallback.value(false)
                            }
                        }
                    }
                    Box(Modifier.then(if (empty) Modifier.weight(1f) else Modifier.width(48.dp)).height(48.dp).clip(RoundedCornerShape(24.dp))
                        .then(gesture).testTag(tag).semantics {
                            role = Role.Button; contentDescription = micDescription
                            if (!micEnabled) disabled() else onClick { microphone(); true }
                        }, contentAlignment = Alignment.Center) {
                        if (preparing || asr.phase == RecognitionPhase.Loading) CircularProgressIndicator(size = 20.dp, strokeWidth = 2.dp, colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = color.onPrimary, backgroundColor = Color.Transparent))
                        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Crossfade(if (listening) SayInIcon.Stop else SayInIcon.Microphone, animationSpec = tween(160)) { icon ->
                                Icon(icon.vector, null, Modifier.size(24.dp), tint = color.onPrimary.copy(alpha = if (micEnabled) 1f else .4f))
                            }
                            if (empty) Text(stringResource(micLabel), fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold, color = color.onPrimary, maxLines = 1)
                        }
                    }
                    if (!empty) Column(Modifier.weight(1f).height(44.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        when {
                            activeCountdown != null -> Unit
                            session.waitingForImeCommit -> Text(stringResource(R.string.speak_confirm_ime),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            asr.phase == RecognitionPhase.Finishing -> Text(stringResource(R.string.asr_finishing),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            listening && asr.autoFinishUnavailable -> Text(stringResource(R.string.asr_auto_finish_unavailable),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            !listening && session.autoStopped && !busy && session.draft.text.isNotBlank() ->
                                Text(stringResource(R.string.speak_auto_stopped_resume),
                                    color = color.onPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            session.interaction.review == DraftReview.TargetUnavailable -> Text(stringResource(
                                if (state.ready && !state.autoTextSupported) R.string.speak_auto_update_desktop else R.string.speak_auto_target_unavailable),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            session.interaction.review == DraftReview.TargetChanged -> Text(stringResource(R.string.receipt_automatic_target_changed),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            !state.ready && !busy && !pending && !uncertain && draft.text.isNotBlank() -> Text(
                                stringResource(if (state.replacingPair) R.string.connection_replace_pairing else connectionStatusLabel(state)),
                                Modifier.testTag("draft-send-blocked").semantics { liveRegion = LiveRegionMode.Polite },
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            automaticPolicy && state.ready && sendable && !busy -> Text(
                                stringResource(R.string.speak_send_after_delay, session.autoSendSeconds),
                                color = color.onPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            cancelArmed -> Text(stringResource(R.string.speak_release_cancel), color = color.onPrimary, fontSize = 14.sp, maxLines = 1)
                            preparing || asr.phase == RecognitionPhase.Loading -> Text(stringResource(R.string.speak_preparing), color = color.onPrimary, fontSize = 14.sp, maxLines = 1)
                            else -> {
                                VoiceWaveform(asr.audioLevel, listening, color.onPrimary)
                                Text(if (uncertain) stringResource(R.string.speak_review_short) else buildString {
                                    if (listening) {
                                        val listeningLabel = if (session.continuousDictation)
                                            R.string.speak_continuous_listening_short else R.string.speak_listening_short
                                        append(stringResource(listeningLabel))
                                        append(" · ")
                                    }
                                    if (recordingSeconds > 0 || listening) append("%02d:%02d".format(recordingSeconds / 60, recordingSeconds % 60))
                                    if (!listening) {
                                        if (isNotEmpty()) append(" · ")
                                        append(stringResource(R.string.speak_count_short, draft.text.codePointCount(0, draft.text.length)))
                                    }
                                }, fontSize = if (listening) 12.sp else 14.sp, color = color.onPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (!empty) {
                        val allowSend = if (listening) session.recordingCanFinish && state.ready else sendable && !busy
                        val sendLabel = when {
                            uncertain -> stringResource(R.string.speak_review_short)
                            listening && session.recordingUsesAutoSend -> stringResource(R.string.speak_finish_auto_send)
                            listening -> stringResource(R.string.speak_finish_send)
                            automaticPolicy && state.ready -> stringResource(R.string.speak_send_after_delay, session.autoSendSeconds)
                            else -> stringResource(R.string.speak_send_to_computer)
                        }
                        val sendDescription = when {
                            pending -> stringResource(checkNotNull(currentReceiptTitle))
                            slowFinal -> stringResource(R.string.asr_finishing)
                            injectedFeedback -> stringResource(R.string.receipt_injected)
                            else -> sendLabel
                        }
                        val cancelDescription = stringResource(R.string.speak_cancel_send)
                        Box(Modifier.size(48.dp)) {
                            IconButton({
                                when {
                                    activeCountdown != null -> session.cancelAutoSend()
                                    session.waitingForImeCommit -> session.cancelImeSend()
                                    uncertain -> connect()
                                    listening -> session.finishRecording(andSend = !session.recordingUsesAutoSend)
                                    !state.ready -> connect()
                                    automaticPolicy -> session.requestAutoSend()
                                    else -> onSend()
                                }
                            }, Modifier.size(48.dp).clip(RoundedCornerShape(24.dp))
                                .background(if (allowSend || pending || activeCountdown != null) color.onPrimary.copy(alpha = .12f) else Color.Transparent)
                                .testTag(if (activeCountdown != null || session.waitingForImeCommit) "cancel-auto-send" else "send-draft")
                                .alpha(if (activeCountdown != null) 1f else if (preparing || asr.phase == RecognitionPhase.Loading || listening && !session.recordingCanFinish) 0f else 1f)
                                .semantics {
                                    role = Role.Button
                                    contentDescription = if (activeCountdown != null || session.waitingForImeCommit) cancelDescription else sendDescription
                                    if (activeCountdown == null && (cancelArmed || !(allowSend || uncertain))) disabled()
                                },
                                enabled = if (activeCountdown != null) true else !cancelArmed && (allowSend || uncertain)) {
                                if (activeCountdown != null) {
                                    Text(stringResource(R.string.speak_countdown_number, session.secondsRemaining),
                                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color.onPrimary)
                                } else if (session.waitingForImeCommit) Icon(SayInIcon.Close.vector, null, Modifier.size(20.dp), tint = color.onPrimary)
                                else if (waitingForReceipt || slowFinal) CircularProgressIndicator(size = 20.dp, strokeWidth = 2.dp, colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = color.onPrimary, backgroundColor = Color.Transparent))
                                else Crossfade(when { uncertain -> SayInIcon.Alert; injectedFeedback -> SayInIcon.Check
                                    pending -> SayInIcon.Alert
                                    session.submitted?.state == "failed" -> SayInIcon.Retry; else -> SayInIcon.Send }, animationSpec = tween(160)) { icon ->
                                    Icon(icon.vector, null, Modifier.size(24.dp),
                                        tint = color.onPrimary.copy(alpha = if (allowSend || uncertain || injectedFeedback) 1f else .3f))
                                }
                            }
                            if (activeCountdown != null) CountdownRing(countdownProgress, Modifier.matchParentSize().padding(1.dp), alpha = 1f)
                        }
                    }
                }
            }
        }
        if (draftRemoval != null && removalNoticeVisible) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp)
            .background(color.onSurface, RoundedCornerShape(28.dp)).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val message = if (draftRemoval.selectionOnly) R.string.draft_tool_selection_deleted else R.string.speak_cleared
            Text(stringResource(message), fontSize = 13.sp, color = color.surface)
            TextButton(stringResource(R.string.speak_undo), { session.undoDraftRemoval() }, Modifier.testTag("undo-clear"),
                minHeight = 48.dp, enabled = session.canUndo, colors = plainTextButtonColors())
        }
        assistNotice?.let { message ->
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp).padding(horizontal = 16.dp)
                .background(color.onSurface, RoundedCornerShape(28.dp)).padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }.testTag("assist-dismiss-notice")) {
                Text(stringResource(message), fontSize = 13.sp, color = color.surface)
            }
        }
        toolNotice?.let { message ->
            Row(Modifier.align(Alignment.BottomCenter)
                .padding(bottom = if (assistNotice != null || removalNoticeVisible) 140.dp else 84.dp)
                .padding(horizontal = 16.dp)
                .background(color.onSurface, RoundedCornerShape(28.dp)).padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }.testTag("tool-notice")) {
                Text(stringResource(message), fontSize = 13.sp, color = color.surface)
            }
        }
        SendModeBottomSheet(
            session = session,
            show = showSendMode && sendModeAvailable,
            onDismiss = { showSendMode = false },
            onDismissFinished = {
                val openSettings = openSendSettingsOnDismiss
                openSendSettingsOnDismiss = false
                if (openSettings && sendModeAvailable) onSendPolicySettings()
            },
            onSettings = {
                openSendSettingsOnDismiss = true
                showSendMode = false
            },
        )
    }
    ClearTargetSheet(
        id = clearTargetId,
        action = desktopInputAction,
        state = state,
        available = clearTargetAvailable && !busy && !locked,
        repository = clearTargetRepository,
        onIdChange = { clearTargetId = it },
    )
    RecognitionEngineBottomSheet(
        show = showEngine,
        current = currentEngine,
        localModel = session.currentRecognitionModel.name.takeIf { localEngineReady },
        cloudProvider = cloudProvider,
        onDismiss = { closeEnginePicker() },
        onDismissFinished = {
            val action = onEnginePickerClosed
            onEnginePickerClosed = null
            action?.invoke()
        },
        onChoose = { engine ->
            if (canChangeDelivery && showEngine) {
                when {
                    engine == SpeakInputSource.Local && !localEngineReady -> closeEnginePicker {
                        modelPreparationCategory = ModelCategory.Recognition
                    }
                    engine == SpeakInputSource.Cloud && cloudProvider == null -> closeEnginePicker(onConfigureCloud)
                    else -> selectEngine(engine)
                }
            }
        },
        onSettings = { closeEnginePicker(onRecognitionSettings) },
    )
    LocalModelPreparationSheet(session, modelPreparationCategory) { modelPreparationCategory = null }
    PolishSheet(session, showPolish, { showPolish = false }, onConfigurePolish)
    AssistPanel(
        show = showAssist,
        openGeneration = assistGeneration,
        session = session,
        phrases = phrases,
        ticket = assistTicket,
        initialTab = assistTab,
        onTicket = { assistTicket = it },
        onTab = { tab ->
            assistTab = tab
            presentation.edit().putString("assist_tab", if (tab == AssistTab.Phrases) "phrases" else "clipboard").apply()
        },
        onDismiss = ::closeAssist,
    )

}

@Composable
private fun CountdownRing(progress: Float, modifier: Modifier = Modifier, alpha: Float = 1f) {
    val color = MiuixTheme.colorScheme.onPrimary
    Canvas(modifier) {
        val stroke = 2.5.dp.toPx()
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = color.copy(alpha = .25f * alpha),
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = color.copy(alpha = alpha),
            startAngle = -90f,
            sweepAngle = (360f * progress).coerceIn(0f, 360f),
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun DraftInformation(
    state: ClientState,
    draft: androidx.compose.ui.text.input.TextFieldValue,
    count: Int,
    countWorthShowing: Boolean,
    sendMode: SpeakSendMode,
    header: DraftHeaderSettings,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    actionCount: Int,
    actions: @Composable RowScope.() -> Unit,
) {
    val color = MiuixTheme.colorScheme
    val connected = state.connection == Connection.ONLINE && !state.paused && state.active
    val application = when {
        state.connection != Connection.ONLINE -> stringResource(R.string.speak_computer_offline)
        state.paused -> stringResource(R.string.speak_computer_paused)
        !state.active || state.foregroundApplication == null -> stringResource(R.string.speak_computer_unknown)
        else -> stringResource(R.string.speak_computer_current, state.foregroundApplication.name)
    }
    val visibleName = when {
        state.connection != Connection.ONLINE -> stringResource(R.string.speak_computer_offline)
        state.paused -> stringResource(R.string.speak_computer_paused)
        !state.active || state.foregroundApplication == null -> stringResource(R.string.speak_computer_unknown)
        else -> state.foregroundApplication.name
    }
    val generic = if (connected) stringResource(R.string.speak_computer_connected) else application
    val countText = when {
        !draft.selection.collapsed -> pluralStringResource(R.plurals.speak_selected_count, count, count)
        count >= 3600 -> stringResource(R.string.speak_limit_count, count, 4000)
        else -> pluralStringResource(R.plurals.speak_character_count, count, count)
    }
    val description = stringResource(R.string.speak_computer_description, application)
    val density = LocalDensity.current
    val textStyle = MiuixTheme.textStyles.main.copy(fontSize = 12.sp)
    val measurer = rememberTextMeasurer()
    val countWidth = with(density) { measurer.measure(countText, textStyle).size.width.toDp() } + 12.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val visible = header.visibleEntries
        val showAppName = header.isVisible(DraftHeaderItem.AppName)
        val applicationIcon = state.foregroundApplication?.icon
            .takeIf { header.isVisible(DraftHeaderItem.AppIcon) && connected }
        // The mode pill belongs to the app-name item and only shows with that name.
        val showPolicy = showAppName && connected && state.foregroundApplication != null &&
            !countWorthShowing && maxWidth >= 260.dp
        val iconWidth = if (applicationIcon != null) 24.dp else 0.dp
        val pillWidth = if (showPolicy) 64.dp else 0.dp
        val actionsWidth = 48.dp * actionCount
        val minNameWidth = if (showAppName) 48.dp else 0.dp
        val showCount = countWorthShowing &&
            maxWidth >= iconWidth + pillWidth + minNameWidth + actionsWidth + countWidth + 24.dp
        val reservedCount = if (showCount) countWidth else 0.dp
        val nameMax = (maxWidth - iconWidth - pillWidth - actionsWidth - reservedCount - 24.dp)
            .coerceAtLeast(40.dp)
        val lastAppInfoIndex = visible.indexOfLast {
            it.item == DraftHeaderItem.AppIcon || it.item == DraftHeaderItem.AppName
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (lastAppInfoIndex < 0) Spacer(Modifier.weight(1f))
            visible.forEachIndexed { index, entry ->
                when (entry.item) {
                    DraftHeaderItem.AppIcon -> if (applicationIcon != null) {
                        Image(
                            applicationIcon.asImageBitmap(), null,
                            Modifier.size(18.dp).testTag("foreground-application-icon"),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    DraftHeaderItem.AppName -> if (showAppName) {
                        Text(
                            if (connected && state.foregroundApplication != null) visibleName else generic,
                            Modifier.widthIn(max = nameMax).testTag("foreground-application")
                                .clearAndSetSemantics { contentDescription = description; liveRegion = LiveRegionMode.Polite },
                            fontSize = 12.sp, color = color.onSurfaceSecondary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (showPolicy) {
                            Spacer(Modifier.width(6.dp))
                            SpeakPolicyChip(sendMode)
                        }
                    }
                    DraftHeaderItem.Undo -> DraftIcon(
                        SayInIcon.Undo, R.string.speak_undo, "undo-draft", canUndo, onClick = onUndo,
                    )
                    DraftHeaderItem.Redo -> DraftIcon(
                        SayInIcon.Redo, R.string.speak_redo, "redo-draft", canRedo, onClick = onRedo,
                    )
                }
                if (index == lastAppInfoIndex) Spacer(Modifier.weight(1f))
            }
            actions()
            if (showCount) Text(
                countText,
                Modifier.padding(start = 8.dp).testTag("draft-character-count"),
                fontSize = 12.sp,
                color = if (count >= 3600) color.primary else color.onSurfaceSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SpeakPolicyChip(mode: SpeakSendMode) {
    val automatic = mode == SpeakSendMode.Automatic
    val background = if (automatic) MiuixTheme.colorScheme.primary.copy(alpha = .11f)
    else MiuixTheme.colorScheme.surfaceContainerHigh
    val foreground = if (automatic) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceSecondary
    val description = stringResource(
        R.string.speak_policy_description,
        stringResource(if (automatic) R.string.settings_policy_auto else R.string.settings_policy_manual),
    )
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(background)
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .clearAndSetSemantics { contentDescription = description }
            .testTag("foreground-policy"),
    ) {
        Text(
            stringResource(if (automatic) R.string.speak_policy_auto_short else R.string.speak_policy_manual_short),
            fontSize = 10.sp, fontWeight = FontWeight.Medium, color = foreground,
        )
    }
}

internal fun draftCharacterCount(draft: androidx.compose.ui.text.input.TextFieldValue): Int =
    if (draft.selection.collapsed) draft.text.codePointCount(0, draft.text.length)
    else draft.text.codePointCount(draft.selection.min, draft.selection.max)

@Composable
private fun DraftIcon(icon: SayInIcon, label: Int, tag: String, enabled: Boolean = true, progress: Boolean = false,
                      modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    val description = stringResource(label)
    IconButton(onClick, Modifier.size(DraftToolWidth).clip(RoundedCornerShape(12.dp))
        .background(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = .12f) else Color.Transparent)
        .testTag(tag).semantics { contentDescription = description; role = Role.Button; this.selected = selected; if (!enabled) disabled() }
        .then(modifier), enabled = enabled) {
        if (progress) CircularProgressIndicator(size = 19.dp, strokeWidth = 2.dp)
        else Icon(icon.vector, null, Modifier.size(21.dp),
            tint = (if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceSecondary).copy(alpha = if (enabled) 1f else .25f))
    }
}

@Composable
private fun VoiceWaveform(level: Float, listening: Boolean, color: Color) {
    val height by animateFloatAsState(if (listening) 1f else 0f, tween(180))
    var levels by remember { mutableStateOf(List(23) { 0f }) }
    LaunchedEffect(level, listening) {
        if (listening) levels = levels.drop(1) + level.coerceIn(0f, 1f)
    }
    if (height > 0f) Canvas(Modifier.fillMaxWidth().height((22 * height).dp).alpha(height)) {
        val step = minOf(5.dp.toPx(), size.width / levels.size)
        val left = (size.width - step * (levels.size - 1)) / 2
        levels.forEachIndexed { index, sample ->
            val bar = (3.dp.toPx() + sample * 17.dp.toPx()).coerceAtMost(size.height)
            drawLine(color, androidx.compose.ui.geometry.Offset(left + index * step, (size.height - bar) / 2),
                androidx.compose.ui.geometry.Offset(left + index * step, (size.height + bar) / 2), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun plainTextButtonColors() = ButtonDefaults.textButtonColors(
    color = Color.Transparent,
    disabledColor = Color.Transparent,
    textColor = MiuixTheme.colorScheme.primary,
    disabledTextColor = MiuixTheme.colorScheme.onSurfaceSecondary.copy(alpha = .45f),
)

private fun recognitionIssueText(issue: RecognitionIssue): Int = when (issue) {
    RecognitionIssue.Permission -> R.string.asr_permission_denied
    RecognitionIssue.Model -> R.string.asr_model_error
    RecognitionIssue.Microphone -> R.string.asr_microphone_error
    RecognitionIssue.RecordingLimit -> R.string.local_model_recording_limit
    RecognitionIssue.TooSlow -> R.string.asr_too_slow
    RecognitionIssue.Recognition -> R.string.asr_recognition_error
    RecognitionIssue.NoSpeech -> R.string.asr_no_speech
    RecognitionIssue.CloudConfiguration -> R.string.cloud_error_configuration
    RecognitionIssue.CloudNetwork -> R.string.cloud_error_network
    RecognitionIssue.CloudAuthentication -> R.string.cloud_error_authentication
    RecognitionIssue.CloudAccessDenied -> R.string.cloud_error_access_denied
    RecognitionIssue.CloudQuota -> R.string.cloud_error_quota
    RecognitionIssue.CloudTimeout -> R.string.cloud_error_timeout
    RecognitionIssue.CloudProtocol -> R.string.cloud_error_protocol
    RecognitionIssue.CloudService -> R.string.cloud_error_service
}

internal fun sourceLabel(source: SpeakInputSource): Int = when (source) {
    SpeakInputSource.Local -> R.string.speak_source_local
    SpeakInputSource.Cloud -> R.string.speak_source_cloud
    SpeakInputSource.Keyboard -> R.string.speak_source_keyboard
}
