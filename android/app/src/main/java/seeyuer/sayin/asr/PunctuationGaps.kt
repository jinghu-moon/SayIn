package seeyuer.sayin.asr

/**
 * Gap rules of the punctuation model, ported from Model-Training/punc_v2 (alignment.py, decoder.py, l1.py).
 * Texts are code-point arrays; gap g is the insertion point right after text[g]. Labels: KEEP, ，, 。, ？.
 */
internal object PunctuationGaps {
    const val CLASSES = 4
    private val marks = intArrayOf(0, '，'.code, '。'.code, '？'.code)
    private val existing = codePoints("，。？！；：、,.?!;:…—·～~")
    private val opening = codePoints("（(【[「『“‘《<{")
    private val closing = codePoints("）)】]」』”’》>}")
    private const val URL_TRIM = ".,?!;:)】]」』”’"
    private const val NOT_WORD_BEFORE = "(?<![A-Za-z0-9_])"
    private const val NOT_WORD_AFTER = "(?![A-Za-z0-9_])"
    private const val TOOLS = "git|python|python3|pip|pip3|pytest|adb|npm|npx|pnpm|yarn|cargo|rustc|" +
        "docker|kubectl|gradle|gradlew|cmake|curl|wget|ssh|scp|powershell|pwsh"
    private const val FLAG = "--?[A-Za-z][A-Za-z0-9_-]*(?:=[A-Za-z0-9._~:/\\\\@%+-]+)?"

    /** alignment._PROTECTED_PATTERNS, in order; Python's Unicode `\d` is spelled `\p{Nd}`, as JVM `\d` is ASCII-only. */
    private val protectedPatterns = listOf(
        "`[^`\\n]+`",
        "(?:https?://|www\\.)[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+",
        "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE[A-Za-z]:[\\\\/][A-Za-z0-9._~:/\\\\@%+=$-]+",
        "$NOT_WORD_BEFORE(?:\\.{1,2}/|/)[A-Za-z0-9._~/@%+=:-]+",
        "$NOT_WORD_BEFORE(?:$TOOLS)(?:[ \\t]+[a-z][a-z0-9_.:/-]*){0,2}(?:[ \\t]+$FLAG)+(?![A-Za-z0-9_-])",
        "$NOT_WORD_BEFORE(?:git|pip|pip3|adb|npm|npx|pnpm|yarn|cargo|kubectl|gradlew)[ \\t]+[a-z][a-z0-9_-]*(?![A-Za-z0-9_-])",
        "(?<![A-Za-z0-9_-])$FLAG(?![A-Za-z0-9_-])",
        "${NOT_WORD_BEFORE}v?\\p{Nd}+(?:\\.\\p{Nd}+)+(?:[+-][A-Za-z0-9._-]+)*$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE\\p{Nd}{4}[-/.]\\p{Nd}{1,2}[-/.]\\p{Nd}{1,2}$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE\\p{Nd}{1,2}:\\p{Nd}{2}(?::\\p{Nd}{2})?$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE\\p{Nd}{1,3}(?:,\\p{Nd}{3})+(?:\\.\\p{Nd}+)?%?$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE\\p{Nd}+(?:\\.\\p{Nd}+)?%$NOT_WORD_AFTER",
        "$NOT_WORD_BEFORE[A-Za-z_][A-Za-z0-9_-]*(?:(?:\\.|::|->|_)[A-Za-z0-9_-]+)+$NOT_WORD_AFTER",
        "[A-Za-z0-9]+(?:['’-][A-Za-z0-9]+)*",
    ).map(::Regex)
    private const val URL_PATTERN = 1

    /** Python `str.isspace`. */
    fun isSpace(c: Int) = c in 0x09..0x0D || c in 0x1C..0x20 || c == 0x85 || c == 0xA0 || c == 0x1680 ||
        c in 0x2000..0x200A || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000

    /** Index of the last non-whitespace code point, or -1. */
    fun terminalGap(text: IntArray): Int = text.indexOfLast { !isSpace(it) }

