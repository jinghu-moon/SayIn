package seeyuer.sayin.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.core.KitIcons
import com.iconkit.lobe.Bilibiliindex
import com.iconkit.lobe.Hunyuan
import com.iconkit.lobe.Lobe
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudIssue
import seeyuer.sayin.asr.CloudPrice
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.CloudRate
import seeyuer.sayin.asr.CloudSettingsState
import seeyuer.sayin.asr.CloudSettingsStatus
import seeyuer.sayin.asr.LocalSilence
import seeyuer.miuix.component.SegmentedControl
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.models.LocalModel
import seeyuer.sayin.models.ModelCategory
import seeyuer.sayin.ui.SpeakInputSource
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.activeTitleRes
import seeyuer.sayin.ui.titleRes
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.math.BigDecimal

/** Active engine card: SayIn brand blue with lightweight capsule details. */
private val ActiveProviderTop = Color(0xFF1F75DB)

@Composable
internal fun RecognitionPage(
    session: SpeakSession,
    cloudState: CloudSettingsState,
    onOpenCloud: (CloudProvider) -> Unit,
    onSelectCloud: (CloudProvider) -> Unit,
    onOpenHotwords: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenLocalModel: (LocalModel) -> Unit,
    modifier: Modifier,
    offlineScroll: ScrollState,
    cloudScroll: ScrollState,
) {
    val selected = if (session.lastVoiceSource == SpeakInputSource.Cloud) SpeakInputSource.Cloud else SpeakInputSource.Local
    val canChangeEngine = !session.busy && !session.requestLocked && !session.translation.running &&
        !session.translationStopping && !session.translationPreparing
    SegmentedControl(
        first = SpeakInputSource.Local,
        second = SpeakInputSource.Cloud,
        selected = selected,
        onSelect = session::selectSource,
        label = { source ->
            stringResource(if (source == SpeakInputSource.Cloud) R.string.settings_engine_cloud else R.string.settings_engine_local)
        },
        icon = { source -> (if (source == SpeakInputSource.Cloud) SayInIcon.Cloud else SayInIcon.Phone).vector },
        enabled = canChangeEngine,
        modifier = modifier,
        selectorModifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp)
            .testTag("settings-recognition-engine"),
        indicatorModifier = Modifier.testTag("recognition-mode-indicator"),
    ) { source ->
        val cloud = source == SpeakInputSource.Cloud
        val cloudWarning = cloud && (cloudState.issue == CloudIssue.Storage ||
            cloudState.status != CloudSettingsStatus.Loading && cloudState.config == null)
        val note = when {
            !cloud -> R.string.settings_local_private_note
            cloudState.issue == CloudIssue.Storage -> R.string.settings_engine_cloud_read_error
            cloudState.status == CloudSettingsStatus.Loading -> R.string.cloud_loading
            cloudState.config == null -> R.string.settings_cloud_need_config
            else -> R.string.settings_cloud_upload_note
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(if (cloud) cloudScroll else offlineScroll)
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RecognitionNote(if (cloud) SayInIcon.Upload else SayInIcon.Shield, stringResource(note),
                if (cloudWarning) warningColor() else MiuixTheme.colorScheme.onSurfaceSecondary)
            if (cloud) {
                CloudServiceList(cloudState, canChangeEngine, onOpenCloud, onSelectCloud)
            } else {
                OfflineModelList(session, ModelCategory.Recognition, onOpenModels, onOpenLocalModel)
            }
            RecognitionBehavior(session, cloudState, onOpenHotwords)
            RecognitionNote(SayInIcon.InfoCircle, stringResource(R.string.settings_recognition_short_note))
        }
    }
}

