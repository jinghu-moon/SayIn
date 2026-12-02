package seeyuer.sayin.asr

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance suites for the final-text stages. Fixtures mirror the refer/voice corpora.
 */
internal data class CorpusRow(val id: String, val input: String, val expected: List<String>, val kind: String) {
    fun matches(output: String) = when (kind) {
        "MUST_KEEP" -> output == input
        else -> output in expected
    }
}

private val corpusEscape = Regex("""\\(n|t|u[0-9A-Fa-f]{4}|\\)""")

private fun String.unescapeCorpus(): String {
    if (this == "<EMPTY>") return ""
    return corpusEscape.replace(this) { match ->
        when (val escape = match.groupValues[1]) {
            "n" -> "\n"
            "t" -> "\t"
            "\\" -> "\\"
            else -> escape.drop(1).toInt(16).toChar().toString()
        }
    }
}

private fun parseCorpus(name: String, lines: List<String>): List<CorpusRow> {
    check(lines.first().removePrefix("\uFEFF").startsWith("id\tinput\texpected\tkind")) { "Invalid header in $name" }
    val rows = lines.drop(1).filter { it.isNotBlank() }.map { line ->
        val parts = line.split('\t')
        check(parts.size in 4..5) { "Invalid $name row: $line" }
        val (id, raw, expected, kind) = parts
        check(kind in setOf("MUST_KEEP", "MUST_CHANGE", "EITHER")) { "Invalid $kind in $name/$id" }
        val input = raw.unescapeCorpus()
        val options = (if (kind == "EITHER") expected.split('|') else listOf(expected)).map { it.unescapeCorpus() }
        check(kind != "MUST_KEEP" || options.single() == input) { "Inconsistent MUST_KEEP in $name/$id" }
        CorpusRow(id, input, options, kind)
    }
    check(rows.isNotEmpty() && rows.map { it.id }.distinct().size == rows.size) { "Empty or duplicate rows in $name" }
    return rows
}

internal fun corpus(name: String): List<CorpusRow> {
    val stream = checkNotNull(object {}.javaClass.getResourceAsStream("/voice/$name")) { "missing $name" }
    return parseCorpus(name, stream.bufferedReader(Charsets.UTF_8).use { it.readLines() })
}

internal fun assertCorpus(rows: List<CorpusRow>, transform: (String) -> String) {
    val failures = rows.mapNotNull { row ->
        val out = transform(row.input)
        if (row.matches(out)) null else "${row.id} ${row.kind} '${row.input}' -> '$out' want ${row.expected}"
    }
    assertTrue("${failures.size}/${rows.size} cases failed:\n" + failures.joinToString("\n"), failures.isEmpty())
}
private fun dictionary(): List<Pair<String, String>> {
    val file = File("src/main/assets/hotwords.tsv")
    assertTrue("hotword dictionary missing at ${file.absolutePath}", file.isFile)
    return FinalTextPolish.parseDictionary(file.readText(Charsets.UTF_8))
}

class HotwordCorpusTest {
    @Test fun matchesEveryCorpusCase() {
        val normalizer = HotwordNormalizer(dictionary())
        assertCorpus(corpus("hotword.tsv")) { normalizer.apply(it) }
    }

    @Test fun matchesExtendedCases() {
        val normalizer = HotwordNormalizer(dictionary())
        assertCorpus(corpus("hotword-extended.tsv")) { normalizer.apply(it) }
    }

