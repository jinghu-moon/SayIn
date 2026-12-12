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
 * The bundled L1 model on the device against `punctuation-l1-goldens.jsonl` (x86 ONNX Runtime logits from
 * `l1.py goldens`). Dynamic INT8 rounds differently on ARM and x86, so logits agree within [MAX_LOGIT_DIFF]
 * rather than exactly; the production output must be the decode of the device's own logits.
 */
@RunWith(AndroidJUnit4::class)
class PunctuationModelInstrumentedTest {
    @Test
    fun bundledModelReproducesPythonGoldens() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val goldens = instrumentation.context.assets.open("punctuation-l1-goldens.jsonl").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map(::JSONObject).toList()
        }
        val outputs = PunctuationRestorer(context).use { restorer -> goldens.map { restorer.restore(it.getString("input")) } }

        val assets = context.assets
        val vocab = assets.open("punctuation/vocab.txt").bufferedReader().readLines()
        PunctuationOnnx.Session(assets.open("punctuation/punc-l1.int8.onnx").use { it.readBytes() }, 2).use { session ->
            val six = JSONArray(session.metadata("sayin.punc.bias")).let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
            val bias = PunctuationBias.fromSix(six)
            val model = PunctuationModel(PunctuationTokenizer.load(vocab.asSequence()), bias,
                checkNotNull(session.metadata("sayin.punc.max_tokens")).toInt(), session::run)
            var maxDiff = 0f
            val rowDiffs = ArrayList<Float>()
            var noisy = 0
            var exact = 0
            for ((row, output) in goldens.zip(outputs)) {
                val id = row.getString("id")
                // Android regexes run on ICU, not java.util.regex: the protected spans must still match Python.
                val text = row.getString("input")
                val cps = text.codePoints().toArray()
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
                putString("punctuation_goldens", JSONObject().put("rows", goldens.size).put("exact_outputs", exact)
                    .put("max_logit_diff", maxDiff.toDouble()).put("rows_over_1e-3", noisy)
                    .put("median_row_diff", rowDiffs.sorted()[rowDiffs.size / 2].toDouble()).toString())
            })
            assertTrue("max logit diff $maxDiff", maxDiff <= MAX_LOGIT_DIFF)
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