@Composable
internal fun OfflineModelList(
    session: SpeakSession,
    category: ModelCategory,
    openManagement: () -> Unit,
    openDetails: ((LocalModel) -> Unit)? = null,
) {
    val models = session.localModels
    val selected = session.selectedLocalModel(category)
    val installed = models.catalog.entries(category).filter { it.id in models.installed || it.id == selected?.id }
    val others = installed.filter { it.id != selected?.id }
    val icon = category.icon
    if (selected != null) {
        ActiveLocalModelCard(selected, selected.id == models.catalog.recommendedId(category), openDetails)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (others.isNotEmpty()) RecognitionSectionLabel(R.string.recognition_other_models)
        RecognitionGroup {
            if (selected == null) {
                BasicComponent(
                    title = stringResource(when {
                        !models.initialized -> R.string.settings_storage_calculating
                        category == ModelCategory.Refinement && session.selectedRefinementModelId != null -> R.string.refinement_model_missing
                        installed.isEmpty() -> R.string.local_model_none
                        else -> R.string.local_model_unselected
                    }),
                    startAction = { RecognitionListIcon(icon) },
                )
                RecognitionDivider()
            }
            for (model in others) {
                BasicComponent(
                    title = model.name,
                    summary = stringResource(R.string.local_model_meta, stringResource(model.mode), modelMetadata(model)),
                    startAction = { RecognitionListIcon(icon) },
                    endActions = {
                        RecognitionUseButton(Modifier.testTag("local-model-use-${model.id}"), session.canChangeModels) {
                            session.activateLocalModel(model)
                        }
                    },
                )
                RecognitionDivider(start = 62)
            }
            BasicComponent(
                title = stringResource(if (category == ModelCategory.Refinement && installed.isEmpty()) {
                    R.string.local_model_import
                } else R.string.recognition_manage_models),
                summary = stringResource(R.string.recognition_manage_models_summary),
                modifier = Modifier.testTag(
                    when (category) {
                        ModelCategory.Recognition -> "recognition-manage-models"
                        ModelCategory.Translation -> "translation-manage-models"
                        ModelCategory.Refinement -> "refinement-manage-models"
                    },
                ),
                startAction = { RecognitionListIcon(SayInIcon.Folder, accent = true) },
                endActions = {
                    if (installed.isNotEmpty()) {
                        Text(Formatter.formatFileSize(LocalContext.current, installed.sumOf {
                            if (category == ModelCategory.Refinement) models.installed[it.id] ?: 0L else it.bytes
                        }),
                            fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    }
                    RecognitionChevron()
                },
                onClick = openManagement,
            )
        }
    }
}

@Composable
internal fun CloudServiceList(
    state: CloudSettingsState,
    canSelect: Boolean,
    onOpen: (CloudProvider) -> Unit,
    onSelect: (CloudProvider) -> Unit,
) {
    val current = state.config?.provider?.takeIf { state.issue != CloudIssue.Storage }
    CloudServiceCards(
        providers = CloudProvider.entries,
        current = current,
        status = { provider ->
            when {
                state.issue == CloudIssue.Storage -> R.string.settings_engine_cloud_read_error
                state.status == CloudSettingsStatus.Loading -> R.string.cloud_loading
                state.configFor(provider) != null -> R.string.settings_engine_cloud_configured_short
                else -> R.string.settings_engine_cloud_missing_short
            }
        },
        title = { it.titleRes() },
        activeTitle = { it.activeTitleRes() },
        activeDescription = { it.descriptionRes() },
        activeContent = { provider -> CloudProviderInfo(provider) },
        logo = { ProviderLogo(it, Modifier.size(36.dp)) },
        busy = state.busy,
        canSelect = canSelect,
        activeIcon = SayInIcon.Waveform,
        activeTag = "recognition-current-cloud",
        tagPrefix = "cloud",
        onOpen = onOpen,
        onSelect = onSelect,
        watermark = { it.watermark },
        watermarkAlpha = .12f,
        activeButtonMinHeight = 40.dp,
    )
}

@Composable
internal fun <T : Enum<T>> CloudServiceCards(
    providers: List<T>,
    current: T?,
    status: (T) -> Int,
    title: (T) -> Int,
    activeTitle: (T) -> Int = title,
    activeDescription: (T) -> Int? = { null },
    activeContent: (@Composable (T) -> Unit)? = null,
    logo: @Composable (T) -> Unit,
    busy: Boolean,
    canSelect: Boolean,
    activeIcon: SayInIcon?,
    activeTag: String,
    tagPrefix: String,
    onOpen: (T) -> Unit,
    onSelect: (T) -> Unit,
    watermark: (T) -> ImageVector? = { null },
    watermarkAlpha: Float = DefaultProviderWatermarkAlpha,
    activeButtonMinHeight: Dp = 48.dp,
    canConfigure: (T) -> Boolean = { true },
    isAvailable: (T) -> Boolean = { status(it) == R.string.settings_engine_cloud_configured_short },
    canOpenDetails: (T) -> Boolean = canConfigure,
) {
    if (current != null) {
        val providerContent: (@Composable () -> Unit)? = activeContent?.let { callback -> { callback(current) } }
        val editAction: (@Composable () -> Unit)? = if (providerContent != null && canOpenDetails(current)) {
            {
                ActiveCardDetailsButton(
                    enabled = !busy,
                    onOpen = { onOpen(current) },
                    tag = "$tagPrefix-provider-${current.name}",
                    label = R.string.speak_edit,
                )
            }
        } else null
        val description = activeDescription?.invoke(current)?.let { stringResource(it) }
        ActiveEngineCard(
            stringResource(activeTitle(current)), activeIcon, Modifier.testTag(activeTag),
            watermark(current), watermarkAlpha,
            description = description,
            action = editAction,
        ) {
            if (providerContent != null) {
                providerContent()
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val summary = if (canConfigure(current)) {
                        stringResource(R.string.settings_cloud_provider_summary,
                            stringResource(R.string.settings_engine_cloud_configured_short),
                            stringResource(R.string.settings_cloud_credentials_note))
                    } else {
                        stringResource(status(current))
                    }
                    Text(summary,
                        Modifier.weight(1f), fontSize = 12.sp, lineHeight = 17.sp, color = Color.White)
                    if (canOpenDetails(current)) {
                        Button(
                            onClick = { onOpen(current) },
                            modifier = Modifier.testTag("$tagPrefix-provider-${current.name}"),
                            minHeight = activeButtonMinHeight,
                            enabled = !busy,
                            cornerRadius = 24.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(color = Color.White.copy(alpha = .18f), contentColor = Color.White),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(if (canConfigure(current)) R.string.speak_edit else R.string.settings_cloud_service_details),
                                    fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold,
                                )
                                Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp), tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
    val others = providers.filter { it != current }
    if (others.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RecognitionSectionLabel(if (current == null) R.string.settings_cloud_service else R.string.recognition_other_services)
        RecognitionGroup {
            others.forEachIndexed { index, provider ->
                if (index > 0) RecognitionDivider(start = 62)
                val providerStatus = status(provider)
                BasicComponent(
                    title = stringResource(title(provider)),
                    summary = stringResource(providerStatus),
                    enabled = !busy,
                    startAction = { logo(provider) },
                    onClick = when {
                        canOpenDetails(provider) -> ({ onOpen(provider) })
                        canSelect && isAvailable(provider) -> ({ onSelect(provider) })
                        else -> null
                    },
                    modifier = Modifier.testTag("$tagPrefix-provider-${provider.name}"),
                    endActions = {
                        if (isAvailable(provider)) {
                            RecognitionUseButton(Modifier.testTag("$tagPrefix-use-${provider.name}"), canSelect && !busy) {
                                onSelect(provider)
                            }
                        } else {
                            Text(stringResource(R.string.recognition_configure), fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary)
                            RecognitionChevron()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun CloudProviderInfo(provider: CloudProvider) {
    val priceText = if (provider == CloudProvider.Qwen) {
        stringResource(R.string.cloud_card_price_qwen_hour)
    } else {
        cloudPriceText(provider)
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ActiveEngineBadge(stringResource(cloudModelBadgeRes(provider)))
        ActiveEngineBadge(priceText)
    }
}

@Composable
private fun ActiveCardDetailsButton(
    enabled: Boolean,
    onOpen: () -> Unit,
    tag: String,
    label: Int,
) {
    Button(
        onClick = onOpen,
        modifier = Modifier.testTag(tag).widthIn(min = 48.dp),
        minHeight = 48.dp,
        enabled = enabled,
        cornerRadius = 0.dp,
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = Color.White),
    ) {
        Icon(
            SayInIcon.ChevronRight.vector,
            stringResource(label),
            Modifier.size(20.dp),
            tint = Color.White,
        )
    }
}

@Composable
private fun cloudPriceText(provider: CloudProvider): String {
    val price = remember(provider) { CloudPrice.forProvider(provider) }
    return when (val rate = price.rate) {
        is CloudRate.Hourly -> stringResource(
            R.string.cloud_card_price_hour,
            trimYuan(BigDecimal.valueOf(rate.micros, 6)),
        )
        is CloudRate.Tokens -> stringResource(
            R.string.cloud_card_price_token,
            trimYuan(rate.inputYuanPerMillion),
        )
    }
}

private fun cloudModelBadgeRes(provider: CloudProvider) = when (provider) {
    CloudProvider.Doubao -> R.string.cloud_model_doubao
    CloudProvider.Qwen -> R.string.cloud_model_qwen
    CloudProvider.Tencent -> R.string.cloud_model_tencent
    CloudProvider.DeepSeek -> R.string.cloud_model_deepseek
}

private fun CloudProvider.descriptionRes() = when (this) {
    CloudProvider.Doubao -> R.string.cloud_doubao_description
    CloudProvider.Qwen -> R.string.cloud_qwen_description
    CloudProvider.Tencent -> R.string.cloud_tencent_description
    CloudProvider.DeepSeek -> R.string.cloud_deepseek_description
}

private fun trimYuan(value: BigDecimal): String = value.stripTrailingZeros().toPlainString()

@Composable
private fun RecognitionBehavior(session: SpeakSession, state: CloudSettingsState, openHotwords: () -> Unit) {
    RecognitionGroup {
        BasicComponent(
            title = stringResource(R.string.settings_hotwords),
            startAction = startIcon(SayInIcon.Input),
            endActions = {
                Text(stringResource(R.string.settings_hotwords_count_only, state.profiles.hotwords.size),
                    fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                RecognitionChevron()
            },
            enabled = !state.busy,
            onClick = openHotwords,
        )
        RecognitionDivider()
        SwitchPreference(
            title = stringResource(R.string.settings_continuous_dictation),
            summary = stringResource(R.string.settings_local_continuous_dictation_summary),
            checked = session.continuousDictation,
            enabled = !session.busy,
            modifier = Modifier.testTag("settings-continuous-dictation"),
            onCheckedChange = session::changeContinuousDictation,
        )
        RecognitionDivider()
        WindowDropdownPreference(
            title = stringResource(R.string.settings_local_silence_end),
            summary = stringResource(R.string.settings_local_silence_end_summary),
            items = listOf(
                stringResource(R.string.settings_local_silence_2s),
                stringResource(R.string.settings_local_silence_25s),
                stringResource(R.string.settings_local_silence_3s),
            ),
            selectedIndex = LocalSilence.options.indexOf(session.localSilenceMillis),
            enabled = !session.busy && !session.continuousDictation,
            onSelectedIndexChange = { session.changeLocalSilenceMillis(LocalSilence.options[it]) },
        )
    }
}

@Composable
private fun ActiveLocalModelCard(model: LocalModel, recommended: Boolean, openDetails: ((LocalModel) -> Unit)?) {
    val icon = SayInIcon.Waveform.takeIf { model.category == ModelCategory.Recognition }
    val watermark = when (model.id) {
        "hy-mt3-1.8b-q4" -> KitIcons.Lobe.Hunyuan
        "index-translate-2b-q4" -> KitIcons.Lobe.Bilibiliindex
        else -> null
    }
    ActiveEngineCard(model.name, icon, Modifier.testTag("local-model-card-${model.id}"), watermark,
        description = stringResource(model.description),
        action = openDetails?.let { open ->
            {
                ActiveCardDetailsButton(true, { open(model) }, "local-model-details-${model.id}",
                    R.string.local_model_details)
            }
        },
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (recommended) ActiveEngineBadge(stringResource(R.string.local_model_recommended), emphasized = true)
            ActiveEngineBadge(stringResource(model.mode))
            ActiveEngineBadge(modelMetadata(model))
        }
    }
}

@Composable
internal fun ActiveEngineCard(
    title: String,
    icon: SayInIcon?,
    modifier: Modifier,
    watermark: ImageVector? = null,
    watermarkAlpha: Float = DefaultProviderWatermarkAlpha,
    topColor: Color = ActiveProviderTop,
    description: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Card(
        modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        colors = CardDefaults.defaultColors(color = topColor, contentColor = Color.White),
        insideMargin = PaddingValues(0.dp),
    ) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))) {
            watermark?.let { ProviderWatermark(it, watermarkAlpha) }
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.background(Color.White.copy(alpha = .18f), CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(YuePalette.SuccessContainerLight, CircleShape))
                        Text(stringResource(R.string.local_model_selected), fontSize = 12.sp,
                            fontWeight = FontWeight.Bold, color = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    if (icon != null) {
                        Icon(icon.vector, null, Modifier.size(width = 64.dp, height = 30.dp),
                            tint = Color.White.copy(alpha = .40f))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(title, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (description != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        description,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = Color.White.copy(alpha = .85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (content != null) {
                    Spacer(Modifier.height(10.dp))
                    Column(
                        Modifier.fillMaxWidth().then(
                            if (action != null) Modifier.padding(end = 44.dp) else Modifier,
                        ),
                        content = content,
                    )
                }
            }
            if (action != null) {
                Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 5.dp, end = 8.dp)) { action() }
            }
        }
    }
}

@Composable
private fun ActiveEngineBadge(label: String, emphasized: Boolean = false) {
    Text(
        label, Modifier.background(if (emphasized) Color.White else Color.White.copy(alpha = .18f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        fontSize = 12.sp, fontWeight = FontWeight.Medium,
        color = if (emphasized) lerp(MiuixTheme.colorScheme.primary, Color.Black, .22f) else Color.White,
    )
}

@Composable
private fun RecognitionGroup(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
        Column(content = content)
    }
}

@Composable
private fun RecognitionDivider(start: Int = 16) {
    HorizontalDivider(Modifier.padding(start = start.dp, end = 16.dp))
}

@Composable
internal fun RecognitionSectionLabel(label: Int) {
    Text(stringResource(label), Modifier.padding(start = 8.dp, top = 4.dp), fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurfaceSecondary)
}

@Composable
internal fun RecognitionNote(icon: SayInIcon, text: String, color: Color = MiuixTheme.colorScheme.onSurfaceSecondary) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top) {
        Icon(icon.vector, null, Modifier.size(15.dp), tint = color)
        Text(text, fontSize = 12.sp, lineHeight = 17.sp, color = color)
    }
}

@Composable
private fun RecognitionListIcon(icon: SayInIcon, accent: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Box(Modifier.size(36.dp).background(if (accent) colors.primary.copy(alpha = .12f)
        else colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon.vector, null, Modifier.size(19.dp), tint = if (accent) colors.primary else colors.onSurfaceSecondary)
    }
}

@Composable
private fun RecognitionChevron() {
    Spacer(Modifier.width(6.dp))
    Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
}

@Composable
private fun RecognitionUseButton(modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val ink = if (enabled) colors.primary else colors.onSurfaceSecondary
    Button(
        onClick = onClick,
        modifier = modifier,
        minHeight = 48.dp,
        cornerRadius = 24.dp,
        insideMargin = PaddingValues(0.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = ink),
    ) {
        Box(
            Modifier.border(1.dp, ink, CircleShape).heightIn(min = 34.dp)
                .padding(horizontal = 18.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.cloud_provider_use), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ink)
        }
    }
}
