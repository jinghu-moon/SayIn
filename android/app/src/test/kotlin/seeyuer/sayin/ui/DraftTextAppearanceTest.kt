package seeyuer.sayin.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.OffsetMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DraftTextAppearanceTest {
    @Test fun knuthPlassChoosesBreaksAcrossTheWholeParagraph() {
        val widths = listOf(0f, 30f, 60f, 90f, 135f, 200f, 230f)
        val points = widths.mapIndexed { index, width ->
            DraftBreakPoint(index, index, width, width, index * 10f, index * 10f)
        }
        // Greedy ends at 90 and 135. Breaking at 60 lets the next line take 75
        // instead of 45, so the first two lines need less total adjustment.
        val justified = checkNotNull(knuthPlassDraftLines(points, 100f, 20f, justify = true))
        assertEquals(listOf(2, 4, 6), justified.map { it.end.offset })
        val impossible = knuthPlassDraftLines(points, 60f, 20f, justify = true)
        assertEquals(null, impossible)
    }

    @Test fun paragraphSpacingSnapsToEvenSpAndDefaultsToZero() {
        with(DraftTextAppearance) {
            assertEquals(0, normalizeParagraphSpacing(null))
            assertEquals(0, normalizeParagraphSpacing(Float.POSITIVE_INFINITY))
            assertEquals(0, normalizeParagraphSpacing(-1f))
            assertEquals(12, normalizeParagraphSpacing(11.4f))
            assertEquals(PARAGRAPH_SPACING_MAX, normalizeParagraphSpacing(25f))
        }
    }

    @Test fun paragraphSpacingMapsOnlyInternalBreaksAndPreservesDraftOffsets() {
        val source = AnnotatedString("\n甲\n\n乙😀\r\n丙\n")
        val transformed = DraftParagraphSpacing(12).filter(source)
        assertEquals("\n甲\n\u200B乙😀\u200B\u200B丙\n", transformed.text.text)
        val offsets = transformed.offsetMapping
        for (offset in 0..source.length) {
            assertEquals(offset, offsets.transformedToOriginal(offsets.originalToTransformed(offset)))
        }
        assertEquals(source.length, transformed.text.length)
        assertSame(source, DraftParagraphSpacing(0).filter(source).text)
        val singleParagraph = AnnotatedString("\n甲\n\n")
        assertSame(singleParagraph, DraftParagraphSpacing(12).filter(singleParagraph).text)
    }

    @Test fun justificationTightensOnlyAdjacentCjkMarksWithWhiteSpaceBetweenThem() {
        val sample = AnnotatedString("甲：「乙」）。「『丙』」\nSayIn 24.5 ms（）。")
        val formatted = DraftTextFormatting(DraftTextSettings(alignment = DraftTextAlignment.Justify)).filter(sample)
        assertEquals(sample.text, formatted.text.text)
        assertSame(OffsetMapping.Identity, formatted.offsetMapping)
        assertEquals(listOf("：「", "」）。「『", "』」", "）。"), formatted.text.spanStyles.map {
            sample.text.substring(it.start, it.end)
        })

        val ordinary = AnnotatedString("甲，「乙」中（测试）。“SayIn’s draft” 24.5 ms example.com 😀")
        val natural = AnnotatedString("甲，乙（测试） “SayIn’s draft” 24.5 ms example.com 😀")
        for (alignment in DraftTextAlignment.entries - DraftTextAlignment.Justify) {
            assertSame(ordinary, DraftTextFormatting(DraftTextSettings(alignment = alignment)).filter(ordinary).text)
        }
        assertSame(natural, DraftTextFormatting(DraftTextSettings(alignment = DraftTextAlignment.Justify)).filter(natural).text)
    }

    @Test fun mixedScriptSpacingUsesOnlyHanBoundariesInEveryAlignment() {
        val sample = AnnotatedString("用SayIn测试，延迟24.5毫秒，A版B、Cafe\u0301好、𠮷\uFE00A")
        val natural = "用 SayIn 测试，延迟 24.5 毫秒，A 版 B、Cafe\u0301 好、𠮷\uFE00 A"
        for (alignment in DraftTextAlignment.entries) {
            val settings = DraftTextSettings(alignment = alignment)
            val expected = if (alignment == DraftTextAlignment.Justify) natural.replace(' ', FIXED_SCRIPT_SPACE) else natural
            val formatted = DraftTextFormatting(settings).filter(sample)
            assertEquals(expected, formatted.text.text)
            val mapping = formatted.offsetMapping
            for (offset in 0..sample.length) {
                val transformed = mapping.originalToTransformed(offset)
                assertEquals(offset, mapping.transformedToOriginal(transformed))
                if (offset < sample.length) assertEquals(sample[offset], expected[transformed])
            }
            for (offset in expected.indices.filter { natural[it] == ' ' }) {
                val sourceOffset = mapping.transformedToOriginal(offset)
                assertEquals(sourceOffset, mapping.transformedToOriginal(offset + 1))
                assertEquals(offset + 1, mapping.originalToTransformed(sourceOffset))
            }
            assertSame(sample, DraftTextFormatting(settings.copy(mixedScriptSpacing = false)).filter(sample).text)
        }
        val ordinary = AnnotatedString("用 SayIn 测试，延迟（24.5 ms），看https://example.com/Android版。")
        assertSame(ordinary, DraftTextFormatting(DraftTextSettings()).filter(ordinary).text)
    }

    @Test fun justificationProtectsOnlyExistingSpacesAtMixedScriptBoundaries() {
        val source = AnnotatedString("在  B 区开会 SayIn Beta 24.5 毫秒\n看 https://example.com/Android版")
        val justified = DraftTextSettings(alignment = DraftTextAlignment.Justify)
        val result = DraftTextFormatting(justified).filter(source)
        assertEquals("在\u2005\u2005B\u2005区开会\u2005SayIn Beta 24.5\u2005毫秒\n看 https://example.com/Android版",
            result.text.text)
        assertSame(OffsetMapping.Identity, result.offsetMapping)
        assertSame(source, DraftTextFormatting(justified.copy(mixedScriptSpacing = false)).filter(source).text)
    }

    @Test fun boundarySpacingPreservesAnnotationsAndParagraphBreaks() {
        val paragraph = ParagraphStyle(textAlign = TextAlign.Right)
        val span = SpanStyle()
        val sample = buildAnnotatedString {
            append("甲A乙\r\n丙9丁")
            addStyle(paragraph, 0, length)
            addStyle(span, 2, 3)
            addStringAnnotation("draft", "number", 6, 7)
        }
        val spaced = sample.withMixedScriptSpacing().text
        assertEquals(AnnotatedString.Range(paragraph, 0, spaced.length), spaced.paragraphStyles.single())
        assertEquals(AnnotatedString.Range(span, 4, 5), spaced.spanStyles.single())
        assertEquals("number", spaced.getStringAnnotations("draft", 8, 10).single().item)
        val result = DraftTextFormatting(DraftTextSettings(paragraphSpacing = 12)).filter(sample)
        assertEquals("甲 A 乙\u200B\u200B丙 9 丁", result.text.text)
        val offset = sample.text.indexOf('9')
        assertEquals('9', result.text[result.offsetMapping.originalToTransformed(offset)])
    }

    @Test fun normalizeClampsSnapsAndRejectsUnusableValues() {
        assertEquals(1.0f, DraftTextAppearance.normalize(null))
        assertEquals(1.0f, DraftTextAppearance.normalize(Float.NaN))
        assertEquals(1.0f, DraftTextAppearance.normalize(Float.POSITIVE_INFINITY))
        assertEquals(DraftTextAppearance.MIN, DraftTextAppearance.normalize(-1f))
        assertEquals(DraftTextAppearance.MAX, DraftTextAppearance.normalize(2f))
        assertEquals(0.8f, DraftTextAppearance.normalize(0.84f))
        assertEquals(1.5f, DraftTextAppearance.normalize(1.46f))
        assertEquals(1.0f, DraftTextAppearance.normalize(1.0f))
    }

    @Test fun everySliderStopIsAlreadyNormalized() {
        for (index in 0..(DraftTextAppearance.STEPS + 1)) {
            val value = DraftTextAppearance.MIN + index * (DraftTextAppearance.MAX - DraftTextAppearance.MIN) /
                (DraftTextAppearance.STEPS + 1)
            assertEquals(value, DraftTextAppearance.normalize(value), 0.0001f)
        }
    }

    @Test fun fontSizeAndLineHeightUseTheSurfaceBase() {
        assertEquals(22f, DraftTextAppearance.fontSizeSp(1f, quick = false), 0.0001f)
        assertEquals(18f, DraftTextAppearance.fontSizeSp(1f, quick = true), 0.0001f)
        assertEquals(33f, DraftTextAppearance.fontSizeSp(1.5f, quick = false), 0.0001f)
        assertEquals(9f, DraftTextAppearance.fontSizeSp(0.5f, quick = true), 0.0001f)
        assertEquals(35.2f, DraftTextAppearance.lineHeightSp(DraftTextSettings(), quick = false), 0.0001f)
        assertEquals(28.8f, DraftTextAppearance.lineHeightSp(DraftTextSettings(), quick = true), 0.0001f)
    }

    @Test fun labelShowsOneDecimal() {
        assertEquals("1.0", DraftTextAppearance.label(1f))
        assertEquals("0.5", DraftTextAppearance.label(0.5f))
        assertEquals("2.0", DraftTextAppearance.label(2f))
    }

    @Test fun lineSpacingTracksTheResolvedFontSize() {
        val settings = DraftTextSettings(scale = 1.5f, lineSpacing = 2f)
        assertEquals(66f, DraftTextAppearance.lineHeightSp(settings, quick = false), 0.0001f)
        assertEquals(54f, DraftTextAppearance.lineHeightSp(settings, quick = true), 0.0001f)
    }

    @Test fun lineSpacingClampsSnapsAndDefaults() {
        with(DraftTextAppearance) {
            assertEquals(LINE_SPACING_DEFAULT, normalizeLineSpacing(null))
            assertEquals(LINE_SPACING_DEFAULT, normalizeLineSpacing(Float.NaN))
            assertEquals(LINE_SPACING_DEFAULT, normalizeLineSpacing(Float.NEGATIVE_INFINITY))
            assertEquals(LINE_SPACING_MIN, normalizeLineSpacing(1f))
            assertEquals(LINE_SPACING_MAX, normalizeLineSpacing(3f))
            assertEquals(1.7f, normalizeLineSpacing(1.72f))
            val intervals = LINE_SPACING_STEPS + 1
            for (index in 0..intervals) {
                val value = LINE_SPACING_MIN + index * (LINE_SPACING_MAX - LINE_SPACING_MIN) / intervals
                assertEquals(value, normalizeLineSpacing(value), 0.0001f)
            }
        }
    }
}
