package seeyuer.sayin.asr

import java.io.File
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in bridge for Model-Training/punc_v2: runs the production final-text polish on a JSONL file so
 * offline evaluation uses the exact Kotlin stage instead of a Python port.
 *
 * Rows with `raw` get `polished` = FinalTextPolish(raw). Skipped unless SAYIN_PUNC_EXPORT_IN is set.
 */
class PunctuationPipelineExport {
    @Test fun export() {
        val input = System.getenv("SAYIN_PUNC_EXPORT_IN")
        assumeTrue("set SAYIN_PUNC_EXPORT_IN and SAYIN_PUNC_EXPORT_OUT", !input.isNullOrEmpty())
        val output = File(checkNotNull(System.getenv("SAYIN_PUNC_EXPORT_OUT")) { "SAYIN_PUNC_EXPORT_OUT missing" })
        val polish = FinalTextPolish.of(
            FinalTextPolish.parseDictionary(File("src/main/assets/hotwords.tsv").readText(Charsets.UTF_8)),
        )
        val rows = File(input).readLines(Charsets.UTF_8).filter { it.isNotBlank() }.map { line ->
            val row = JSONObject(line)
            if (row.has("raw")) row.put("polished", polish.apply(row.getString("raw")))
            row.toString()
        }
        output.writeText(rows.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }
}
