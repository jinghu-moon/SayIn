package seeyuer.sayin.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudPricingTest {
    @Test fun durationRatesMatchConfiguredEngines() {
        val hour = CloudBillingProgress(57_600_000)
        assertEquals(1_000_000L, CloudPrice.forProvider(CloudProvider.Doubao).estimate(hour))
        assertEquals(1_000_000L, CloudPrice.forProvider(CloudProvider.Tencent).estimate(hour))
        assertEquals(3_200_000L, CloudPrice.forProvider(CloudProvider.TencentGeneral).estimate(hour))
    }

    @Test fun tencentRoundsPartialSecondsWithoutChargingAnEmptySession() {
        val price = CloudPrice.forProvider(CloudProvider.TencentGeneral)
        assertEquals(0L, price.estimate(CloudBillingProgress()))
        assertEquals(889L, price.estimate(CloudBillingProgress(1)))
        assertEquals(889L, price.estimate(CloudBillingProgress(16_000)))
        assertEquals(1_778L, price.estimate(CloudBillingProgress(16_001)))
        assertEquals(28L, CloudPrice.forProvider(CloudProvider.Doubao).estimate(CloudBillingProgress(1_600)))
    }

    @Test fun tokenBillRequiresBothCountersAndUsesReportedZero() {
        val price = CloudPrice.forProvider(CloudProvider.Qwen)
        assertNull(price.estimate(CloudBillingProgress(16_000)))
        assertNull(price.estimate(CloudBillingProgress(16_000, CloudUsage(80, null))))
        assertEquals(480L, price.estimate(CloudBillingProgress(16_000, CloudUsage(80, 0))))
        assertEquals(552L, price.estimate(CloudBillingProgress(16_000, CloudUsage(80, 16))))
    }
}
