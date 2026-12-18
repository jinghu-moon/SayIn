package seeyuer.sayin.config

import java.util.Collections
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.LocalSilence
import seeyuer.sayin.asr.parseHotwords
import seeyuer.sayin.data.PhraseCodec
import seeyuer.sayin.data.PhraseLibraryState
import seeyuer.sayin.designsystem.AppearanceMode
import seeyuer.sayin.polish.PolishMaxTokensField
import seeyuer.sayin.polish.PolishPrompts
import seeyuer.sayin.polish.PolishScene
import seeyuer.sayin.polish.PolishThinking
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.translation.TranslationDirection
import seeyuer.sayin.ui.AppSendPolicy
import seeyuer.sayin.ui.DraftHeaderItem
import seeyuer.sayin.ui.DraftHeaderSettings
import seeyuer.sayin.ui.DraftTextAppearance
import seeyuer.sayin.ui.DraftTextSettings
import seeyuer.sayin.ui.DraftTool
import seeyuer.sayin.ui.DraftToolEntry
import seeyuer.sayin.ui.DraftToolSide
import seeyuer.sayin.ui.SpeakInputSource
import seeyuer.sayin.ui.SpeakInteraction
import seeyuer.sayin.ui.SpeakSendMode
import seeyuer.sayin.ui.defaultDraftTools
import seeyuer.sayin.ui.defaultQuickDraftTools

internal const val CONFIG_MAX_PAYLOAD_BYTES = 4 * 1024 * 1024

internal val configJson = Json { encodeDefaults = true }

@Serializable
internal data class ConfigVersion(val keyId: String, val revision: Long)

@Serializable
internal data class ConfigEnvelope(
    val version: ConfigVersion,
    val config: AppConfig,
    @Required val schemaVersion: Int = 1,
) {
    override fun toString() = "ConfigEnvelope(revision=${version.revision})"
}

