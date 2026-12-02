package seeyuer.sayin.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.roundToInt

internal enum class DraftTextAlignment(val id: String, val textAlign: TextAlign) {
    Left("left", TextAlign.Left),
    Center("center", TextAlign.Center),
    Right("right", TextAlign.Right),
    Justify("justify", TextAlign.Justify);

    companion object {
        fun fromId(id: String?): DraftTextAlignment = entries.firstOrNull { it.id == id } ?: Left
    }
}

internal enum class DraftLineBreakAlgorithm(val id: String) {
    Default("default"),
    HighQuality("high_quality"),
    KnuthPlass("knuth_plass");

    companion object {
        fun fromId(id: String?): DraftLineBreakAlgorithm = entries.firstOrNull { it.id == id } ?: Default
    }
}

internal data class DraftTextSettings(
    val scale: Float = DraftTextAppearance.DEFAULT,
    val lineSpacing: Float = DraftTextAppearance.LINE_SPACING_DEFAULT,
    val alignment: DraftTextAlignment = DraftTextAlignment.Left,
    val paragraphSpacing: Int = DraftTextAppearance.PARAGRAPH_SPACING_MIN,
    val mixedScriptSpacing: Boolean = DraftTextAppearance.MIXED_SCRIPT_SPACING_DEFAULT,
    val lineBreakAlgorithm: DraftLineBreakAlgorithm = DraftLineBreakAlgorithm.Default,
)

/** Presentation preferences shared by the draft editor and its settings preview. */
internal object DraftTextAppearance {
    const val MIN = 0.5f
    const val MAX = 1.5f
    const val DEFAULT = 1.0f

    /** Discrete tenths between [MIN] and [MAX]; the slider exposes 11 stops in total. */
    const val STEPS = 9

    const val LINE_SPACING_MIN = 1.2f
    const val LINE_SPACING_MAX = 2.0f
    const val LINE_SPACING_DEFAULT = 1.6f
    const val LINE_SPACING_STEPS = 7

    const val PARAGRAPH_SPACING_MIN = 0
    const val PARAGRAPH_SPACING_MAX = 24
    private const val PARAGRAPH_SPACING_STEP = 2
    const val PARAGRAPH_SPACING_STEPS = PARAGRAPH_SPACING_MAX / PARAGRAPH_SPACING_STEP - 1
    const val MIXED_SCRIPT_SPACING_DEFAULT = true

    const val PAGE_BASE_SP = 22f
    const val QUICK_BASE_SP = 18f
    private const val PREFS = "presentation"

    private val page = MutableStateFlow(DraftTextSettings())
    private val quick = MutableStateFlow(DraftTextSettings())

    fun settingsFor(surface: DraftToolSurface): StateFlow<DraftTextSettings> =
        stateFor(surface)

