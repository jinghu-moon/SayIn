package seeyuer.sayin.asr

import java.text.Normalizer
import java.util.Locale

/**
 * The punctuation model's WordPiece tokenizer: a port of the HuggingFace `tokenizer.json` used in training
 * (BertNormalizer with clean_text, Chinese padding, accent stripping and lowercasing; BertPreTokenizer; WordPiece
 * with `##`, `[UNK]` and 100-character words). Offsets are code-point indices of the input text.
 * Equality with the Python tokenizer is checked against `punctuation-l1-goldens.jsonl`.
 */
internal class PunctuationTokenizer(private val vocab: Map<String, Int>) {
    val cls = id("[CLS]")
    val sep = id("[SEP]")
    private val unk = id("[UNK]")
    private val specials = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]").map { it.codePoints().toArray() to id(it) }

    /** Content token ids, and for each token the gap (code point) it predicts, or -1 when a later token ends there too. */
    class Encoding(val ids: IntArray, val gaps: IntArray)

    fun encode(text: IntArray): Encoding {
        val ids = ArrayList<Int>()
        val ends = ArrayList<Int>()
        var start = 0
        var index = 0
        while (index < text.size) {
            val special = if (text[index] == '['.code) specials.firstOrNull { (token, _) -> text.startsWith(token, index) } else null
            if (special == null) {
                index++
                continue
            }
            for ((word, origins) in words(text, start, index)) wordPiece(word, origins, ids, ends)
            ids += special.second
            ends += index + special.first.size - 1
            index += special.first.size
            start = index
        }
        for ((word, origins) in words(text, start, text.size)) wordPiece(word, origins, ids, ends)
        // A gap is predicted by the last token ending on it (alignment.map_offsets_to_gaps).
        val gaps = IntArray(ends.size) { -1 }
        val seen = HashSet<Int>()
        for (t in ends.indices.reversed()) if (seen.add(ends[t])) gaps[t] = ends[t]
        return Encoding(ids.toIntArray(), gaps)
    }

    /** Normalizes `text[from, to)` into pre-tokens, each with the original index of every code point. */
    private fun words(text: IntArray, from: Int, to: Int): List<Pair<IntArray, IntArray>> {
        val words = ArrayList<Pair<IntArray, IntArray>>()
        val chars = ArrayList<Int>()
        val origins = ArrayList<Int>()
        fun flush() {
            if (chars.isNotEmpty()) words += chars.toIntArray() to origins.toIntArray()
            chars.clear()
            origins.clear()
        }
        for (i in from until to) {
            val c = text[i]
            if (c == 0 || c == 0xFFFD || (c != 0x09 && c != 0x0A && c != 0x0D && isOther(c))) continue
            if (isWhitespace(c)) {
                flush()
                continue
            }
            val chinese = isChinese(c)
            if (chinese) flush()
            // NFD without nonspacing marks, then lowercase; punctuation becomes its own pre-token.
            Normalizer.normalize(String(Character.toChars(c)), Normalizer.Form.NFD).codePoints().forEach { d ->
                if (Character.getType(d) == Character.NON_SPACING_MARK.toInt()) return@forEach
                String(Character.toChars(d)).lowercase(Locale.ROOT).codePoints().forEach { l ->
                    val punctuation = isPunctuation(l)
                    if (punctuation) flush()
                    chars += l
                    origins += i
                    if (punctuation) flush()
                }
            }
            if (chinese) flush()
        }
        flush()
        return words
    }

    private fun wordPiece(word: IntArray, origins: IntArray, ids: MutableList<Int>, ends: MutableList<Int>) {
        val pieces = ArrayList<Int>()
        val pieceEnds = ArrayList<Int>()
        var start = 0
        if (word.size <= MAX_WORD_CHARS) {
            while (start < word.size) {
                var end = word.size
                var found = -1
                while (end > start) {
                    val piece = String(word, start, end - start)
                    found = vocab[if (start > 0) "##$piece" else piece] ?: -1
                    if (found >= 0) break
                    end--
                }
                if (found < 0) break
                pieces += found
                pieceEnds += origins[end - 1]
                start = end
            }
        }
        if (start < word.size) {
            ids += unk
            ends += origins.last()
        } else {
            ids += pieces
            ends += pieceEnds
        }
    }

    private fun id(token: String) = checkNotNull(vocab[token]) { "Punctuation vocabulary lacks $token" }

    companion object {
        private const val MAX_WORD_CHARS = 100

        fun load(lines: Sequence<String>): PunctuationTokenizer {
            val vocab = HashMap<String, Int>()
            lines.forEachIndexed { index, token -> if (token.isNotEmpty()) vocab[token] = index }
            return PunctuationTokenizer(vocab)
        }

        private fun IntArray.startsWith(prefix: IntArray, at: Int) =
            at + prefix.size <= size && prefix.indices.all { this[at + it] == prefix[it] }

        /** Rust `char::is_whitespace` (Unicode White_Space); control characters were already removed. */
        private fun isWhitespace(c: Int) = c == ' '.code || c in 0x09..0x0D || c == 0x85 || c == 0xA0 || c == 0x1680 ||
            c in 0x2000..0x200A || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000

        /** Unicode Cc, Cf, Cn, Co, Cs. */
        private fun isOther(c: Int) = when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE -> true
            else -> false
        }

        private fun isChinese(c: Int) = c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF || c in 0x20000..0x2A6DF ||
            c in 0x2A700..0x2B73F || c in 0x2B740..0x2B81F || c in 0x2B920..0x2CEAF || c in 0xF900..0xFAFF ||
            c in 0x2F800..0x2FA1F

        /** ASCII punctuation or a Unicode P* category (the Rust tables predate a few later recategorized marks). */
        private fun isPunctuation(c: Int) = c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126 ||
            when (Character.getType(c).toByte()) {
                Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                Character.OTHER_PUNCTUATION -> true
                else -> false
            }
    }
}