    /**
     * A gap is illegal after whitespace, existing punctuation or an opening bracket; before (ignoring whitespace)
     * existing punctuation or a closing bracket; and strictly inside a protected span (URL, path, number, …).
     */
    fun legalMask(text: String, cps: IntArray): BooleanArray {
        val legal = BooleanArray(cps.size) { true }
        var next = -1
        for (i in cps.indices.reversed()) {
            val c = cps[i]
            if (isSpace(c) || c in existing || c in opening || (next >= 0 && (next in existing || next in closing))) {
                legal[i] = false
            }
            if (!isSpace(c)) next = c
        }
        for (span in protectedSpans(text)) for (g in span.first until span.last) legal[g] = false
        return legal
    }

    /** Merged half-open code-point spans `[first, last + 1)` as [IntRange]s of their code points. */
    private fun protectedSpans(text: String): List<IntRange> {
        val raw = ArrayList<IntRange>()
        for ((kind, pattern) in protectedPatterns.withIndex()) {
            for (match in pattern.findAll(text)) {
                var end = match.range.last + 1
                if (kind == URL_PATTERN) while (end > match.range.first && text[end - 1] in URL_TRIM) end--
                val start = text.codePointCount(0, match.range.first)
                val endCp = start + text.codePointCount(match.range.first, end)
                if (endCp - start >= 2) raw += start until endCp
            }
        }
        raw.sortWith(compareBy<IntRange> { it.first }.thenByDescending { it.last })
        val merged = ArrayList<IntRange>()
        for (span in raw) {
            val previous = merged.lastOrNull()
            if (previous != null && span.first <= previous.last) {
                if (span.last > previous.last) merged[merged.lastIndex] = previous.first..span.last
            } else {
                merged += span
            }
        }
        return merged
    }

    /** Argmax of logits minus the internal bias (terminal bias at the terminal gap); illegal gaps stay KEEP. */
    fun decode(logits: FloatArray, legal: BooleanArray, terminal: Int, bias: PunctuationBias): IntArray =
        IntArray(legal.size) { g ->
            if (!legal[g]) return@IntArray 0
            val offsets = if (g == terminal) bias.terminal else bias.internal
            var best = 0
            for (k in 1 until CLASSES) {
                if (logits[g * CLASSES + k] - offsets[k] > logits[g * CLASSES + best] - offsets[best]) best = k
            }
            best
        }

    fun apply(text: IntArray, labels: IntArray): String = buildString(text.size + 16) {
        for (g in text.indices) {
            appendCodePoint(text[g])
            if (labels[g] != 0) appendCodePoint(marks[labels[g]])
        }
    }

    /**
     * Overlapping windows of [width] content tokens over [n] tokens, evenly spaced with stride at most width / 2.
     * Each token is read from the window where it sits most central (ties to the later window), so the last token
     * is only read from the last window. Returns `(start, owned token indices)` per window.
     */
    fun windows(n: Int, width: Int): List<Pair<Int, IntArray>> {
        if (n <= width) return listOf(0 to IntArray(n) { it })
        val count = (n - width + width / 2 - 1) / (width / 2) + 1
        val starts = IntArray(count) { (it.toLong() * (n - width) / (count - 1)).toInt() }
        val owned = List(count) { ArrayList<Int>() }
        for (j in 0 until n) {
            var best = -1
            for (k in starts.indices) {
                if (j < starts[k] || j >= starts[k] + width) continue
                if (best < 0 || centrality(j, starts[k], width) <= centrality(j, starts[best], width)) best = k
            }
            owned[best] += j
        }
        return starts.indices.map { starts[it] to owned[it].toIntArray() }
    }

    private fun centrality(j: Int, start: Int, width: Int) = kotlin.math.abs(2 * (j - start) - (width - 1))

    private fun codePoints(text: String) = text.codePoints().toArray().toSet()
}

/** Decode offsets for KEEP, COMMA, PERIOD, QUESTION; KEEP is always 0. */
internal class PunctuationBias(val internal: FloatArray, val terminal: FloatArray) {
    companion object {
        /** `[in_comma, in_period, in_question, end_comma, end_period, end_question]` (DualBiasConfig.from_six). */
        fun fromSix(six: List<Float>): PunctuationBias {
            require(six.size == 6) { "Punctuation bias needs six values" }
            return PunctuationBias(floatArrayOf(0f, six[0], six[1], six[2]), floatArrayOf(0f, six[3], six[4], six[5]))
        }
    }
}