@Serializable
internal data class AppConfig(
    @Required val core: CoreConfig = CoreConfig(),
    @Required val accounts: List<ServiceAccount> = emptyList(),
    @Required val lexicon: LexiconConfig = LexiconConfig(),
) {
    fun account(id: String?) = accounts.firstOrNull { it.id == id }

    override fun toString() = "AppConfig(accounts=${accounts.size})"

    fun validatedSnapshot(): AppConfig {
        require(accounts.size <= 40 && accounts.map(ServiceAccount::id).toSet().size == accounts.size)
        accounts.forEach(ServiceAccount::validate)
        val asr = core.asr
        require(asr.lastVoiceSource.isRecognition && asr.silenceMillis in LocalSilence.options)
        require(asr.modelId == null || modelIdPattern.matches(asr.modelId))
        for ((provider, id) in asr.accounts) {
            val scope = requireNotNull(account(id)).scope
            require(when (provider) {
                CloudProvider.Doubao -> scope is AuthScope.Doubao
                CloudProvider.Qwen -> scope is AuthScope.QwenAsr
                CloudProvider.Tencent -> scope is AuthScope.TencentAsr
                CloudProvider.DeepSeek -> scope.allowsDeepSeekAsr &&
                    (scope == AuthScope.DeepSeekAsr || core.polish.profiles.any { it.accountId == id })
            })
        }

        val send = core.send
        require(send.seconds in SpeakInteraction.MIN_DELAY_SECONDS..SpeakInteraction.MAX_DELAY_SECONDS)
        require(send.rules.all { (app, policy) -> app.isNotBlank() && policy != AppSendPolicy.Inherit })

        val translation = core.translation
        require(translation.modelId == null || modelIdPattern.matches(translation.modelId))
        require(TranslationDirection.decode(translation.direction) != null)
        for ((provider, direction) in translation.cloudDirections) {
            require(provider.languages.supports(requireNotNull(TranslationDirection.decode(direction))))
        }
        for ((provider, id) in translation.accounts) {
            val account = requireNotNull(account(id))
            require(when (provider) {
                CloudTranslationProvider.Azure -> account.scope is AuthScope.Azure
                CloudTranslationProvider.Google -> account.scope == AuthScope.Google
                CloudTranslationProvider.Qwen, CloudTranslationProvider.Tencent -> {
                    val profile = core.polish.profiles.firstOrNull { it.accountId == id }
                    profile != null && provider.endpoint(account.polishConfig(profile, eligibilityOnly = true)) != null
                }
                CloudTranslationProvider.Bilibili -> false
            })
        }

        val polish = core.polish
        require(PolishPrompts.validateTargetLanguage(polish.targetLanguage) == null)
        require(polish.appRules.keys.none(String::isBlank))
        require(polish.profiles.size <= 32 && polish.profiles.map(PolishProfile::accountId).toSet().size == polish.profiles.size)
        for (profile in polish.profiles) {
            require(profile.revision > 0 && requireNotNull(account(profile.accountId)).polishConfig(profile, eligibilityOnly = true)?.validate() == null)
            require(account(profile.accountId)?.scope is AuthScope.Polish)
        }
        require(polish.activeId == null || polish.profiles.any { it.accountId == polish.activeId })
        require(polish.localModelId == null || modelIdPattern.matches(polish.localModelId))
        require(!polish.auto || when (polish.processing) {
            RefinementProcessing.Local -> polish.localModelId != null
            RefinementProcessing.Cloud -> polish.activeId != null
        })

        val ball = core.ui.ball
        require(ball.size in 44..72 && ball.alpha in 0.35f..1f && ball.peek in 0.30f..0.70f && ball.iconSize in 0.40f..0.70f)
        require(ball.doubleTap in setOf("card", "record") && ball.hiddenApps.none(String::isBlank))
        require(parseHotwords(lexicon.asrHotwords.joinToString("\n")) == lexicon.asrHotwords)
        PhraseCodec.encode(lexicon.phrases)
        return copy(
            core = core.copy(
                ui = core.ui.copy(
                    home = core.ui.home.validatedSnapshot(),
                    quick = core.ui.quick.validatedSnapshot(),
                    ball = ball.copy(hiddenApps = Collections.unmodifiableSet(LinkedHashSet(ball.hiddenApps))),
                ),
                asr = asr.copy(accounts = asr.accounts.frozen()),
                send = send.copy(rules = send.rules.frozen()),
                translation = translation.copy(cloudDirections = translation.cloudDirections.frozen(), accounts = translation.accounts.frozen()),
                polish = polish.copy(profiles = polish.profiles.frozen(), appRules = polish.appRules.frozen()),
            ),
            accounts = accounts.frozen(),
            lexicon = lexicon.copy(
                asrHotwords = lexicon.asrHotwords.frozen(),
                phrases = lexicon.phrases.copy(phrases = lexicon.phrases.phrases.frozen()),
            ),
        )
    }

    private companion object { val modelIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}") }
}

@Serializable
internal data class CoreConfig(
    @Required val ui: UiConfig = UiConfig(),
    @Required val asr: AsrConfig = AsrConfig(),
    @Required val send: SendConfig = SendConfig(),
    @Required val translation: TranslationConfig = TranslationConfig(),
    @Required val polish: PolishPreferences = PolishPreferences(),
) {
    override fun toString() = "CoreConfig"
}

@Serializable
internal data class UiConfig(
    @Required val appearance: AppearanceMode = AppearanceMode.SYSTEM,
    @Required val keepAwake: Boolean = false,
    @Required val home: DraftProfile = DraftProfile(defaultDraftTools()),
    @Required val quick: DraftProfile = DraftProfile(defaultQuickDraftTools()),
    @Required val ball: QuickBallConfig = QuickBallConfig(),
)

