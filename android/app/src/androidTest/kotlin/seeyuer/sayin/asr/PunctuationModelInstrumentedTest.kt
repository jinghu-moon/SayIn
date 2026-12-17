package seeyuer.sayin.asr

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Each bundled model against independently generated x86 ONNX Runtime logits.
 * The production output must equal the device decode from the model selected by the 128-code-point contract.
 */
@RunWith(AndroidJUnit4::class)
class PunctuationModelInstrumentedTest {
    @Test
    fun bundledModelReproducesPythonGoldens() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun goldens(file: String) = instrumentation.context.assets.open(file).bufferedReader().useLines { lines ->
            lines.filter(String::isNotBlank).map(::JSONObject).toList()
        }
        val l1 = goldens("punctuation-l1-goldens.jsonl")
        val electra = goldens("punctuation-electra-short-goldens.jsonl")
        val electraRows = electra.associateBy { it.getString("id") }
        for (row in l1) {
            val input = row.getString("input")
            if (input.codePointCount(0, input.length) <= 128) {
                assertEquals(input, electraRows.getValue(row.getString("id")).getString("input"))
            }
        }
        assertTrue(electra.any { it.getString("id").startsWith("len-") })
        PunctuationRestorer(instrumentation.targetContext).use { restorer ->
            assertModel("punc-l1.int8.onnx", l1, restorer, shortModel = false)
            assertModel("punc-l1-electra.int8.onnx", electra, restorer, shortModel = true)
        }
    }

    private fun assertModel(asset: String, goldens: List<JSONObject>, restorer: PunctuationRestorer, shortModel: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.targetContext.assets
        val vocab = assets.open("punctuation/vocab.txt").bufferedReader().readLines()
        PunctuationOnnx.Session(assets.open("punctuation/$asset").use { it.readBytes() }, 2).use { session ->
            val six = JSONArray(session.metadata("sayin.punc.bias")).let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
            val bias = PunctuationBias.fromSix(six)
            val model = PunctuationModel(PunctuationTokenizer.load(vocab.asSequence()), bias,
                checkNotNull(session.metadata("sayin.punc.max_tokens")).toInt(), session::run)
            var maxDiff = 0f
            val rowDiffs = ArrayList<Float>()
            var noisy = 0
            var exact = 0
            for (row in goldens) {
                val id = row.getString("id")
                // Android regexes run on ICU, not java.util.regex: the protected spans must still match Python.
                val text = row.getString("input")
                val cps = text.codePoints().toArray()
                if (shortModel) assertTrue(id, cps.size <= 128)
                val productUsesModel = shortModel == (cps.size <= 128)
                val output = if (productUsesModel) restorer.restore(text) else model.punctuate(text)
                val legal = PunctuationGaps.legalMask(text, cps)
                assertEquals(id, row.getString("legal"), legal.joinToString("") { if (it) "1" else "0" })
                if (output == row.getString("output")) exact++
                if (row.isNull("logits")) {
                    assertEquals(id, text, output)
                    continue
                }
                val expected = row.getJSONArray("logits").let { rows ->
                    FloatArray(rows.length() * C) { rows.getJSONArray(it / C).getDouble(it % C).toFloat() }
                }
                val actual = model.gapLogits(cps)
                val rowDiff = expected.indices.maxOf { kotlin.math.abs(expected[it] - actual[it]) }
                rowDiffs += rowDiff
                maxDiff = maxOf(maxDiff, rowDiff)
                if (rowDiff > 1e-3f) noisy++
                val labels = PunctuationGaps.decode(actual, legal, PunctuationGaps.terminalGap(cps), bias)
                assertEquals(id, PunctuationGaps.apply(cps, labels), output)
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("punctuation_goldens", JSONObject().put("model", asset)
                    .put("rows", goldens.size).put("exact_outputs", exact)
                    .put("max_logit_diff", maxDiff.toDouble()).put("rows_over_1e-3", noisy)
                    .put("median_row_diff", rowDiffs.sorted()[rowDiffs.size / 2].toDouble()).toString())
            })
            assertTrue("$asset max logit diff $maxDiff", maxDiff <= MAX_LOGIT_DIFF)
        }
    }

    private companion object {
        const val C = PunctuationGaps.CLASSES
        /**
         * Measured noise: ARM vs x86 up to 0.39 (long windowed rows; short rows up to 0.22), and x86 alone moves
         * 0.12 between graph optimisation levels. Structural faults measured on the long rows: a wrong window
         * width moves logits by 2.2 to 3.1, a wrong window owner by 6, and a shifted gap hits the 1e4 KEEP row.
         */
        const val MAX_LOGIT_DIFF = 1f
    }
}
