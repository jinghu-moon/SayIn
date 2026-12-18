package seeyuer.sayin.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import seeyuer.sayin.R
import seeyuer.miuix.component.SegmentSelector
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.config.RefinementProcessing
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.models.ModelCategory
import seeyuer.sayin.models.LocalModel
import seeyuer.sayin.polish.*
import seeyuer.sayin.ui.AppSheetInsideMargin
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.labelRes
import seeyuer.sayin.ui.plainTextButtonColors
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private val PolishServiceBlue = Color(0xFF1560C0)
private val PolishServiceSecondary = Color(0xFFDDE8F6)

internal class PolishEditorState(config: PolishConfig?, creating: Boolean = false) {
    private val id = config?.id?.takeUnless { creating } ?: java.util.UUID.randomUUID().toString()
    private val revision = config?.revision?.takeUnless { creating } ?: 1L
    var name by mutableStateOf(config?.name.orEmpty())
    var provider by mutableStateOf(config?.provider ?: PolishProvider.DeepSeek)
    var protocol by mutableStateOf(config?.protocol ?: PolishProtocol.Chat)
    var baseUrl by mutableStateOf(config?.baseUrl ?: PolishConfig.preset(PolishProvider.DeepSeek).baseUrl)
    var model by mutableStateOf(config?.model ?: PolishConfig.preset(PolishProvider.DeepSeek).model)
    var key by mutableStateOf(config?.key.orEmpty())
    var apiVersion by mutableStateOf(config?.apiVersion.orEmpty())
    var reveal by mutableStateOf(false)
    var localError by mutableStateOf<Int?>(null)

    fun selectProvider(value: PolishProvider) {
        if (value == provider) return
        provider = value
        val preset = PolishConfig.presets.firstOrNull { it.provider == value } ?: PolishConfig.custom(protocol)
        protocol = preset.protocol
        baseUrl = preset.baseUrl
        model = preset.model
        apiVersion = preset.apiVersion
        key = ""
        localError = null
    }

    fun updateBaseUrl(value: String) {
        if (value.trim().trimEnd('/') != baseUrl.trim().trimEnd('/')) key = ""
        baseUrl = value
        localError = null
    }

    fun selectProtocol(value: PolishProtocol) {
        if (value != protocol) key = ""
        protocol = value
        apiVersion = if (value == PolishProtocol.Messages) "2023-06-01" else ""
    }

    fun build(): PolishConfig {
        val preset = PolishConfig.presets.firstOrNull { it.provider == provider }
        return (preset ?: PolishConfig.custom(protocol)).copy(
            id = id,
            name = name.trim(),
            revision = revision,
            protocol = if (preset != null) preset.protocol else protocol,
            baseUrl = baseUrl.trim(),
            model = model.trim(),
            key = key.trim(),
            apiVersion = if ((preset?.protocol ?: protocol) == PolishProtocol.Messages) apiVersion.trim() else "",
        )
    }

    fun validate(): Int? = when {
        baseUrl.isBlank() || !baseUrl.trim().startsWith("https://") -> R.string.polish_invalid_url
        model.isBlank() -> R.string.polish_invalid_model
        key.isBlank() -> R.string.polish_required
        else -> null
    }
}