    @Test fun isIdempotent() {
        val normalizer = HotwordNormalizer(dictionary())
        val failures = corpus("hotword.tsv").mapNotNull { row ->
            val once = normalizer.apply(row.input)
            val twice = normalizer.apply(once)
            if (twice != once) "${row.id} once='$once' twice='$twice'" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}

class FormatCorpusTest {
    @Test fun preservesTextStructure() {
        assertCorpus(corpus("format-invisible.tsv") + corpus("format-markdown.tsv")) { TextFormat.clean(it) }
    }

    @Test fun matchesEveryCorpusCase() {
        assertCorpus(corpus("format.tsv")) { TextFormat.clean(it) }
    }

    @Test fun matchesExtendedCases() {
        assertCorpus(corpus("format-extended.tsv")) { TextFormat.clean(it) }
    }
}

class ItnExtendedCorpusTest {
    @Test fun preservesApproximateQuantities() {
        assertCorpus(corpus("itn-approximate.tsv"), LocalItn::normalize)
    }

    @Test fun matchesExtendedCases() {
        assertCorpus(corpus("itn-extended.tsv")) { LocalItn.normalize(it) }
    }

    @Test fun isIdempotent() {
        val failures = corpus("itn-extended.tsv").mapNotNull { row ->
            val once = LocalItn.normalize(row.input)
            val twice = LocalItn.normalize(once)
            if (twice != once) "${row.id} once='$once' twice='$twice'" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}

class PipelineCorpusTest {
    @Test fun matchesEveryCorpusCase() {
        val polish = FinalTextPolish.of(dictionary())
        assertCorpus(corpus("pipeline.tsv")) { polish.apply(it) }
    }

    @Test fun matchesExtendedCases() {
        val polish = FinalTextPolish.of(dictionary())
        assertCorpus(corpus("pipeline-extended.tsv")) { polish.apply(it) }
    }

    @Test fun isIdempotent() {
        val polish = FinalTextPolish.of(dictionary())
        val failures = corpus("pipeline.tsv").mapNotNull { row ->
            val once = polish.apply(row.input)
            val twice = polish.apply(once)
            if (twice != once) "${row.id} once='$once' twice='$twice'" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun localAndCloudFinalUseTheSamePreferredSpellingsAndPunctuation() {
        val polish = FinalTextPolish.of(dictionary())
        val terms = parseHotwords("WebView2\nGPUI")
        for (cloud in listOf(false, true)) {
            val raw = "webview2和gpui！！"
            assertEquals("WebView2和GPUI！", polish.apply(raw, terms, cloud))
        }
    }

    @Test fun cloudFinalPreservesServiceFormattingAndProtectsTechnicalSpans() {
        val polish = FinalTextPolish.of(dictionary())
        val raw = "三点半 ChatGPT 4 1,000。webview2x webview2.dev `webview2 代码？？` 对吗？？"
        val expected = "三点半 ChatGPT 4 1,000。webview2x webview2.dev `webview2 代码？？` 对吗？"
        assertEquals(expected, polish.apply(raw, listOf("WebView2"), cloud = true))
        assertEquals("执行`webview2 代码？？`即可。", polish.apply("执行 `webview2 代码？？` 即可。。", listOf("WebView2")))
    }

    @Test fun cloudAppliesKnownAliasesOnlyForExplicitlyConfiguredTerms() {
        val polish = FinalTextPolish.of(dictionary())
        assertEquals("科特林", polish.apply("科特林", cloud = true))
        assertEquals("Kotlin", polish.apply("科特林", listOf("Kotlin"), cloud = true))
    }

    @Test fun localFinalRestoresSpacingInsideThePreferredSpelling() {
        val polish = FinalTextPolish.of(dictionary())
        assertEquals("用Yue 设计做界面", polish.apply("用 yue 设计 做界面", listOf("Yue 设计")))
    }
}

/** Optional scorecard for the reference policies, including cases the product has not adopted. */
class ExtendedTextPolicyAuditTest {
    @Test fun scoresReferenceCorpus() {
        val root = File("../../refer/sayin-asr-testdata/golden")
        org.junit.Assume.assumeTrue(root.isDirectory)
        val hotwords = HotwordNormalizer(dictionary())
        val polish = FinalTextPolish.of(dictionary())
        val stages = mapOf<String, (String) -> String>(
            "itn-extended.tsv" to LocalItn::normalize,
            "format-extended.tsv" to { TextFormat.clean(it) },
            "format-invisible.tsv" to { TextFormat.clean(it) },
            "hotword-extended.tsv" to hotwords::apply,
            "pipeline-extended.tsv" to { polish.apply(it) },
        )
        for ((name, transform) in stages) {
            val rows = parseCorpus(name, File(root, name).readLines(Charsets.UTF_8))
            val failed = rows.mapNotNull { row ->
                val output = transform(row.input)
                if (row.matches(output)) null else Triple(row, output, transform(output))
            }
            println("$name ${rows.size - failed.size}/${rows.size} match, ${failed.count { it.first.kind == "MUST_KEEP" }} MUST_KEEP differences")
            for ((row, output, twice) in failed) {
                println("${row.id} ${row.kind} ${row.input} -> $output; expected ${row.expected}; second pass $twice")
            }
        }
    }
}