package seeyuer.sayin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudCostStore
import seeyuer.sayin.asr.CloudPrice
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.CloudRate
import seeyuer.sayin.designsystem.YuePalette
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun CloudCostCard(provider: CloudProvider, store: CloudCostStore) {
    val price = remember(provider) { CloudPrice.forProvider(provider) }
    val totals by remember(store, provider) {
        store.totals(provider).map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val recent by remember(store, provider) { store.recent(provider).catch { emit(emptyList()) } }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val active by store.active.collectAsStateWithLifecycle()
    val issues by store.issues.collectAsStateWithLifecycle()
    val locale = LocalLocale.current.platformLocale
    val number = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 6 } }
    val date = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    val uri = LocalUriHandler.current
    fun yuan(micros: Long) = number.format(BigDecimal.valueOf(micros, 6))
    fun seconds(samples: Long) = number.format((samples + 800) / 1600 / 10.0)
    val unknown = stringResource(R.string.cloud_cost_unknown)
    val currency = stringResource(R.string.cloud_cost_currency)
    Card(
        modifier = Modifier.fillMaxWidth().testTag("cloud-cost-${provider.name}"),
        cornerRadius = 28.dp,
        insideMargin = PaddingValues(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            CloudPriceHeader()
            CloudPriceSummary(price.rate, provider, number, currency, onOpen = { uri.openUri(price.url) })
            val total = totals?.getOrNull()
            if (total != null) {
                CloudUsageSummary(
                    amount = yuan(total.micros),
                    calls = number.format(total.calls),
                    callsUnit = pluralStringResource(R.plurals.cloud_cost_calls_unit, if (total.calls == 1L) 1 else 2),
                    duration = seconds(total.sentSamples),
                    currency = currency,
                )
                if (total.unknown > 0) Text(stringResource(R.string.cloud_cost_unpriced, number.format(total.unknown)), fontSize = 12.sp)
            }
            if (totals?.isFailure == true) {
                Text(stringResource(R.string.cloud_cost_read_error), color = MiuixTheme.colorScheme.error, fontSize = 12.sp)
            }
            if (provider in issues) {
                Text(stringResource(R.string.cloud_cost_write_error), color = MiuixTheme.colorScheme.error, fontSize = 12.sp)
            }
            for (session in active.values.filter { it.provider == provider }) {
                val amount = price.estimate(session.progress)?.let { stringResource(R.string.cloud_cost_yuan, yuan(it)) } ?: unknown
                Text(stringResource(R.string.cloud_cost_live, amount, seconds(session.progress.sentSamples)),
                    modifier = Modifier.testTag("cloud-cost-live"), fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
            }
            if (recent.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.cloud_cost_recent), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    for (entry in recent) {
                        val purpose = stringResource(if (entry.probe) R.string.cloud_cost_probe else R.string.cloud_cost_recognition)
                        val amount = entry.estimateMicros?.let { stringResource(R.string.cloud_cost_yuan, yuan(it)) } ?: unknown
                        val detail = if (!entry.completed) stringResource(R.string.cloud_cost_interrupted)
                        else if (provider == CloudProvider.Qwen) {
                            stringResource(R.string.cloud_cost_token_usage,
                                entry.inputTokens?.let(number::format) ?: unknown, entry.outputTokens?.let(number::format) ?: unknown)
                        } else stringResource(R.string.cloud_cost_seconds, seconds(entry.sentSamples))
                        Text(stringResource(R.string.cloud_cost_entry, date.format(Date(entry.startedAt)), purpose, detail, amount),
                            fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(VoiceLinkIcon.InfoCircle.vector, null, Modifier.size(16.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceSecondary)
                Text(stringResource(R.string.cloud_cost_note), fontSize = 12.sp,
                    lineHeight = 18.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
        }
    }
}

@Composable
private fun CloudPriceHeader() {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background == YuePalette.Neutral950
    val badgeInk = if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight
    val badgeBackground = if (dark) YuePalette.SuccessContainerDark
        else lerp(colors.surface, YuePalette.SuccessContainerLight, 0.45f)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.cloud_cost_title), Modifier.padding(end = 8.dp),
            fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Row(
            Modifier.background(badgeBackground, CircleShape).padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(VoiceLinkIcon.Check.vector, null, Modifier.size(13.dp), tint = badgeInk)
            Text(stringResource(R.string.cloud_cost_checked, CloudPrice.CHECKED_ON), fontSize = 11.sp, color = badgeInk)
        }
    }
}

@Composable
private fun CloudPriceSummary(
    rate: CloudRate,
    provider: CloudProvider,
    number: NumberFormat,
    currency: String,
    onOpen: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val secondary = colors.onSurfaceSecondary
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.testTag("cloud-cost-rate").padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (rate) {
                is CloudRate.Hourly -> {
                    val perMinute = remember(number, rate) {
                        val cents = BigDecimal.valueOf(rate.micros, 4)
                            .divide(BigDecimal.valueOf(60), 1, RoundingMode.HALF_UP)
                        number.format(cents)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(number.format(BigDecimal.valueOf(rate.micros, 6)), Modifier.alignByBaseline(),
                            fontSize = 54.sp, lineHeight = 58.sp, fontWeight = FontWeight.Bold)
                        Text(currency, Modifier.alignByBaseline(), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.cloud_cost_per_hour), Modifier.alignByBaseline(),
                            fontSize = 12.sp, color = secondary)
                    }
                    Text(stringResource(R.string.cloud_cost_per_minute, perMinute), fontSize = 12.sp, color = secondary)
                    if (provider == CloudProvider.TencentGeneral) {
                        Text(stringResource(R.string.cloud_cost_hourly_tier), fontSize = 11.sp, color = secondary)
                    }
                }
                is CloudRate.Tokens -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column {
                            Text(stringResource(R.string.cloud_cost_input_rate), fontSize = 12.sp, color = secondary)
                            CostValue(number.format(rate.inputYuanPerMillion), currency, 30.sp)
                        }
                        Column {
                            Text(stringResource(R.string.cloud_cost_output_rate), fontSize = 12.sp, color = secondary)
                            CostValue(number.format(rate.outputYuanPerMillion), currency, 30.sp)
                        }
                    }
                    Text(stringResource(R.string.cloud_cost_token_basis), fontSize = 12.sp, color = secondary)
                }
            }
        }
        val linkInk = lerp(colors.primary, colors.onSurface, 0.30f)
        Button(
            onClick = onOpen,
            modifier = Modifier.testTag("cloud-cost-official"),
            minHeight = 48.dp,
            cornerRadius = 24.dp,
            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            colors = ButtonDefaults.buttonColors(
                color = lerp(colors.surface, colors.primary, 0.12f),
                contentColor = linkInk,
            ),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cloud_cost_official), fontSize = 13.sp,
                    color = linkInk, fontWeight = FontWeight.Bold)
                Icon(VoiceLinkIcon.ArrowUpRight.vector, null, Modifier.size(15.dp), tint = linkInk)
            }
        }
    }
}