@Composable
internal fun PolishSettingsPage(session: SpeakSession, modifier: Modifier, scroll: androidx.compose.foundation.ScrollState,
                                openModels: () -> Unit,
                                openServices: () -> Unit, openUsage: () -> Unit,
                                openApps: () -> Unit = {}, openTerms: () -> Unit = {}, openPrompt: () -> Unit = {},
                                openModelDetails: ((LocalModel) -> Unit)? = null, openAccount: ((String) -> Unit)? = null,
                                localScroll: androidx.compose.foundation.ScrollState = rememberScrollState()) {
    Column(modifier.fillMaxWidth()) {
        SegmentSelector(
            options = RefinementProcessing.entries,
            selected = session.refinementProcessing,
            onSelect = { session.selectRefinementProcessing(it) },
            label = { stringResource(it.labelRes()) },
            icon = { (if (it == RefinementProcessing.Local) SayInIcon.Phone else SayInIcon.Cloud).vector },
            enabled = session.canChangeModels && !session.polish.saving,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("refinement-source"),
        )
        when (session.refinementProcessing) {
            RefinementProcessing.Local -> Column(
                Modifier.fillMaxSize().verticalScroll(localScroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RefinementSourceNotice(SayInIcon.Shield, R.string.refinement_local_notice)
                OfflineModelList(session, ModelCategory.Refinement, openModels, openModelDetails)
                if (session.selectedRefinementModel != null) Notice(stringResource(R.string.refinement_local_quality))
                RefinementPreferences(session, session.refinementReady, session::setAutoLocalRefinement,
                    openApps, openTerms, openPrompt)
            }
            RefinementProcessing.Cloud -> CloudPolishSettings(
                session, Modifier.fillMaxSize(), scroll, openServices, openUsage, openApps, openTerms, openPrompt,
                openAccount ?: { openServices() },
            )
        }
    }
}

@Composable
private fun RefinementSourceNotice(icon: SayInIcon, text: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon.vector, null, Modifier.size(20.dp), tint = MiuixTheme.colorScheme.primary)
        Text(stringResource(text), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

internal fun RefinementProcessing.labelRes() = when (this) {
    RefinementProcessing.Local -> R.string.refinement_source_local
    RefinementProcessing.Cloud -> R.string.refinement_source_cloud
}

@Composable
internal fun refinementTargetLabel(session: SpeakSession): String {
    val processing = session.refinementProcessing
    val manager = session.polish
    val name = when (processing) {
        RefinementProcessing.Local -> session.selectedRefinementModel?.name ?: stringResource(when {
            !session.localModels.initialized -> R.string.settings_storage_calculating
            session.selectedRefinementModelId != null -> R.string.refinement_model_missing
            session.localModels.catalog.refinement.none { it.id in session.localModels.installed } -> R.string.local_model_none
            else -> R.string.local_model_unselected
        })
        RefinementProcessing.Cloud -> manager.config?.let { configLabel(it) }
            ?: stringResource(if (manager.state == PolishConfigState.Corrupt) R.string.polish_config_corrupt
                else R.string.polish_not_configured)
    }
    return stringResource(R.string.refinement_target, stringResource(processing.labelRes()), name)
}

@Composable
private fun CloudPolishSettings(session: SpeakSession, modifier: Modifier, scroll: androidx.compose.foundation.ScrollState,
                                openServices: () -> Unit, openUsage: () -> Unit,
                                openApps: () -> Unit, openTerms: () -> Unit, openPrompt: () -> Unit,
                                openAccount: (String) -> Unit) {
    val manager = session.polish
    val config = manager.config
    val configs = manager.configurations
    var confirmAuto by remember(config) { mutableStateOf(false) }
    var showPrice by remember { mutableStateOf(false) }
    val currentTest = config?.let { manager.testResultFor(it) } ?: PolishTestState.Idle
    val locale = LocalConfiguration.current.locales[0]
    val catalogState by manager.catalogState.collectAsState()
    val catalog = catalogState?.first
    val priceEntry = config?.let { current ->
        catalog?.modelsByProvider?.get(current.officialCatalogProvider)?.firstOrNull { it.id == current.model }
    }
    val preferredCurrency = config?.preferredCurrency ?: "USD"
    var displayCurrency by remember(config?.id, preferredCurrency) { mutableStateOf(preferredCurrency) }
    LaunchedEffect(priceEntry?.currency, preferredCurrency) {
        if (priceEntry != null && priceEntry.currency != preferredCurrency) manager.ensureExchangeRate()
    }
    val exchangeRate = manager.exchangeRate
    Column(modifier.verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        RefinementSourceNotice(SayInIcon.Upload, R.string.polish_upload_note)
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            insideMargin = PaddingValues(0.dp),
            colors = CardDefaults.defaultColors(color = PolishServiceBlue, contentColor = Color.White),
        ) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))) {
                config?.let { ProviderWatermark(it.provider) }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.testTag("polish-current-service"), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        config?.let { ProviderLogo(it.provider, Modifier.size(46.dp), cornerRadius = 14.dp, inset = 7.dp) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(if (config == null) R.string.polish_current_service else R.string.local_model_selected), color = PolishServiceSecondary,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (config == null) stringResource(R.string.polish_not_configured)
                                else configLabel(config),
                                color = Color.White, fontSize = 18.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp,
                                fontWeight = FontWeight.Bold,
                            )
                            if (config != null) Text(config.model, color = PolishServiceSecondary, fontSize = 13.sp)
                        }
                    }
                    if (config != null) {
                        FlowRow(
                            Modifier.fillMaxWidth().heightIn(min = 30.dp).clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    showPrice = true
                                    if (priceEntry != null && displayCurrency != priceEntry.currency) manager.ensureExchangeRate()
                                }.testTag("polish-price"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(stringResource(R.string.polish_model_price), color = PolishServiceSecondary, fontSize = 13.sp)
                            Text(if (priceEntry != null) priceSummary(priceEntry, preferredCurrency, exchangeRate)
                                else stringResource(R.string.polish_price_unknown),
                                color = PolishServiceSecondary, fontSize = 13.sp)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (config != null) {
                            Button(onClick = { openAccount(config.id) }, modifier = Modifier.testTag("refinement-edit-${config.id}"),
                                minHeight = 44.dp, cornerRadius = 24.dp,
                                colors = ButtonDefaults.buttonColors(color = Color.White, contentColor = PolishServiceBlue)) {
                                Text(stringResource(R.string.refinement_edit_service))
                            }
                            Button(onClick = { manager.test(config) }, minHeight = 44.dp, cornerRadius = 24.dp,
                                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                                enabled = !manager.saving && currentTest != PolishTestState.Testing,
                                colors = ButtonDefaults.buttonColors(color = Color.White, contentColor = PolishServiceBlue)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(SayInIcon.Automatic.vector, null, Modifier.size(16.dp), tint = PolishServiceBlue)
                                    Text(stringResource(if (currentTest == PolishTestState.Testing) R.string.polish_testing else R.string.polish_test),
                                        color = PolishServiceBlue, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Button(onClick = openServices, modifier = Modifier.testTag("polish-services"),
                            minHeight = 44.dp, cornerRadius = 24.dp,
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                            colors = ButtonDefaults.buttonColors(color = Color.White.copy(alpha = .20f), contentColor = Color.White)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(if (configs.isEmpty()) R.string.polish_add_config else R.string.polish_services),
                                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(14.dp), tint = Color.White)
                            }
                        }
                    }
                    when (currentTest) {
                        is PolishTestState.Success -> Text(stringResource(R.string.polish_test_ready, currentTest.durationMillis.toInt()),
                            fontSize = 12.sp, color = PolishServiceSecondary)
                        is PolishTestState.Failure -> Text(stringResource(R.string.polish_test_failed, stringResource(currentTest.kind.labelRes())),
                            fontSize = 12.sp, color = Color.White)
                        else -> Unit
                    }
                }
            }
        }
        val otherAccounts = configs.filter { it.id != config?.id }
        if (otherAccounts.isNotEmpty()) PolishSection(R.string.refinement_other_services) {
            otherAccounts.forEachIndexed { index, saved ->
                if (index > 0) PolishDivider()
                BasicComponent(title = configLabel(saved), summary = saved.model,
                    modifier = Modifier.testTag("refinement-account-${saved.id}"),
                    startAction = { ProviderLogo(saved.provider, Modifier.size(30.dp)) },
                    onClick = { openAccount(saved.id) }, enabled = !manager.saving && !session.polishState.running,
                    endActions = {
                        TextButton(stringResource(R.string.polish_activate_service), { manager.selectConfig(saved.id) },
                            modifier = Modifier.testTag("refinement-use-${saved.id}"), minHeight = 48.dp,
                            enabled = !manager.saving && !session.polishState.running, colors = plainTextButtonColors())
                    })
            }
        }
        if (manager.configWriteFailed) {
            Notice(stringResource(R.string.polish_save_failed), error = true)
            TextButton(stringResource(R.string.polish_reload_config), { manager.reload() },
                minHeight = 44.dp, colors = plainTextButtonColors())
        }
        RefinementPreferences(session, config != null && !manager.saving, { enabled ->
            if (enabled && !manager.autoPolishBound) confirmAuto = true else manager.updateAutoPolish(enabled)
        }, openApps, openTerms, openPrompt)
        val usageVersion by manager.usageVersion.collectAsState()
        val summary by produceState<PolishUsageReport?>(null, usageVersion) {
            try { value = manager.usageReport(30, includeDetails = false) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { value = null }
        }
        PolishSection(R.string.polish_usage_section) {
            Column(Modifier.fillMaxWidth().clickable(onClick = openUsage).testTag("polish-usage")) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.polish_stats), Modifier.weight(1f),
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    PolishChevron()
                }
                summary?.let { UsageMetrics(it) }
                summary?.let { Column(Modifier.padding(horizontal = 16.dp)) {
                    UsageCosts(it, displayCurrency = null, rate = null, compact = true)
                } }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = showPrice, onDismissRequest = { showPrice = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .navigationBarsPadding().imePadding().padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.polish_model_price), style = MiuixTheme.textStyles.title2)
                if (priceEntry == null) {
                    Notice(stringResource(R.string.polish_price_manual))
                } else {
                    WindowDropdownPreference(
                        title = stringResource(R.string.polish_currency),
                        items = listOf(stringResource(R.string.polish_currency_usd),
                            stringResource(R.string.polish_currency_cny)),
                        selectedIndex = if (displayCurrency == "USD") 0 else 1,
                        onSelectedIndexChange = {
                            displayCurrency = if (it == 0) "USD" else "CNY"
                            if (displayCurrency != priceEntry.currency) manager.ensureExchangeRate()
                        },
                    )
                    Text(stringResource(R.string.polish_price_reference), fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    priceLine(stringResource(R.string.polish_price_input), priceEntry.inputPerMillion,
                        priceEntry.currency, displayCurrency, exchangeRate)
                    priceLine(stringResource(R.string.polish_price_output), priceEntry.outputPerMillion,
                        priceEntry.currency, displayCurrency, exchangeRate)
                    priceLine(stringResource(R.string.polish_price_cache_read), priceEntry.cacheReadPerMillion,
                        priceEntry.currency, displayCurrency, exchangeRate)
                    priceLine(stringResource(R.string.polish_price_cache_write), priceEntry.cacheWritePerMillion,
                        priceEntry.currency, displayCurrency, exchangeRate)
                    if (priceEntry.tiers.isNotEmpty()) {
                        Text(stringResource(R.string.polish_price_tiers), fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary)
                        priceEntry.tiers.forEach { tier ->
                            Text(stringResource(R.string.polish_price_tier_threshold, tier.minContext), fontSize = 11.sp)
                            priceLine(stringResource(R.string.polish_price_input), tier.rates.input,
                                priceEntry.currency, displayCurrency, exchangeRate)
                            priceLine(stringResource(R.string.polish_price_output), tier.rates.output,
                                priceEntry.currency, displayCurrency, exchangeRate)
                        }
                    }
                    priceEntry.schedule?.let { schedule ->
                        Text(stringResource(R.string.polish_price_schedule), fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary)
                        Text(stringResource(R.string.polish_price_schedule_line, schedule.zoneId, schedule.windows.size), fontSize = 11.sp)
                    }
                    if (priceEntry.priceSource == "basellm") Notice(stringResource(R.string.polish_price_catalog,
                        catalog?.version?.take(12) ?: "?"))
                    else Notice(priceEntry.priceSource)
                }
                if (priceEntry != null && displayCurrency != priceEntry.currency) {
                    Notice(stringResource(if (exchangeRate?.valid == true) R.string.polish_price_converted
                        else R.string.polish_cost_rate_unavailable, priceEntry.currency))
                    if (manager.exchangeRateLoading) Notice(stringResource(R.string.polish_testing))
                    else if (exchangeRate != null) Notice(stringResource(R.string.polish_exchange_source,
                        exchangeRate.cnyPerUsd.toPlainString(),
                        SimpleDateFormat("MM-dd HH:mm", locale).format(Date(exchangeRate.fetchedAt))))
                    else if (manager.exchangeRateError != null) Notice(stringResource(R.string.polish_exchange_failed), error = true)
                    TextButton(stringResource(R.string.polish_catalog_refresh), { manager.ensureExchangeRate(true) },
                        minHeight = 44.dp, colors = plainTextButtonColors())
                }
                TextButton(stringResource(R.string.polish_cancel_action), { showPrice = false },
                    Modifier.fillMaxWidth(), minHeight = 48.dp, colors = plainTextButtonColors())
            }
        }
    WindowDialog(
        title = stringResource(R.string.polish_auto_confirm_title),
        summary = stringResource(R.string.polish_auto_confirm_summary),
        show = confirmAuto,
        onDismissRequest = { confirmAuto = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.polish_cancel_action), { confirmAuto = false },
                Modifier.weight(1f), minHeight = 48.dp)
            TextButton(stringResource(R.string.polish_auto), {
                confirmAuto = false
                manager.updateAutoPolish(true, config)
            }, Modifier.weight(1f).testTag("polish-auto-confirm"), minHeight = 48.dp,
                colors = plainTextButtonColors())
        }
    }
}

