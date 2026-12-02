package seeyuer.sayin.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.style.TextGeometricTransform

// Android's inter-word justification stretches ASCII spaces. This space still allows wrapping.
internal const val FIXED_SCRIPT_SPACE = '\u2005'
private val webLink = Regex(
    """(?<![a-z0-9+.-])(?:[a-z][a-z0-9+.-]*://|www\.)[^\s，。！？；：、）》】」』<>]+""",
    RegexOption.IGNORE_CASE,
)

/** Adds display spaces and maps both sides of an inserted space to one draft offset. */
internal fun AnnotatedString.withMixedScriptSpacing(
    protectExistingSpaces: Boolean = false,
    fixedSpaceStyle: SpanStyle? = null,
): TransformedText {
    val boundaries = text.mixedScriptBoundaries(protectExistingSpaces)
    if (boundaries.isEmpty()) return TransformedText(this, OffsetMapping.Identity)
    val insertions = boundaries.filter { it.isEmpty() }.map { it.first }.toIntArray()

    val mapping = if (insertions.isEmpty()) OffsetMapping.Identity else DraftInsertionOffsets(insertions)
    val annotations = mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>()
    val spaced = buildString(length + insertions.size) {
        var copied = 0
        for (boundary in boundaries) {
            append(text, copied, boundary.first)
            val start = length
            val count = (boundary.last - boundary.first + 1).coerceAtLeast(1)
            repeat(count) { append(if (protectExistingSpaces) FIXED_SCRIPT_SPACE else ' ') }
            if (protectExistingSpaces && fixedSpaceStyle != null) {
                annotations.add(AnnotatedString.Range(fixedSpaceStyle, start, length))
            }
            copied = boundary.last + 1
        }
        append(text, copied, text.length)
    }
    // Visit each source annotation once, so an inserted space cannot split a styled paragraph.
    mapAnnotations { range ->
        annotations.add(range.copy(
            start = mapping.originalToTransformed(range.start),
            end = mapping.originalToTransformed(range.end),
        ))
        range
    }
    return TransformedText(AnnotatedString(spaced, annotations), mapping)
}

internal fun TextMeasurer.measureFixedScriptSpaceStyle(style: TextStyle): SpanStyle? {
    // Measure the space within a word pair so it is neither trimmed nor justified.
    val ordinary = measure("A A", style, softWrap = false).getBoundingBox(1).width
    val fixed = measure("A${FIXED_SCRIPT_SPACE}A", style, softWrap = false).getBoundingBox(1).width
    return if (ordinary > 0f && fixed > 0f && ordinary != fixed) {
        SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = ordinary / fixed))
    } else {
        null
    }
}

private fun String.mixedScriptBoundaries(protectExistingSpaces: Boolean): List<IntRange> {
    if (length < 2) return emptyList()
    val links = webLink.findAll(this).iterator()
    var link = if (links.hasNext()) links.next().range else null
    val boundaries = mutableListOf<IntRange>()
    var previous = -1
    var start = 0
    var spaceStart = 0
    while (start < length) {
        if (this[start] == ' ') {
            start++
            continue
        }
        val current = codePointAt(start)
        val boundary = isHan(previous) && isLatinOrDigit(current) || isLatinOrDigit(previous) && isHan(current)
        if (boundary && (spaceStart == start || protectExistingSpaces)) {
            while (link != null && link.last < start) {
                link = if (links.hasNext()) links.next().range else null
            }
            if (link == null || start < link.first) boundaries.add(spaceStart until start)
        }
        previous = current
        start = afterDraftCharacter(start, length)
        spaceStart = start
    }
    return boundaries
}

internal class DraftInsertionOffsets(private val original: IntArray) : OffsetMapping {
    private val inserted = IntArray(original.size) { original[it] + it }

    override fun originalToTransformed(offset: Int): Int {
        val index = original.binarySearch(offset)
        return offset + if (index >= 0) index + 1 else -index - 1
    }

    override fun transformedToOriginal(offset: Int): Int {
        val index = inserted.binarySearch(offset)
        return offset - if (index >= 0) index else -index - 1
    }
}

private fun isLatinOrDigit(codePoint: Int): Boolean =
    codePoint in '0'.code..'9'.code ||
        Character.isLetter(codePoint) && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN

internal fun isHan(codePoint: Int): Boolean =
    codePoint >= 0 && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN

internal fun String.afterDraftCharacter(start: Int, end: Int): Int {
    var offset = start + Character.charCount(codePointAt(start))
    while (offset < end && isCombiningMark(codePointAt(offset))) {
        offset += Character.charCount(codePointAt(offset))
    }
    return offset
}

private fun isCombiningMark(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
    Character.NON_SPACING_MARK.toInt(),
    Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt() -> true
    else -> false
}
