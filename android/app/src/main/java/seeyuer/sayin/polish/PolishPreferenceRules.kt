package seeyuer.sayin.polish

internal object PolishPreferenceRules {
    fun validTerms(value: String): Boolean = parseTerms(value) != null

    fun parseTerms(value: String): List<Pair<String, String>>? {
        val lines = termsLines(value).take(21).toList()
        if (lines.size > 20) return null
        return lines.map { parseTerm(it) ?: return null }
    }

    private fun termsLines(value: String) = value.lineSequence().map(String::trim).filter(String::isNotEmpty)

    private fun parseTerm(line: String): Pair<String, String>? {
        val separator = line.indexOf('=')
        if (line.codePointCount(0, line.length) > 60 || separator !in 1 until line.lastIndex ||
            line.any { it == '<' || it == '>' || it.isISOControl() } ||
            !Charsets.UTF_8.newEncoder().canEncode(line)) return null
        val source = line.substring(0, separator).trim()
        val target = line.substring(separator + 1).trim()
        return if (source.isEmpty() || target.isEmpty()) null else source to target
    }

    fun validPrompt(value: String): Boolean {
        if (value.any { it == '\n' || it == '\r' || it.isISOControl() }) return false
        return value.codePointCount(0, value.length) <= 200 && Charsets.UTF_8.newEncoder().canEncode(value)
    }
}