    private fun stateFor(surface: DraftToolSurface) = if (surface == DraftToolSurface.Page) page else quick

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, 0).all
        for (surface in DraftToolSurface.entries) {
            stateFor(surface).value = DraftTextSettings(
                scale = normalize(prefs[sizeKey(surface)] as? Float),
                lineSpacing = normalizeLineSpacing(prefs[spacingKey(surface)] as? Float),
                alignment = DraftTextAlignment.fromId(prefs[alignmentKey(surface)] as? String),
                paragraphSpacing = normalizeParagraphSpacing((prefs[paragraphSpacingKey(surface)] as? Int)?.toFloat()),
                mixedScriptSpacing = prefs[mixedScriptSpacingKey(surface)] as? Boolean ?: MIXED_SCRIPT_SPACING_DEFAULT,
                lineBreakAlgorithm = DraftLineBreakAlgorithm.fromId(prefs[lineBreakKey(surface)] as? String),
            )
        }
    }

    fun setScale(context: Context, surface: DraftToolSurface, scale: Float) =
        save(context, surface, stateFor(surface).value.copy(scale = scale))

    fun setLineSpacing(context: Context, surface: DraftToolSurface, spacing: Float) =
        save(context, surface, stateFor(surface).value.copy(lineSpacing = spacing))

    fun setAlignment(context: Context, surface: DraftToolSurface, alignment: DraftTextAlignment) =
        save(context, surface, stateFor(surface).value.copy(alignment = alignment))

    fun setParagraphSpacing(context: Context, surface: DraftToolSurface, spacing: Int) =
        save(context, surface, stateFor(surface).value.copy(paragraphSpacing = spacing))

    fun setMixedScriptSpacing(context: Context, surface: DraftToolSurface, enabled: Boolean) =
        save(context, surface, stateFor(surface).value.copy(mixedScriptSpacing = enabled))

    fun setLineBreakAlgorithm(context: Context, surface: DraftToolSurface, algorithm: DraftLineBreakAlgorithm) =
        save(context, surface, stateFor(surface).value.copy(lineBreakAlgorithm = algorithm))

    fun save(context: Context, surface: DraftToolSurface, settings: DraftTextSettings) {
        val normalized = settings.copy(
            scale = normalize(settings.scale),
            lineSpacing = normalizeLineSpacing(settings.lineSpacing),
            paragraphSpacing = normalizeParagraphSpacing(settings.paragraphSpacing.toFloat()),
        )
        context.getSharedPreferences(PREFS, 0).edit()
            .putFloat(sizeKey(surface), normalized.scale)
            .putFloat(spacingKey(surface), normalized.lineSpacing)
            .putString(alignmentKey(surface), normalized.alignment.id)
            .putInt(paragraphSpacingKey(surface), normalized.paragraphSpacing)
            .putBoolean(mixedScriptSpacingKey(surface), normalized.mixedScriptSpacing)
            .putString(lineBreakKey(surface), normalized.lineBreakAlgorithm.id)
            .apply()
        stateFor(surface).value = normalized
    }

    fun reset(context: Context, surface: DraftToolSurface) = save(context, surface, DraftTextSettings())

    /** The resolved text size in sp before the system font scale is applied. */
    fun fontSizeSp(scale: Float, quick: Boolean): Float =
        (if (quick) QUICK_BASE_SP else PAGE_BASE_SP) * normalize(scale)

    fun lineHeightSp(settings: DraftTextSettings, quick: Boolean): Float =
        fontSizeSp(settings.scale, quick) * normalizeLineSpacing(settings.lineSpacing)

    /** The one-decimal label used by the settings rows, e.g. `1.0`. */
    fun label(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

    /**
     * Clamps a stored or dragged value to the supported range and snaps it to the slider's
     * tenths, so a corrupt preference can never produce unreadable or runaway draft text.
     */
    fun normalize(value: Float?): Float = normalizeTenths(value, MIN..MAX, DEFAULT)

    fun normalizeLineSpacing(value: Float?): Float =
        normalizeTenths(value, LINE_SPACING_MIN..LINE_SPACING_MAX, LINE_SPACING_DEFAULT)

    fun normalizeParagraphSpacing(value: Float?): Int {
        if (value == null || !value.isFinite()) return PARAGRAPH_SPACING_MIN
        val clamped = value.coerceIn(PARAGRAPH_SPACING_MIN.toFloat(), PARAGRAPH_SPACING_MAX.toFloat())
        return (clamped / PARAGRAPH_SPACING_STEP).roundToInt() * PARAGRAPH_SPACING_STEP
    }

    private fun normalizeTenths(value: Float?, range: ClosedFloatingPointRange<Float>, default: Float): Float {
        if (value == null || !value.isFinite()) return default
        return (value.coerceIn(range) * 10f).roundToInt() / 10f
    }

    private fun sizeKey(surface: DraftToolSurface): String =
        if (surface == DraftToolSurface.Page) "draft_text_scale" else "quick_draft_text_scale"

    private fun spacingKey(surface: DraftToolSurface): String =
        if (surface == DraftToolSurface.Page) "draft_line_spacing" else "quick_draft_line_spacing"

    private fun alignmentKey(surface: DraftToolSurface): String =
        if (surface == DraftToolSurface.Page) "draft_text_alignment" else "quick_draft_text_alignment"

    private fun paragraphSpacingKey(surface: DraftToolSurface): String =
        if (surface == DraftToolSurface.Page) "draft_paragraph_spacing" else "quick_draft_paragraph_spacing"

    private fun mixedScriptSpacingKey(surface: DraftToolSurface): String =
        if (surface == DraftToolSurface.Page) "draft_mixed_script_spacing" else "quick_draft_mixed_script_spacing"

    private fun lineBreakKey(surface: DraftToolSurface) = "${surface.id}_draft_line_break"
}

/** The preview and draft editor render exactly the same text style. */
@Composable
internal fun draftTextStyle(quick: Boolean, settings: DraftTextSettings): TextStyle =
    MiuixTheme.textStyles.main.copy(
        fontSize = DraftTextAppearance.fontSizeSp(settings.scale, quick).sp,
        lineHeight = DraftTextAppearance.lineHeightSp(settings, quick).sp,
        textAlign = settings.alignment.textAlign,
        color = MiuixTheme.colorScheme.onSurface,
    ).let { style ->
        when {
            settings.lineBreakAlgorithm == DraftLineBreakAlgorithm.HighQuality -> style.copy(
                lineBreak = LineBreak.Simple.copy(
                    strategy = LineBreak.Strategy.HighQuality,
                    strictness = LineBreak.Strictness.Strict,
                ),
            )
            settings.alignment == DraftTextAlignment.Justify ||
                settings.lineBreakAlgorithm == DraftLineBreakAlgorithm.KnuthPlass ->
                style.copy(lineBreak = LineBreak.Simple.copy(strictness = LineBreak.Strictness.Strict))
            else -> style
        }
    }
