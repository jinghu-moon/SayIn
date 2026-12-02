package seeyuer.sayin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.em

internal class DraftTextFormatting(
    private val settings: DraftTextSettings,
    private val lineJustification: DraftLineJustification? = null,
    private val fixedSpaceStyle: SpanStyle? = null,
    private val knuthPlass: DraftKnuthPlassLayout? = null,
) : VisualTransformation {
    private val paragraphs = DraftParagraphSpacing(settings.paragraphSpacing)
    private val justify = settings.alignment == DraftTextAlignment.Justify

    override fun filter(text: AnnotatedString): TransformedText {
        val mixed = if (settings.mixedScriptSpacing) {
            text.withMixedScriptSpacing(protectExistingSpaces = justify, fixedSpaceStyle = fixedSpaceStyle)
        } else {
            TransformedText(text, OffsetMapping.Identity)
        }
        val spaced = mixed.text
        val formatted = paragraphs.filter(if (justify) spaced.withCompactPunctuation() else spaced).text
        if (knuthPlass != null) {
            val broken = knuthPlass.format(formatted, spaced.text)
            val combined = object : OffsetMapping {
                override fun originalToTransformed(offset: Int) =
                    broken.offsetMapping.originalToTransformed(mixed.offsetMapping.originalToTransformed(offset))

                override fun transformedToOriginal(offset: Int) =
                    mixed.offsetMapping.transformedToOriginal(broken.offsetMapping.transformedToOriginal(offset))
            }
            return TransformedText(broken.text, combined)
        }
        return TransformedText(lineJustification?.apply(formatted, spaced.text) ?: formatted, mixed.offsetMapping)
    }
}

@Composable
internal fun rememberDraftTextFormatting(
    settings: DraftTextSettings,
    style: TextStyle,
    width: Int,
): DraftTextFormatting {
    val justify = settings.alignment == DraftTextAlignment.Justify
    val useKnuthPlass = settings.lineBreakAlgorithm == DraftLineBreakAlgorithm.KnuthPlass
    if (!justify && !useKnuthPlass) {
        return remember(settings) { DraftTextFormatting(settings) }
    }
    val measurer = rememberTextMeasurer()
    val fontSize = with(LocalDensity.current) { style.fontSize.toPx() }
    return remember(settings, style, width, measurer, fontSize) {
        DraftTextFormatting(
            settings,
            lineJustification = if (justify && width > 0 && !useKnuthPlass) {
                DraftLineJustification(measurer, style, width, fontSize)
            } else null,
            fixedSpaceStyle = if (justify && settings.mixedScriptSpacing) {
                measurer.measureFixedScriptSpaceStyle(style)
            } else null,
            knuthPlass = if (useKnuthPlass && width > 0) {
                DraftKnuthPlassLayout(measurer, style, width, fontSize)
            } else null,
        )
    }
}

internal const val OPENING_CJK = "（《〈【〔〖［｛「『"
internal const val CLOSING_CJK = "，。！？、；：）》〉】〕〗］｝」』"
private val compactPunctuation = SpanStyle(letterSpacing = (-0.12f).em)

private fun AnnotatedString.withCompactPunctuation(): AnnotatedString {
    var result: AnnotatedString.Builder? = null
    var start = 0
    while (start < length - 1) {
        var end = start + 1
        while (end < length && canTighten(text[end - 1], text[end])) end++
        if (end > start + 1) {
            if (result == null) result = AnnotatedString.Builder(this)
            result.addStyle(compactPunctuation, start, end)
        }
        start = end
    }
    return result?.toAnnotatedString() ?: this
}

private fun canTighten(left: Char, right: Char): Boolean {
    // Keep opening + closing pairs at natural spacing. Their ink already faces the gap.
    // Only consider curly quotes next to an unambiguously CJK mark, preserving Latin prose.
    return when {
        left in CLOSING_CJK -> right in CLOSING_CJK || right in OPENING_CJK || right in "“‘”’"
        left in OPENING_CJK || left in "“‘" -> right in OPENING_CJK || left in OPENING_CJK && right in "“‘"
        left in "”’" -> right in CLOSING_CJK || right in OPENING_CJK
        else -> false
    }
}
