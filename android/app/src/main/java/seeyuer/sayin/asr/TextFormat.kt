package seeyuer.sayin.asr

/**
 * Formatting policy for final text (refer/voice/format.tsv):
 *
 * - collapse duplicated Chinese punctuation, keeping 3+ full stops as an ellipsis;
 * - remove spaces that sit next to Chinese text or Chinese punctuation (P7), while keeping
 *   spaces inside English phrases and keeping line breaks;
 * - trim surrounding whitespace.
 *
 * Text that is already clean must stay byte-identical (idempotent).
 */
internal object TextFormat {
    private const val SPACE = "[ \\t\\u3000]+"
    private const val HAN = "\\p{IsHan}"
    private const val PUNCT = "，。！？；：、…—（）《》【】“”’"
    private val repeatStop = Regex("。{3,}")
    private val doubleStop = Regex("。{2}")
    private val repeatOther = Regex("([，？！；：、])\\1+")
    private val protected = Regex(ProtectedText.URL_OR_CODE)
    private val proseSpacing = Regex(
        """${ProtectedText.URL_OR_CODE}|(?<markdown>(?m:^[ \t]*(?:#{1,6}|[-+*>]|\d+[.)])[ \t]+))|(?<=[$HAN$PUNCT])$SPACE|$SPACE(?=[$HAN$PUNCT])""",
    )
    private val invisibleSpacing = Regex("""[\u200B\uFEFF]|[\u00A0\u2009\u202F\u3000]|(?<=\p{L})\u200D(?=\p{L})""")

    fun clean(text: String, normalizeSpacing: Boolean = true): String {
        if (text.isEmpty()) return text
        val punctuation = ProtectedText.mapOutside(text, protected) { prose ->
            val fullStops = doubleStop.replace(repeatStop.replace(prose, "……"), "。")
            repeatOther.replace(fullStops, "$1")
        }
        if (!normalizeSpacing) return punctuation
        val normalized = ProtectedText.mapOutside(punctuation, protected) { prose ->
            invisibleSpacing.replace(prose) { match ->
                when (match.value.single()) {
                    '\u200B', '\uFEFF', '\u200D' -> ""
                    else -> " "
                }
            }
        }
        return proseSpacing.replace(normalized) { match ->
            val value = match.value
            when {
                match.groups["markdown"] != null -> value.trimEnd(' ', '\t') + " "
                value.first().isWhitespace() -> ""
                else -> value
            }
        }.trim(' ', '\t')
    }
}