@Composable
private fun RefinementPreferences(
    session: SpeakSession,
    canEnableAuto: Boolean,
    onAutoChange: (Boolean) -> Unit,
    openApps: () -> Unit,
    openTerms: () -> Unit,
    openPrompt: () -> Unit,
) {
    val manager = session.polish
    PolishSection(R.string.polish_behavior_section) {
        SwitchPreference(title = stringResource(R.string.polish_auto),
            summary = stringResource(when {
                canEnableAuto -> R.string.polish_auto_summary
                session.refinementProcessing == RefinementProcessing.Local -> R.string.refinement_model_required
                else -> R.string.polish_auto_unbound
            }),
            checked = canEnableAuto && session.autoRefinementEnabled, enabled = canEnableAuto,
            modifier = Modifier.testTag("polish-auto").semantics { if (!canEnableAuto) disabled() },
            onCheckedChange = onAutoChange)
        PolishDivider()
        SwitchPreference(title = stringResource(R.string.polish_streaming),
            summary = stringResource(R.string.polish_streaming_summary), checked = manager.streamingPreview,
            modifier = Modifier.testTag("polish-streaming"), onCheckedChange = manager::updateStreamingPreview)
        PolishDivider()
        BasicComponent(title = stringResource(R.string.polish_app_rules),
            summary = stringResource(R.string.polish_app_rules_summary), onClick = openApps,
            modifier = Modifier.testTag("polish-app-rules"), endActions = { PolishChevron() })
    }
    PolishSection(R.string.polish_personalization_section) {
        BasicComponent(title = stringResource(R.string.polish_terms_title),
            summary = stringResource(R.string.polish_terms_format), onClick = openTerms,
            modifier = Modifier.testTag("polish-terms"), endActions = { PolishChevron() })
        PolishDivider()
        BasicComponent(title = stringResource(R.string.polish_prompt_title),
            summary = stringResource(R.string.polish_prompt_summary), onClick = openPrompt,
            modifier = Modifier.testTag("polish-prompt"), endActions = { PolishChevron() })
    }
}

