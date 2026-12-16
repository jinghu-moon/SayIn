package seeyuer.sayin.asr

import java.math.BigDecimal
import java.math.RoundingMode

internal sealed interface CloudRate {
    data class Hourly(val micros: Long, val roundUpSeconds: Boolean) : CloudRate
    data class Tokens(val inputYuanPerMillion: BigDecimal, val outputYuanPerMillion: BigDecimal) : CloudRate
}

internal data class CloudPrice(val rate: CloudRate, val url: String, val checkedOn: String = "2026-11-28") {
    /** Integer millionths of CNY. Round once per session, not once per packet. */
    fun estimate(progress: CloudBillingProgress): Long? {
        return when (val price = rate) {
            is CloudRate.Hourly -> {
                val samples = progress.sentSamples
                if (price.roundUpSeconds) ((samples + 15_999) / 16_000 * price.micros + 1_800) / 3_600
                else (samples * price.micros + 28_800_000) / 57_600_000
            }
            is CloudRate.Tokens -> {
                val input = progress.usage?.inputTokens ?: return null
                val output = progress.usage.outputTokens ?: return null
                runCatching {
                    (price.inputYuanPerMillion * input.toBigDecimal() + price.outputYuanPerMillion * output.toBigDecimal())
                        .setScale(0, RoundingMode.HALF_UP).longValueExact()
                }.getOrNull()
            }
        }
    }

    companion object {
        private const val TENCENT = "https://cloud.tencent.com/document/product/1093/35686"
        fun forProvider(provider: CloudProvider): CloudPrice = when (provider) {
            CloudProvider.Doubao -> CloudPrice(CloudRate.Hourly(1_000_000, false),
                "https://docs.volcengine.com/docs/doubao-voice/billing-instructions")
            CloudProvider.Qwen -> CloudPrice(CloudRate.Tokens(BigDecimal("6"), BigDecimal("4.5")),
                "https://help.aliyun.com/zh/model-studio/qwen-audio-3-1-asr-flash-streaming")
            CloudProvider.Tencent -> CloudPrice(CloudRate.Hourly(1_000_000, true), TENCENT)
            CloudProvider.DeepSeek -> CloudPrice(CloudRate.Hourly(780_000, true),
                "https://api-docs.deepseek.com/zh-cn/guides/asr/", checkedOn = "2026-12-13")
        }
    }
}

internal data class CloudBillingProgress(val sentSamples: Long = 0, val usage: CloudUsage? = null)
