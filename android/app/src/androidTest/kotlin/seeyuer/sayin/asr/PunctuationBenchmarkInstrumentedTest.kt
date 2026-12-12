package seeyuer.sayin.asr

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in (`-e punctuationBenchmark true`) device measurement of the production punctuation stage:
 * cold prepare, native heap growth and restore latency at 32 / 128 / 512 UTF-16 units.
 * Inputs are built from fixed phrases in X-ASR style (commas present, no terminal mark).
 */
@RunWith(AndroidJUnit4::class)
class PunctuationBenchmarkInstrumentedTest {
    @Test
    fun measureRestoreLatency() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("punctuationBenchmark") == "true")
        val heapBefore = Debug.getNativeHeapAllocatedSize()
        val restorer = PunctuationRestorer(instrumentation.targetContext)
        try {
            val coldStart = SystemClock.elapsedRealtimeNanos()
            restorer.prepare()
            val prepareMs = (SystemClock.elapsedRealtimeNanos() - coldStart) / 1e6
            val heapGrowth = Debug.getNativeHeapAllocatedSize() - heapBefore
            val report = JSONObject().put("prepare_ms", prepareMs).put("native_heap_growth_bytes", heapGrowth)
            for (length in LENGTHS) {
                val input = input(length)
                repeat(WARMUP) { restorer.restore(input) }
                val samples = DoubleArray(SAMPLES) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    restorer.restore(input)
                    (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                }.sorted()
                report.put("len$length", JSONObject()
                    .put("p50_ms", samples[SAMPLES / 2])
                    .put("p95_ms", samples[SAMPLES * 95 / 100])
                    .put("p99_ms", samples[SAMPLES * 99 / 100])
                    .put("output", restorer.restore(input).takeLast(40)))
            }
            report.put("pss_kib", Debug.getPss())
            instrumentation.sendStatus(2, Bundle().apply { putString("punctuation_benchmark", report.toString()) })
        } finally {
            restorer.close()
        }
    }

    private fun input(length: Int): String {
        val text = StringBuilder()
        var index = 0
        while (text.length < length) text.append(PHRASES[index++ % PHRASES.size])
        return text.substring(0, length)
    }

    private companion object {
        val LENGTHS = intArrayOf(32, 128, 512)
        const val WARMUP = 5
        const val SAMPLES = 100
        val PHRASES = listOf(
            "我们明天上午先去公司开会", "然后下午再去见客户", "你觉得这个方案怎么样",
            "会议室已经订好了，大概三点开始", "记得把上次的报告带上", "如果有问题的话就提前告诉我",
            "这次版本主要修复了登录问题", "还有几个界面细节需要调整",
        )
    }
}