@Composable
private fun configLabel(config: PolishConfig): String =
    config.name.ifBlank { stringResource(providerLabel(config.provider)) }

@Composable
private fun PolishSection(label: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), Modifier.padding(start = 8.dp), fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary, fontWeight = FontWeight.SemiBold)
        Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp), content = content)
    }
}

@Composable
private fun PolishDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun PolishChevron() {
    Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp),
        tint = MiuixTheme.colorScheme.onSurfaceSecondary)
}

@Composable
private fun UsageCosts(report: PolishUsageReport, displayCurrency: String?, rate: PolishExchangeRate?, compact: Boolean = false) {
    val locale = LocalConfiguration.current.locales[0]
    val converted = report.costs.map { amount ->
        amount.source to convertPolishCost(amount, displayCurrency, rate)
    }
    val byCurrency = converted.groupBy { it.first to it.second.second }
    val hasConversion = report.costs.any { displayCurrency != null && it.currency != displayCurrency }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        byCurrency.forEach { (key, amounts) ->
            val (source, currency) = key
            val formatted = String.format(locale, "%.6f", amounts.sumOf { it.second.first })
            val reported = source == PolishCostSource.Reported.name
            if (compact) {
                Notice(stringResource(if (reported) R.string.polish_stats_cost_reported
                    else R.string.polish_stats_cost_estimated, formatted, currency))
            } else {
                Text(stringResource(if (reported) R.string.polish_cost_reported_label else R.string.polish_cost_estimate_label),
                    fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                Text(stringResource(R.string.polish_cost_amount, formatted, currency), fontSize = 21.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
        if (byCurrency.isEmpty() && !compact) Notice(stringResource(R.string.polish_cost_unknown_short))
        if (report.totals.unknownCost > 0) Text(stringResource(R.string.polish_cost_excluded, report.totals.unknownCost),
            fontSize = 12.sp, color = if (isSystemInDarkTheme()) YuePalette.WarningDark else YuePalette.WarningLight)
        if (hasConversion && rate?.valid != true) Notice(stringResource(R.string.polish_cost_rate_unavailable))
        else if (hasConversion && rate != null) Notice(stringResource(R.string.polish_exchange_source,
            rate.cnyPerUsd.toPlainString(), SimpleDateFormat("MM-dd HH:mm", locale).format(Date(rate.fetchedAt))))
    }
}

@Composable
internal fun PolishUsagePage(session: SpeakSession, modifier: Modifier, scroll: androidx.compose.foundation.ScrollState) {
    val manager = session.polish
    val version by manager.usageVersion.collectAsState()
    var days by remember { mutableIntStateOf(30) }
    var purpose by remember { mutableStateOf<String?>(null) }
    var service by remember { mutableStateOf<String?>(null) }
    var model by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var displayCurrency by remember { mutableStateOf("USD") }
    var expandedCallId by remember { mutableStateOf<String?>(null) }
    val exchangeRate = manager.exchangeRate
    var showFilters by remember { mutableStateOf(false) }
    var draftPurpose by remember { mutableStateOf<String?>(null) }
    var draftService by remember { mutableStateOf<String?>(null) }
    var draftModel by remember { mutableStateOf<String?>(null) }
    val state by produceState<Result<PolishUsageReport>?>(null, version, days, purpose, service, model, page) {
        value = null
        value = try { Result.success(manager.usageReport(days, purpose, service, model, page)) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }
    val report = state?.getOrNull()
    LaunchedEffect(report?.costs, displayCurrency) {
        if (report?.costs?.any { it.currency != displayCurrency } == true) manager.ensureExchangeRate()
    }
    val configurations = manager.configurations
    val all = stringResource(R.string.polish_usage_all)
    val purposes = listOf(null, "polish", "translation", "test")
    val locale = LocalConfiguration.current.locales[0]
    val filterCount = listOf(purpose, service, model).count { it != null }
    Column(modifier.verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TabRowWithContour(
            tabs = listOf(R.string.polish_usage_today, R.string.polish_usage_7d, R.string.polish_usage_30d)
                .map { stringResource(it) },
            selectedTabIndex = listOf(1, 7, 30).indexOf(days).coerceAtLeast(0),
            onTabSelected = { days = listOf(1, 7, 30)[it]; page = 0; model = null },
            modifier = Modifier.fillMaxWidth().testTag("polish-usage-period"),
            height = 44.dp,
            cornerRadius = 22.dp,
        )
        when {
            state?.isFailure == true -> Notice(stringResource(R.string.polish_usage_load_failed), error = true)
            report == null -> Notice(stringResource(R.string.polish_usage_loading))
            else -> {
                Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
                    Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        UsageMetrics(report)
                        PolishDivider()
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.widthIn(min = 148.dp, max = 192.dp)) {
                                UsageCosts(report, displayCurrency, exchangeRate)
                            }
                            TabRowWithContour(
                                tabs = listOf("USD", "CNY"),
                                selectedTabIndex = if (displayCurrency == "USD") 0 else 1,
                                onTabSelected = {
                                    displayCurrency = if (it == 0) "USD" else "CNY"
                                },
                                modifier = Modifier.width(120.dp).testTag("polish-usage-currency"),
                                height = 38.dp, cornerRadius = 19.dp,
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.polish_usage_details), Modifier.weight(1f), fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    TextButton(stringResource(
                        if (filterCount > 0) R.string.polish_usage_filter_count else R.string.polish_usage_filter,
                        filterCount,
                    ), {
                        draftPurpose = purpose; draftService = service; draftModel = model
                        showFilters = true
                    }, minHeight = 44.dp, colors = plainTextButtonColors())
                }
                if (report.entries.isEmpty()) Notice(stringResource(R.string.polish_stats_empty))
                val dateFormat = SimpleDateFormat("MM-dd", locale)
                report.entries.groupBy { java.time.Instant.ofEpochMilli(it.timestamp)
                    .atZone(java.time.ZoneId.systemDefault()).toLocalDate() }.values.forEach { entries ->
                    Text(stringResource(R.string.polish_usage_day_title, dateFormat.format(Date(entries.first().timestamp)), entries.size),
                        fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier.padding(start = 8.dp))
                    Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
                        entries.forEachIndexed { index, entry ->
                            if (index > 0) PolishDivider()
                            StatsRow(entry, locale, displayCurrency, exchangeRate,
                                expanded = expandedCallId == entry.callId,
                                onToggle = { expandedCallId = if (expandedCallId == entry.callId) null else entry.callId })
                        }
                    }
                }
                if (report.totals.calls > POLISH_USAGE_PAGE_SIZE) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(stringResource(R.string.polish_usage_previous), { page-- }, minHeight = 48.dp, enabled = page > 0)
                        TextButton(stringResource(R.string.polish_usage_next), { page++ }, minHeight = 48.dp,
                            enabled = (page + 1L) * POLISH_USAGE_PAGE_SIZE < report.totals.calls)
                    }
                }
            }
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = showFilters, onDismissRequest = { showFilters = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.polish_usage_filter), style = MiuixTheme.textStyles.title2)
                WindowDropdownPreference(title = stringResource(R.string.polish_usage_purpose),
                    items = purposes.map { if (it == null) all else stringResource(usagePurposeLabel(it)) },
                    selectedIndex = purposes.indexOf(draftPurpose),
                    onSelectedIndexChange = { draftPurpose = purposes[it] })
                WindowDropdownPreference(title = stringResource(R.string.polish_usage_service),
                    items = listOf(all) + configurations.map { configLabel(it) },
                    selectedIndex = configurations.indexOfFirst { it.id == draftService } + 1,
                    onSelectedIndexChange = { draftService = configurations.getOrNull(it - 1)?.id; draftModel = null })
                val models = report?.models.orEmpty()
                if (models.isNotEmpty()) {
                    WindowDropdownPreference(title = stringResource(R.string.polish_model), items = listOf(all) + models,
                        selectedIndex = models.indexOf(draftModel) + 1,
                        onSelectedIndexChange = { draftModel = models.getOrNull(it - 1) })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(stringResource(R.string.polish_usage_reset_filters), {
                        draftPurpose = null; draftService = null; draftModel = null
                    }, Modifier.weight(1f), minHeight = 48.dp)
                    TextButton(stringResource(R.string.polish_usage_apply_filters), {
                        purpose = draftPurpose; service = draftService; model = draftModel; page = 0
                        showFilters = false
                    }, Modifier.weight(1f), minHeight = 48.dp, colors = plainTextButtonColors())
                }
                TextButton(stringResource(R.string.polish_cancel_action), { showFilters = false },
                    Modifier.fillMaxWidth(), minHeight = 48.dp, colors = plainTextButtonColors())
            }
        }
}