@Serializable
internal data class DraftProfile(
    val tools: List<DraftToolEntry>,
    @Required val header: DraftHeaderSettings = DraftHeaderSettings(),
    @Required val side: DraftToolSide = DraftToolSide.Start,
    @Required val text: DraftTextSettings = DraftTextSettings(),
) {
    fun validatedSnapshot(): DraftProfile {
        require(tools.size == DraftTool.entries.size && tools.map { it.tool }.toSet().size == tools.size)
        require(header.entries.size == DraftHeaderItem.entries.size && header.entries.map { it.item }.toSet().size == header.entries.size)
        require(text.scale == DraftTextAppearance.normalize(text.scale))
        require(text.lineSpacing == DraftTextAppearance.normalizeLineSpacing(text.lineSpacing))
        require(text.paragraphSpacing == DraftTextAppearance.normalizeParagraphSpacing(text.paragraphSpacing.toFloat()))
        return copy(tools = tools.frozen(), header = header.copy(entries = header.entries.frozen()))
    }
}

@Serializable
internal data class QuickBallConfig(
    @Required val size: Int = 56,
    @Required val alpha: Float = 0.5f,
    @Required val doubleTap: String = "card",
    @Required val background: Int = 0xFFF3F3F1.toInt(),
    @Required val icon: Int = 0xFF252525.toInt(),
    @Required val peek: Float = 0.41f,
    @Required val iconSize: Float = 0.58f,
    @Required val keepWhole: Boolean = false,
    @Required val hiddenApps: Set<String> = emptySet(),
)

@Serializable
internal data class AsrConfig(
    @Required val source: SpeakInputSource = SpeakInputSource.Cloud,
    @Required val lastVoiceSource: SpeakInputSource = SpeakInputSource.Cloud,
    @Required val modelId: String? = null,
    @Required val provider: CloudProvider = CloudProvider.Doubao,
    @Required val continuous: Boolean = false,
    @Required val silenceMillis: Int = LocalSilence.DefaultMillis,
    @Required val accounts: Map<CloudProvider, String> = emptyMap(),
)

@Serializable
internal data class SendConfig(
    @Required val mode: SpeakSendMode = SpeakSendMode.Manual,
    @Required val seconds: Int = SpeakInteraction.DEFAULT_DELAY_SECONDS,
    @Required val rules: Map<String, AppSendPolicy> = emptyMap(),
)

@Serializable
internal data class TranslationConfig(
    @Required val cloud: Boolean = false,
    @Required val provider: CloudTranslationProvider = CloudTranslationProvider.Qwen,
    @Required val modelId: String? = null,
    @Required val direction: String = TranslationDirection.Default.encode(),
    @Required val cloudDirections: Map<CloudTranslationProvider, String> = emptyMap(),
    @Required val accounts: Map<CloudTranslationProvider, String> = emptyMap(),
)

@Serializable
internal enum class RefinementProcessing { Local, Cloud }

@Serializable
internal data class PolishPreferences(
    @Required val profiles: List<PolishProfile> = emptyList(),
    @Required val activeId: String? = null,
    @Required val targetLanguage: String = "en",
    @Required val appRulesEnabled: Boolean = true,
    @Required val appRules: Map<String, PolishScene> = emptyMap(),
    @Required val customRewrite: String = "",
    @Required val streaming: Boolean = false,
    @Required val auto: Boolean = false,
    @SerialName("processing") val processingOverride: RefinementProcessing? = null,
    val localModelId: String? = null,
) {
    val processing get() = processingOverride ?: if (activeId == null) RefinementProcessing.Local else RefinementProcessing.Cloud

    override fun toString() = "PolishPreferences(profiles=${profiles.size})"
}

@Serializable
internal data class PolishProfile(
    val accountId: String,
    val model: String,
    val apiVersion: String,
    val maxTokensField: PolishMaxTokensField,
    val thinking: PolishThinking,
    val revision: Long,
)

@Serializable
internal data class LexiconConfig(
    @Required val asrHotwords: List<String> = emptyList(),
    @Required val polishHotwords: String = "",
    @Required val phrases: PhraseLibraryState = PhraseLibraryState(),
) {
    override fun toString() = "LexiconConfig(phrases=${phrases.phrases.size})"
}

private fun <T> List<T>.frozen(): List<T> = Collections.unmodifiableList(ArrayList(this))
private fun <K, V> Map<K, V>.frozen(): Map<K, V> = Collections.unmodifiableMap(LinkedHashMap(this))
