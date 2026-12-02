package seeyuer.sayin.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.em

internal class DraftLineJustification(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
    private val width: Int,
    private val fontSize: Float,
) {
    private val constraints = Constraints.fixedWidth(width)

    fun apply(text: AnnotatedString, beforeParagraphSpacing: String): AnnotatedString {
        if (text.text.codePoints().noneMatch(::isHan)) return text
        val natural = measurer.measure(text, style, constraints = constraints)
        val adjustments = buildList {
            for (line in 0 until natural.lineCount - 1) {
                val start = natural.getLineStart(line)
                val end = natural.getLineEnd(line, visibleEnd = true)
                val next = natural.getLineStart(line + 1)
                val slack = width - natural.getLineRight(line)
                if (slack <= 1f || end <= start || beforeParagraphSpacing.isParagraphBoundary(next) ||
                    natural.getParagraphDirection(start) != ResolvedTextDirection.Ltr
                ) continue
                val runs = text.text.hanRuns(start, end)
                if (runs.isNotEmpty()) add(LineSpacing(slack, runs))
            }
        }
        if (adjustments.isEmpty()) return text

        // Leave subpixel room for the line breaker's rounding, and keep the original wrap
        // points if a font measures the added spacing differently from its glyph advances.
        for (safety in floatArrayOf(0.5f, 1.5f, 3f)) {
            val candidate = AnnotatedString.Builder(text).apply {
                for ((slack, runs) in adjustments) {
                    val spacing = ((slack - safety) / (runs.sumOf { it.characters } * fontSize))
                        .coerceIn(0f, MAX_DRAFT_HAN_SPACING_EM)
                    if (spacing == 0f) continue
                    val span = SpanStyle(letterSpacing = spacing.em)
                    for (run in runs) addStyle(span, run.start, run.end)
                }
            }.toAnnotatedString()
            val measured = measurer.measure(candidate, style, constraints = constraints)
            if (measured.lineCount == natural.lineCount &&
                (1 until natural.lineCount).all { natural.getLineStart(it) == measured.getLineStart(it) }
            ) return candidate
        }
        return text
    }
}

private data class LineSpacing(val slack: Float, val runs: List<HanRun>)
internal const val MAX_DRAFT_HAN_SPACING_EM = 0.18f
internal data class HanRun(val start: Int, val end: Int, val characters: Int)

private fun String.isParagraphBoundary(next: Int): Boolean =
    getOrNull(next - 1) == '\n' || getOrNull(next) == '\n' || getOrNull(next) == '\r'

internal fun String.hanRuns(start: Int, end: Int): List<HanRun> = buildList {
    var offset = start
    while (offset < end) {
        val runStart = offset
        var lastCharacter = offset
        var characters = 0
        while (offset < end && isHan(codePointAt(offset))) {
            lastCharacter = offset
            characters++
            offset = afterDraftCharacter(offset, end)
        }
        if (characters >= 2) {
            // Android letter spacing adds space on both sides of a glyph. Keep the
            // Han glyphs next to protected spaces at their natural spacing.
            val followsFixedSpace = runStart > start && this@hanRuns[runStart - 1] == FIXED_SCRIPT_SPACE
            val precedesFixedSpace = offset < end && this@hanRuns[offset] == FIXED_SCRIPT_SPACE
            val spacingStart = if (followsFixedSpace) afterDraftCharacter(runStart, offset) else runStart
            val spacingEnd = if (precedesFixedSpace) lastCharacter else offset
            if (spacingStart < spacingEnd) {
                val spacingCharacters = characters - (if (followsFixedSpace) 1 else 0) - (if (precedesFixedSpace) 1 else 0)
                add(HanRun(spacingStart, spacingEnd, spacingCharacters))
            }
        }
        if (characters == 0) offset = afterDraftCharacter(offset, end)
    }
}