@Composable
private fun UsageMetrics(report: PolishUsageReport) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        UsageMetric(stringResource(R.string.polish_usage_calls), report.totals.calls.toString(), Modifier.weight(1f))
        Box(Modifier.fillMaxHeight().width(1.dp).background(MiuixTheme.colorScheme.onSurface.copy(alpha = .08f)))
        UsageMetric(stringResource(R.string.polish_usage_token_label), report.totals.tokens.toString(), Modifier.weight(1f))
        Box(Modifier.fillMaxHeight().width(1.dp).background(MiuixTheme.colorScheme.onSurface.copy(alpha = .08f)))
        UsageMetric(stringResource(R.string.polish_usage_median),
            report.medianMillis.takeIf { it > 0 }?.let { stringResource(R.string.polish_stats_duration, it) } ?: "—",
            Modifier.weight(1f))
    }
}

@Composable
private fun UsageMetric(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(label, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

@Composable
internal fun PolishServicesPage(session: SpeakSession, modifier: Modifier, scroll: androidx.compose.foundation.ScrollState,
                                initialAccount: String? = null) {
    val manager = session.polish
    var editingId by remember(initialAccount) { mutableStateOf(initialAccount) }
    var creating by remember { mutableStateOf(false) }
    val config = manager.configurations.firstOrNull { it.id == editingId }
    if (!creating && config == null) {
        Column(modifier.verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (manager.state == PolishConfigState.Corrupt) Notice(stringResource(R.string.polish_config_corrupt), error = true)
            if (manager.configWriteFailed) Notice(stringResource(R.string.polish_save_failed), error = true)
            if (manager.configurations.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
                    manager.configurations.forEachIndexed { index, saved ->
                        if (index > 0) PolishDivider()
                        BasicComponent(
                            title = configLabel(saved),
                            summary = saved.model,
                            startAction = { ProviderLogo(saved.provider, Modifier.size(30.dp)) },
                            onClick = { editingId = saved.id; manager.resetEditorResults() },
                            enabled = !manager.saving,
                            endActions = {
                                if (manager.activeId == saved.id) {
                                    Text(stringResource(R.string.polish_config_active), fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceSecondary)
                                } else {
                                    TextButton(stringResource(R.string.polish_activate_service), { manager.selectConfig(saved.id) },
                                        minHeight = 48.dp, enabled = !manager.saving, colors = plainTextButtonColors())
                                }
                                PolishChevron()
                            },
                        )
                    }
                }
            }
            Button(onClick = { creating = true; manager.resetEditorResults() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("polish-add"), enabled = !manager.saving) {
                Text(stringResource(R.string.polish_add_config))
            }
        }
        return
    }
    fun closeEditor() { editingId = null; creating = false; manager.resetEditorResults() }
    BackHandler { if (!manager.saving) closeEditor() }
    val editor = remember(creating, config?.id, config?.revision) { PolishEditorState(config, creating) }
    val test = manager.testResultFor(editor.build())
    val saving = manager.saving
    val locale = LocalConfiguration.current.locales[0]
    var confirmDelete by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }
    var showAdvanced by remember(creating, config?.id) { mutableStateOf(false) }
    var modelQuery by remember { mutableStateOf("") }
    val catalog by manager.catalogState.collectAsState()
    val draft = editor.build()
    val candidates = (catalog?.first?.modelsByProvider?.get(draft.officialCatalogProvider).orEmpty() +
        manager.modelsFor(draft).map { PolishCatalogModel(it, it, "custom", false, null, null, null) })
        .distinctBy { it.id }
    val providers = PolishProvider.entries
    Column(modifier.verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(stringResource(R.string.polish_services), { closeEditor() }, minHeight = 48.dp,
            enabled = !saving, colors = plainTextButtonColors())
        Card {
            val providerItems = providers.map { provider ->
                DropdownItem(
                    text = stringResource(providerLabel(provider)),
                    selected = provider == editor.provider,
                    onClick = { editor.selectProvider(provider) },
                    icon = { iconModifier -> ProviderLogo(provider, iconModifier.size(24.dp)) },
                )
            }
            WindowDropdownPreference(
                entry = DropdownEntry(items = providerItems),
                title = stringResource(providerLabel(editor.provider)),
                summary = editor.model,
                startAction = { ProviderLogo(editor.provider, Modifier.size(26.dp)) },
                showValue = false,
            )
        }
        Card {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(editor.name, { editor.name = it.take(80) },
                    Modifier.fillMaxWidth().testTag("polish-config-name"),
                    label = stringResource(R.string.polish_config_name), singleLine = true, enabled = !saving)
                BasicComponent(
                    title = stringResource(R.string.polish_model),
                    summary = editor.model.ifBlank { null },
                    onClick = { modelQuery = ""; showModels = true },
                    modifier = Modifier.testTag("polish-model"),
                )
                if (editor.provider.usesGateway) {
                    TextField(editor.baseUrl, { editor.updateBaseUrl(it.take(300)) },
                        Modifier.fillMaxWidth().testTag("polish-base-url"),
                        label = stringResource(R.string.polish_gateway_address), singleLine = true, enabled = !saving)
                }
                TextField(editor.key, { editor.key = it.take(8192); editor.localError = null },
                    Modifier.fillMaxWidth().testTag("polish-key"), label = stringResource(R.string.polish_key),
                    singleLine = true, enabled = !saving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    visualTransformation = if (editor.reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton({ editor.reveal = !editor.reveal }, Modifier.size(48.dp)) {
                            Icon((if (editor.reveal) SayInIcon.EyeOff else SayInIcon.Eye).vector,
                                stringResource(if (editor.reveal) R.string.polish_hide_key else R.string.polish_show_key),
                                Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
                        }
                    })
                BasicComponent(
                    title = stringResource(R.string.polish_advanced),
                    summary = editor.baseUrl,
                    onClick = { showAdvanced = !showAdvanced },
                    modifier = Modifier.testTag("polish-advanced"),
                )
                if (showAdvanced) {
                    if (!editor.provider.usesGateway) TextField(editor.baseUrl, { editor.updateBaseUrl(it.take(300)) },
                        Modifier.fillMaxWidth().testTag("polish-base-url"), label = stringResource(R.string.polish_base_url),
                        singleLine = true, enabled = !saving)
                    if (editor.provider == PolishProvider.Custom) {
                        WindowDropdownPreference(
                            title = stringResource(R.string.polish_protocol),
                            items = listOf(stringResource(R.string.polish_protocol_chat),
                                stringResource(R.string.polish_protocol_messages)),
                            selectedIndex = if (editor.protocol == PolishProtocol.Chat) 0 else 1,
                            onSelectedIndexChange = {
                                editor.selectProtocol(if (it == 0) PolishProtocol.Chat else PolishProtocol.Messages)
                            },
                        )
                    } else {
                        BasicComponent(
                            title = stringResource(R.string.polish_protocol),
                            summary = stringResource(if ((PolishConfig.presets.firstOrNull { p -> p.provider == editor.provider }?.protocol ?: editor.protocol) == PolishProtocol.Chat)
                                R.string.polish_protocol_chat else R.string.polish_protocol_messages),
                        )
                    }
                    if ((PolishConfig.presets.firstOrNull { it.provider == editor.provider }?.protocol ?: editor.protocol) == PolishProtocol.Messages &&
                        editor.provider == PolishProvider.Custom) {
                        TextField(editor.apiVersion, { editor.apiVersion = it.take(40) },
                            Modifier.fillMaxWidth().testTag("polish-api-version"), label = stringResource(R.string.polish_api_version),
                            singleLine = true, enabled = !saving)
                    }
                }
            }
        }
        editor.localError?.let { Text(stringResource(it), fontSize = 12.sp, color = MiuixTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({
                val error = editor.validate()
                if (error != null) { editor.localError = error; return@Button }
                session.polish.test(editor.build())
            }, Modifier.weight(1f).testTag("polish-test"), enabled = !saving && test != PolishTestState.Testing) {
                Text(stringResource(if (test == PolishTestState.Testing) R.string.polish_testing else R.string.polish_test))
            }
            Button({
                val error = editor.validate()
                if (error != null) { editor.localError = error; return@Button }
                session.polish.save(editor.build()) { error ->
                    if (error == null) closeEditor() else editor.localError = R.string.polish_save_failed
                }
            }, Modifier.weight(1f).testTag("polish-save"), enabled = !saving) {
                Text(stringResource(if (saving) R.string.polish_saving else R.string.polish_save))
            }
        }
        when (test) {
            PolishTestState.Testing -> Notice(stringResource(R.string.polish_testing))
            is PolishTestState.Success -> Notice(stringResource(R.string.polish_test_ready, test.durationMillis.toInt()))
            is PolishTestState.Failure -> Notice(stringResource(R.string.polish_test_failed, stringResource(test.kind.labelRes())), error = true)
            PolishTestState.Idle -> Unit
        }
        Text(stringResource(R.string.polish_key_binding_note), fontSize = 11.5.sp, lineHeight = 17.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary)
        if (!creating && config != null) {
            TextButton(stringResource(R.string.polish_delete_config), { confirmDelete = true },
                minHeight = 48.dp, enabled = !saving, colors = plainTextButtonColors())
        }
    }
    LaunchedEffect(showModels, candidates, draft.preferredCurrency) {
        if (showModels && candidates.any { it.inputPerMillion != null && it.currency != draft.preferredCurrency }) manager.ensureExchangeRate()
    }
    val filtered = if (modelQuery.isBlank()) candidates
        else candidates.filter {
            it.id.contains(modelQuery, ignoreCase = true) || it.name.contains(modelQuery, ignoreCase = true)
        }
        OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = showModels, onDismissRequest = { showModels = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .imePadding().navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.polish_catalog_title), style = MiuixTheme.textStyles.title2)
                TextField(modelQuery, { modelQuery = it.take(120) }, Modifier.fillMaxWidth(),
                    label = stringResource(R.string.polish_search_model), singleLine = true)
                if (editor.build().officialCatalogProvider != null) {
                    TextButton(stringResource(if (manager.catalogChecking) R.string.polish_catalog_refreshing else R.string.polish_catalog_refresh),
                        { manager.refreshCatalog() }, minHeight = 48.dp, enabled = !manager.catalogChecking)
                    val checked = catalog?.second ?: 0L
                    if (checked > 0) Notice(stringResource(R.string.polish_catalog_checked,
                        SimpleDateFormat("MM-dd HH:mm", locale).format(Date(checked))))
                    if (manager.catalogError != null) Notice(stringResource(R.string.polish_catalog_refresh_failed), error = true)
                } else if (editor.provider.usesGateway && editor.protocol == PolishProtocol.Chat) {
                    TextButton(stringResource(if (manager.customModelsLoading) R.string.polish_fetching_models else R.string.polish_fetch_models),
                        { manager.refreshCustomModels(editor.build()) }, minHeight = 48.dp,
                        enabled = !manager.customModelsLoading && editor.key.isNotBlank() && editor.baseUrl.isNotBlank())
                    if (manager.customModelsErrorFor(editor.build())) Notice(stringResource(R.string.polish_models_refresh_failed), error = true)
                }
                if (modelQuery.isNotBlank() && filtered.none { it.id == modelQuery.trim() }) {
                    TextButton(stringResource(R.string.polish_use_model_id, modelQuery.trim()), {
                        editor.model = modelQuery.trim()
                        editor.localError = null
                        showModels = false
                    }, minHeight = 48.dp)
                }
                if (filtered.isEmpty()) Notice(stringResource(R.string.polish_catalog_empty))
                filtered.forEach { model ->
                    BasicComponent(title = model.name, summary = model.id, onClick = {
                        editor.model = model.id
                        editor.localError = null
                        showModels = false
                    }, endActions = {
                        val input = model.inputPerMillion
                        val output = model.outputPerMillion
                        if (input != null && output != null) {
                            Text(stringResource(R.string.polish_price_candidate_line, formatPrice(input, model.currency, draft.preferredCurrency, manager.exchangeRate),
                                formatPrice(output, model.currency, draft.preferredCurrency, manager.exchangeRate)),
                                fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                        }
                        if (editor.model == model.id) Icon(SayInIcon.Check.vector, null, Modifier.size(20.dp))
                    })
                }
                TextButton(stringResource(R.string.polish_cancel_action), { showModels = false },
                    Modifier.fillMaxWidth(), minHeight = 48.dp, colors = plainTextButtonColors())
            }
        }
    WindowDialog(
        title = stringResource(R.string.polish_delete_config),
        summary = stringResource(R.string.polish_delete_config_confirm),
        show = confirmDelete,
        onDismissRequest = { confirmDelete = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.polish_cancel_action), { confirmDelete = false },
                modifier = Modifier.weight(1f), minHeight = 48.dp)
            TextButton(stringResource(R.string.polish_delete_config_action), {
                confirmDelete = false
                config?.let { session.polish.deleteConfig(it.id) { error ->
                    if (error == null) closeEditor() else editor.localError = R.string.polish_save_failed
                } }
            }, modifier = Modifier.weight(1f).testTag("polish-delete-confirm"), minHeight = 48.dp,
                colors = plainTextButtonColors())
        }
    }
}

