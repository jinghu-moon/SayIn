package seeyuer.sayin.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp

/** Formats paragraph breaks in the displayed text without changing draft offsets. */
internal class DraftParagraphSpacing(private val spacing: Int) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (spacing == 0 || '\n' !in text.text) return TransformedText(text, OffsetMapping.Identity)

        val paragraphBreaks = mutableListOf<Int>()
        var start = 0
        var hasPreviousParagraph = false
        for (line in text.text.splitToSequence('\n')) {
            if (line.isNotBlank()) {
                if (hasPreviousParagraph) paragraphBreaks.add(start - 1)
                hasPreviousParagraph = true
            }
            start += line.length + 1
        }
        if (paragraphBreaks.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val spacerStyle = ParagraphStyle(
            lineHeight = spacing.sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )
        // Keep the editor's outer trimming at the two ends of the draft only. Each styled spacer
        // creates a new layout paragraph, which would otherwise trim the surrounding lines again.
        val firstParagraph = paragraphStyle(LineHeightStyle.Trim.FirstLineTop)
        val middleParagraph = paragraphStyle(LineHeightStyle.Trim.None)
        val lastParagraph = paragraphStyle(LineHeightStyle.Trim.LastLineBottom)
        val spacedText = buildAnnotatedString {
            var copied = 0
            for (offset in paragraphBreaks) {
                val separatorStart = if (text.text.getOrNull(offset - 1) == '\r') offset - 1 else offset
                withStyle(if (copied == 0) firstParagraph else middleParagraph) {
                    append(text, copied, separatorStart)
                }
                withStyle(spacerStyle) {
                    // The style creates a line at this range. Replace LF or CRLF with the same
                    // number of zero-width characters so it takes one line and retains offsets.
                    withStyle(SpanStyle(fontSize = 1.sp)) {
                        repeat(offset - separatorStart + 1) { append('\u200B') }
                    }
                }
                copied = offset + 1
            }
            withStyle(lastParagraph) { append(text, copied, text.length) }
        }
        return TransformedText(spacedText, OffsetMapping.Identity)
    }

    private fun paragraphStyle(trim: LineHeightStyle.Trim) =
        ParagraphStyle(lineHeightStyle = LineHeightStyle.Default.copy(trim = trim))
}
