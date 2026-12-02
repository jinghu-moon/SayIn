package seeyuer.sayin.asr

import android.content.res.AssetManager

/** Apply shared vocabulary and safe formatting to final transcripts. */
internal class FinalTextPolish private constructor(private val dictionary: List<Pair<String, String>>) {
    private val builtIn = HotwordNormalizer(dictionary)

    fun apply(raw: String, hotwords: List<String> = emptyList(), cloud: Boolean = false): String {
        if (raw.isEmpty()) return raw
        val normalized = if (cloud) raw else LocalItn.normalize(builtIn.apply(raw))
        val formatted = TextFormat.clean(normalized, normalizeSpacing = !cloud)
        if (hotwords.isEmpty()) return formatted
        val preferred = hotwords.map { term ->
            val recognized = if (cloud) term else TextFormat.clean(term)
            recognized to term
        }
        val aliases = dictionary.mapNotNull { (alias, canonical) ->
            hotwords.firstOrNull { it.equals(canonical, ignoreCase = true) }?.let { alias to it }
        }
        return HotwordNormalizer(preferred + aliases).apply(formatted)
    }

    companion object {
        fun parseDictionary(text: String): List<Pair<String, String>> =
            text.lineSequence().drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
                val parts = line.split('\t')
                val wrong = parts.getOrNull(0)?.trim().orEmpty()
                val correct = parts.getOrNull(1)?.trim().orEmpty()
                if (wrong.isEmpty() || correct.isEmpty()) null else wrong to correct
            }.toList()

        fun of(dictionary: List<Pair<String, String>>): FinalTextPolish = FinalTextPolish(dictionary)

        fun load(assets: AssetManager): FinalTextPolish = of(
            parseDictionary(assets.open("hotwords.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }),
        )
    }
}