@Composable
private fun priceLine(label: String, perMillion: Double?, sourceCurrency: String, currency: String,
                      rate: PolishExchangeRate?) {
    if (perMillion == null) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp)
        Text(stringResource(R.string.polish_price_per_million,
            formatPrice(perMillion, sourceCurrency, currency, rate)), fontSize = 12.sp)
    }
}

@Composable
private fun priceSummary(entry: PolishCatalogModel, currency: String, rate: PolishExchangeRate?): String {
    val input = entry.inputPerMillion?.let { formatPrice(it, entry.currency, currency, rate) } ?: "?"
    val output = entry.outputPerMillion?.let { formatPrice(it, entry.currency, currency, rate) } ?: "?"
    return stringResource(R.string.polish_price_per_million,
        "${stringResource(R.string.polish_price_input)} $input · ${stringResource(R.string.polish_price_output)} $output")
}

private fun formatPrice(perMillion: Double, sourceCurrency: String, currency: String, rate: PolishExchangeRate?): String {
    val (value, code) = convertPolishCurrency(java.math.BigDecimal.valueOf(perMillion), sourceCurrency, currency, rate)
    val amount = value.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return when (code) {
        "CNY" -> "¥$amount"
        "USD" -> "$$amount"
        else -> "$amount $code"
    }
}