@Composable
private fun CloudUsageSummary(amount: String, calls: String, callsUnit: String, duration: String, currency: String) {
    val colors = MiuixTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxWidth().testTag("cloud-cost-total")
            .background(colors.tertiaryContainerVariant, RoundedCornerShape(20.dp)).padding(vertical = 12.dp),
    ) {
        val uploadedUnit = stringResource(R.string.cloud_cost_seconds_unit)
        if (maxWidth < 248.dp || LocalDensity.current.fontScale > 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UsageMetric(VoiceLinkIcon.Wallet, R.string.cloud_cost_total_label, amount, currency, Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(1.dp).background(colors.dividerLine))
                UsageMetric(VoiceLinkIcon.Waveform, R.string.cloud_cost_calls_label, calls, callsUnit, Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(1.dp).background(colors.dividerLine))
                UsageMetric(VoiceLinkIcon.Upload, R.string.cloud_cost_upload_label, duration, uploadedUnit, Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.height(IntrinsicSize.Min)) {
                UsageMetric(VoiceLinkIcon.Wallet, R.string.cloud_cost_total_label, amount, currency, Modifier.weight(1f))
                Box(Modifier.fillMaxHeight().width(1.dp).background(colors.dividerLine))
                UsageMetric(VoiceLinkIcon.Waveform, R.string.cloud_cost_calls_label, calls, callsUnit, Modifier.weight(1f))
                Box(Modifier.fillMaxHeight().width(1.dp).background(colors.dividerLine))
                UsageMetric(VoiceLinkIcon.Upload, R.string.cloud_cost_upload_label, duration, uploadedUnit, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun UsageMetric(icon: VoiceLinkIcon, label: Int, value: String, unit: String, modifier: Modifier) {
    val secondary = MiuixTheme.colorScheme.onSurfaceSecondary
    Column(modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon.vector, null, Modifier.size(13.dp), tint = secondary)
            Text(stringResource(label), color = secondary, fontSize = 12.sp)
        }
        CostValue(value, unit, 24.sp)
    }
}

@Composable
private fun CostValue(value: String, unit: String, size: TextUnit) {
    val secondary = MiuixTheme.colorScheme.onSurfaceSecondary
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontSize = size, fontWeight = FontWeight.Bold)) { append(value) }
            withStyle(SpanStyle(fontSize = 12.sp, color = secondary)) {
                append(' ')
                append(unit)
            }
        },
        fontSize = size,
        lineHeight = size * 1.15f,
    )
}
