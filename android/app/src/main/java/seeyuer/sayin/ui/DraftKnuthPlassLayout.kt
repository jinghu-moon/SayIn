package seeyuer.sayin.ui

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.em
import java.text.Bidi

internal class DraftKnuthPlassLayout(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
    private val width: Int,
    private val em: Float,
) {
    private val naturalStyle = style.copy(textAlign = TextAlign.Left)
    private val justify = style.textAlign == TextAlign.Justify
    private val constraints = Constraints.fixedWidth(width)
    private val fallback = DraftLineJustification(measurer, style, width, em)

    fun format(text: AnnotatedString, beforeParagraphSpacing: String): TransformedText {
        if (text.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val breaks = mutableListOf<Int>()
        val out = AnnotatedString.Builder()
        var start = 0
        for (line in beforeParagraphSpacing.splitToSequence('\n')) {
            val end = start + line.length
            val contentEnd = if (line.endsWith('\r') && end < text.length) end - 1 else end
            val paragraph = text.subSequence(start, contentEnd)
            val formatted = formatParagraph(paragraph, start, breaks)
            out.append(formatted)
            if (contentEnd < text.length) out.append(text, contentEnd, minOf(end + 1, text.length))
            start = end + 1
        }
        val mapping = if (breaks.isEmpty()) OffsetMapping.Identity else DraftInsertionOffsets(breaks.toIntArray())
        return TransformedText(out.toAnnotatedString(), mapping)
    }

    private fun formatParagraph(
        paragraph: AnnotatedString,
        start: Int,
        breaks: MutableList<Int>,
    ): AnnotatedString {
        if (paragraph.text.isBlank()) return paragraph
        // Avoid measuring a second layout for paragraphs that already fit on one line.
        val planned = plan(paragraph) ?: run {
            return if (justify) fallback.apply(paragraph, paragraph.text) else paragraph
        }
        if (planned.size <= 1) return paragraph

        val styled = AnnotatedString.Builder(paragraph)
        val offsets = IntArray(planned.lastIndex) { planned[it].end.offset }
        for (line in planned.dropLast(1)) {
            if (justify) {
                val text = paragraph.subSequence(line.start, line.end.visibleEnd)
                for (span in fitLine(text)) styled.addStyle(span.item, line.start + span.start, line.start + span.end)
            }
        }
        val mapped = styled.toAnnotatedString().withDraftSoftBreaks(offsets)
        // Font shaping can change when a candidate becomes an actual line.
        val layout = measurer.measure(mapped, style, constraints = constraints)
        if (layout.lineCount != planned.size || offsets.indices.any {
            layout.getLineStart(it + 1) != offsets[it] + it + 1
        }) {
            return if (justify) fallback.apply(paragraph, paragraph.text) else paragraph
        }
        offsets.forEach { breaks.add(start + it) }
        return mapped
    }

    private fun plan(paragraph: AnnotatedString): List<DraftBrokenLine>? {
        // Leave long paragraphs and bidi shaping to Android's editor layout.
        if (paragraph.length > MAX_OPTIMIZED_PARAGRAPH ||
            Bidi.requiresBidi(paragraph.text.toCharArray(), 0, paragraph.length)
        ) return null
        val natural = measurer.measure(paragraph, naturalStyle, softWrap = false)
        if (natural.lineCount != 1) return null
        if (natural.getLineRight(0) <= width) return emptyList()
        val bounds = natural.multiParagraph.fillBoundingBoxes(
            TextRange(0, paragraph.length), FloatArray(paragraph.length * 4), 0,
        )
        val widths = FloatArray(paragraph.length + 1)
        val stretch = FloatArray(widths.size)
        // Both prefix tables use the shaped paragraph, including the actual fixed space advances.
        val eligibleHan = BooleanArray(paragraph.length)
        if (justify) {
            for (run in paragraph.text.hanRuns(0, paragraph.length)) {
                var offset = run.start
                while (offset < run.end) {
                    eligibleHan[offset] = true
                    offset = paragraph.text.afterDraftCharacter(offset, run.end)
                }
            }
        }
        for (offset in paragraph.indices) {
            val advance = (bounds[offset * 4 + 2] - bounds[offset * 4]).coerceAtLeast(0f)
            widths[offset + 1] = widths[offset] + advance
            stretch[offset + 1] = stretch[offset] + when {
                !justify -> 0f
                paragraph[offset] == ' ' -> advance / 2f
                eligibleHan[offset] -> em * MAX_DRAFT_HAN_SPACING_EM
                else -> 0f
            }
        }

        val points = mutableListOf(DraftBreakPoint(0, 0, 0f, 0f, 0f, 0f))
        val iterator = BreakIterator.getLineInstance(ULocale("zh@lb=strict"))
        iterator.setText(paragraph.text)
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            var visibleEnd = end
            while (visibleEnd > 0 && paragraph[visibleEnd - 1].isDraftLineEndSpace()) visibleEnd--
            if (end == paragraph.length ||
                visibleEnd > 0 && paragraph[visibleEnd - 1] !in OPENING_CJK && paragraph[end] !in CLOSING_CJK
            ) {
                points.add(DraftBreakPoint(end, visibleEnd, widths[visibleEnd], widths[end], stretch[visibleEnd], stretch[end]))
            }
            end = iterator.next()
        }
        return knuthPlassDraftLines(points, width.toFloat(), em, justify)
    }

    private fun fitLine(text: AnnotatedString): List<AnnotatedString.Range<SpanStyle>> {
        val natural = measurer.measure(text, naturalStyle, softWrap = false)
        val slack = width - natural.getLineRight(0)
        if (slack <= 1f) return emptyList()
        val han = text.text.hanRuns(0, text.length)
        val spaces = text.indices.filter { text[it] == ' ' }
        val hanStretch = han.sumOf { it.characters } * em * MAX_DRAFT_HAN_SPACING_EM
        val spaceStretch = spaces.sumOf { natural.getBoundingBox(it).width.toDouble() }.toFloat() / 2f
        val total = hanStretch + spaceStretch
        if (total <= 0f) return emptyList()
        for (reserve in floatArrayOf(0.5f, 1.5f, 3f)) {
            val ratio = ((slack - reserve) / total).coerceIn(0f, 1f)
            val spans = buildList {
                val hanStyle = SpanStyle(letterSpacing = (MAX_DRAFT_HAN_SPACING_EM * ratio).em)
                for (run in han) add(AnnotatedString.Range(hanStyle, run.start, run.end))
                val spaceStyle = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 1f + ratio / 2f))
                for (space in spaces) add(AnnotatedString.Range(spaceStyle, space, space + 1))
            }
            val adjusted = AnnotatedString.Builder(text).apply {
                spans.forEach { addStyle(it.item, it.start, it.end) }
            }.toAnnotatedString()
            if (measurer.measure(adjusted, naturalStyle, softWrap = false).getLineRight(0) <= width) return spans
        }
        return emptyList()
    }
}

private fun Char.isDraftLineEndSpace(): Boolean =
    this == ' ' || this == FIXED_SCRIPT_SPACE || this == '\t' || this == '\u200B'

private const val MAX_OPTIMIZED_PARAGRAPH = 2048

private fun AnnotatedString.withDraftSoftBreaks(offsets: IntArray): AnnotatedString {
    val mapping = DraftInsertionOffsets(offsets)
    val display = buildString(length + offsets.size) {
        var start = 0
        for (offset in offsets) {
            append(text, start, offset)
            append('\n')
            start = offset
        }
        append(text, start, text.length)
    }
    val annotations = mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>()
    mapAnnotations {
        annotations.add(it.copy(start = mapping.originalToTransformed(it.start), end = mapping.originalToTransformed(it.end)))
        it
    }
    return AnnotatedString(display, annotations)
}