@Composable
private fun Notice(text: String, error: Boolean = false) {
    Text(text, fontSize = 12.sp, lineHeight = 18.sp,
        color = if (error) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceSecondary)
}

private fun usagePurposeLabel(purpose: String): Int = when (purpose) {
    "translation" -> R.string.polish_usage_purpose_translation
    "test" -> R.string.polish_usage_purpose_test
    else -> R.string.polish_usage_purpose_polish
}

@Composable
private fun StatsRow(entry: PolishStatsEntry, locale: Locale,
                        displayCurrency: String = "USD", rate: PolishExchangeRate? = null,
                        expanded: Boolean = false, onToggle: () -> Unit = {}) {
    val colors = MiuixTheme.colorScheme
    val success = entry.outcome == "success" || entry.outcome == "test"
    val dark = isSystemInDarkTheme()
    val statusColor = when {
        success -> if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight
        entry.outcome == "unsent" || entry.outcome == "pending" -> colors.onSurfaceSecondary
        else -> colors.error
    }
    val status = when (entry.outcome) {
        "success", "test" -> R.string.polish_stats_success
        "unsent" -> R.string.polish_stats_unsent
        "pending" -> R.string.polish_usage_loading
        else -> R.string.polish_stats_failure
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle)
        .testTag("polish-usage-row-${entry.callId}").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(usagePurposeLabel(entry.purpose)), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(6.dp).background(statusColor, CircleShape))
                    Text(stringResource(status), fontSize = 12.sp, color = statusColor)
                }
            }
            Text(SimpleDateFormat("HH:mm", locale).format(Date(entry.timestamp)),
                fontSize = 12.sp, color = colors.onSurfaceSecondary)
        }
        Text(stringResource(R.string.polish_stats_entry_title, stringResource(providerLabel(PolishProvider.from(entry.provider))),
            entry.responseModel ?: entry.model), fontSize = 13.sp, color = colors.onSurfaceSecondary)
        val amount = entry.costMicros?.let { micros ->
            entry.costCurrency?.let { currency -> PolishUsageAmount(currency, entry.costSource.name, micros) }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.polish_stats_tokens, entry.inputTokens?.toString() ?: "?", entry.outputTokens?.toString() ?: "?") +
                " · " + stringResource(R.string.polish_stats_duration, entry.durationMillis),
                fontSize = 12.sp, color = colors.onSurfaceSecondary)
            if (amount != null) {
                val (value, currency) = convertPolishCost(amount, displayCurrency, rate)
                Text(stringResource(R.string.polish_cost_amount, String.format(locale, "%.6f", value), currency),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } else {
                Text(stringResource(R.string.polish_cost_unknown_short), fontSize = 12.sp,
                    color = if (dark) YuePalette.WarningDark else YuePalette.WarningLight)
            }
        }
        if (expanded) {
            Text(stringResource(R.string.polish_usage_request_model, entry.model), fontSize = 10.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceSecondary)
            entry.responseModel?.let {
                Text(stringResource(R.string.polish_usage_response_model, it), fontSize = 10.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
            if (entry.cacheReadTokens != null || entry.cacheWriteTokens != null) {
                Text(stringResource(R.string.polish_usage_cache,
                    entry.cacheReadTokens?.toString() ?: "?", entry.cacheWriteTokens?.toString() ?: "?"),
                    fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
            entry.reasoningTokens?.let {
                Text(stringResource(R.string.polish_usage_reasoning, it.toString()), fontSize = 10.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
            amount?.let {
                Text(stringResource(if (entry.costSource == PolishCostSource.Reported) R.string.polish_stats_cost_reported
                    else R.string.polish_stats_cost_estimated,
                    String.format(locale, "%.6f", java.math.BigDecimal.valueOf(it.micros, 6)), it.currency),
                    fontSize = 10.5.sp, color = colors.onSurfaceSecondary)
            }
            entry.priceRule?.let {
                Text(stringResource(R.string.polish_usage_price_source, it), fontSize = 10.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
        }
    }
}

internal fun providerLabel(provider: PolishProvider): Int = when (provider) {
    PolishProvider.DeepSeek -> R.string.polish_provider_deepseek
    PolishProvider.Qwen -> R.string.polish_provider_qwen
    PolishProvider.OpenAi -> R.string.polish_provider_openai
    PolishProvider.Anthropic -> R.string.polish_provider_anthropic
    PolishProvider.Meta -> R.string.polish_provider_meta
    PolishProvider.Sub2Api -> R.string.polish_provider_sub2api
    PolishProvider.NewApi -> R.string.polish_provider_newapi
    PolishProvider.Mistral -> R.string.polish_provider_mistral
    PolishProvider.Gemini -> R.string.polish_provider_gemini
    PolishProvider.Kimi -> R.string.polish_provider_kimi
    PolishProvider.Hunyuan -> R.string.polish_provider_hunyuan
    PolishProvider.Doubao -> R.string.polish_provider_doubao
    PolishProvider.Zai -> R.string.polish_provider_zai
    PolishProvider.Custom -> R.string.polish_provider_custom
}
