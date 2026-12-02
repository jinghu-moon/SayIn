package seeyuer.sayin.asr

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudCostInstrumentedTest {
    @Test fun tracksLiveUsageAndPersistsCompletedAndInterruptedCallsSeparately() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "cloud-usage-${UUID.randomUUID()}.db"
        try {
            val store = CloudCostStore(context, name)
            try {
                val usage = CloudUsage(80, 16)
                val result = store.track(CloudProvider.Qwen, probe = true) { report ->
                    report(CloudBillingProgress(16_000))
                    assertNull(CloudPrice.forProvider(CloudProvider.Qwen).estimate(store.active.value.values.single().progress))
                    report(CloudBillingProgress(16_000, usage))
                    assertEquals(CloudBillingProgress(16_000, usage), store.active.value.values.single().progress)
                    CloudRecognitionResult("", usage)
                }
                assertEquals(usage, result.usage)
                assertTrue(store.active.value.isEmpty())
                try {
                    store.track(CloudProvider.TencentGeneral, probe = false) { report ->
                        report(CloudBillingProgress(8_000))
                        throw CancellationException("fixture")
                    }
                    fail("Cancellation did not propagate")
                } catch (_: CancellationException) {
                    assertTrue(store.active.value.isEmpty())
                }
                store.track(CloudProvider.Doubao, probe = false) { CloudRecognitionResult("") }
            } finally {
                store.close()
            }
            val reopened = CloudCostStore(context, name)
            try {
                assertEquals(CloudCostTotals(1, 16_000, 552, 0), reopened.totals(CloudProvider.Qwen).first())
                val probe = reopened.recent(CloudProvider.Qwen).first().single()
                assertTrue(probe.probe && probe.completed)
                assertEquals(80L, probe.inputTokens)
                assertEquals(16L, probe.outputTokens)
                assertEquals(CloudCostTotals(1, 8_000, 0, 1), reopened.totals(CloudProvider.TencentGeneral).first())
                val interrupted = reopened.recent(CloudProvider.TencentGeneral).first().single()
                assertFalse(interrupted.probe || interrupted.completed)
                assertNull(interrupted.estimateMicros)
                assertEquals(CloudCostTotals(0, 0, 0, 0), reopened.totals(CloudProvider.Tencent).first())
                assertTrue(reopened.recent(CloudProvider.Doubao).first().isEmpty())
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}
