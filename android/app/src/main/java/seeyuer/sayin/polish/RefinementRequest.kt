package seeyuer.sayin.polish

import java.util.Locale
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.PolishPreferences
import seeyuer.sayin.config.RefinementProcessing

internal fun AppConfig.activeRefinementAccount(): PolishConfig? {
    if (core.polish.processing != RefinementProcessing.Cloud) return null
    val profile = core.polish.profiles.firstOrNull { it.accountId == core.polish.activeId } ?: return null
    return account(profile.accountId)?.polishConfig(profile)?.takeIf { it.key.isNotBlank() }
}

internal fun PolishPreferences.refinementParameters(): PolishPreferences =
    copy(profiles = emptyList(), auto = false,
        processingOverride = processing,
        activeId = activeId.takeIf { processing == RefinementProcessing.Cloud },
        localModelId = localModelId.takeIf { processing == RefinementProcessing.Local })

internal fun PolishPreferences.refinementPreferenceProblem(terms: String): PolishFailure? = when {
    !PolishPreferenceRules.validTerms(terms) -> PolishFailure.InvalidTerms
    !PolishPreferenceRules.validPrompt(customRewrite) -> PolishFailure.InvalidInstruction
    else -> null
}

internal data class RefinementMessages(val system: String, val user: String)

internal fun interface RefinementBackend {
    suspend fun run(
        request: RefinementRequest,
        cancellation: RefinementCancellation,
        onPreview: (String) -> Unit,
    ): RefinementResult
}

internal data class RefinementRequest(
    val messages: RefinementMessages,
    val original: String,
    val mode: PolishMode,
    val targetLanguage: String?,
    val streaming: Boolean,
) {
    fun preview(text: String): String {
        val complete = if (text.lastOrNull()?.isHighSurrogate() == true) text.dropLast(1) else text
        val lastEntity = complete.substringAfterLast('&', missingDelimiterValue = complete)
        val unfinishedEntity = "&$lastEntity"
        val prefix = if ('&' in complete && entities.any { it.length > unfinishedEntity.length && it.startsWith(unfinishedEntity) }) {
            complete.dropLast(unfinishedEntity.length)
        } else complete
        val body = PolishPrompts.unescapeOutput(prefix, original)
        if (body.length > 8_000 || '\uFFFD' in body || controls.any(body::contains)) return ""
        val pending = controls.maxOf { marker ->
            (minOf(marker.length - 1, body.length) downTo 1).firstOrNull { body.endsWith(marker.take(it)) } ?: 0
        }
        return body.dropLast(pending)
    }

    fun validate(output: String, durationMillis: Long): RefinementResult {
        val restored = PolishPrompts.restoreOutput(output, original)
        val problem = PolishPrompts.restoredOutputProblem(restored, original, mode, targetLanguage)
        return if (problem == null) RefinementResult.Completed(restored, durationMillis)
        else RefinementResult.Failed(if (problem == "too_long") PolishFailure.TooLarge else PolishFailure.InvalidResponse)
    }

    companion object {
        private val entities = listOf("&amp;", "&amp;amp;", "&amp;lt;", "&amp;gt;", "&lt;", "&gt;")
        private val controls = listOf("<think", "</think", "<tool", "</tool", "<|", "<｜", "<input_text", "</input_text")

        fun prepare(
            original: String,
            mode: PolishMode,
            source: PolishSource,
            targetLanguage: String?,
            style: PolishTranslateStyle?,
            application: String?,
            preferences: PolishPreferences,
            terms: String,
        ): RefinementRequest? {
            if (original.isBlank() || preferences.refinementPreferenceProblem(terms) != null ||
                mode == PolishMode.Custom && preferences.customRewrite.isBlank()) return null
            val target = if (mode == PolishMode.Translate) {
                PolishPrompts.canonicalTargetLanguage(targetLanguage ?: preferences.targetLanguage) ?: return null
            } else null
            val app = application.takeIf { preferences.appRulesEnabled }
            val override = app?.trim()?.lowercase(Locale.ROOT)?.let(preferences.appRules::get)
            val scene = override ?: PolishScene.forApplication(app)
            val translationStyle = if (mode != PolishMode.Translate) null else style
                ?: if (override == null) PolishPrompts.autoTranslateStyle(app) else when (override) {
                    PolishScene.Chat -> PolishTranslateStyle.Chat
                    PolishScene.Email, PolishScene.Docs -> PolishTranslateStyle.Formal
                    PolishScene.Code -> PolishTranslateStyle.Tech
                    else -> null
                }
            val system = PolishPrompts.system(
                mode, target, app.takeIf { override == null },
                customRewrite = preferences.customRewrite.takeIf { mode == PolishMode.Custom },
                scene = scene, hotwords = terms, source = source, style = translationStyle,
                userStyle = preferences.customRewrite.takeIf { mode != PolishMode.Custom },
            )
            return RefinementRequest(RefinementMessages(system, PolishPrompts.user(original)), original, mode,
                target, preferences.streaming)
        }
    }
}

internal sealed interface RefinementResult {
    data class Completed(val text: String, val durationMillis: Long) : RefinementResult
    data class Failed(val reason: PolishFailure) : RefinementResult
}

internal class RefinementCancellation {
    @Volatile var cancelled = false
        private set
    private var stop: (() -> Unit)? = null

    @Synchronized fun attach(action: () -> Unit): Boolean {
        if (cancelled) return false
        stop = action
        return true
    }

    @Synchronized fun cancel() {
        cancelled = true
        stop?.invoke()
        stop = null
    }
}
