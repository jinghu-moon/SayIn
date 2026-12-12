package seeyuer.sayin.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import com.iconkit.core.KitIcons
import com.iconkit.lobe.AzureColor
import com.iconkit.lobe.Bilibiliindex
import com.iconkit.lobe.GoogleColor
import com.iconkit.lobe.Lobe
import com.iconkit.lobe.QwenColor
import com.iconkit.lobe.TencentcloudColor
import kotlin.math.roundToInt
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.polish.PolishConfigState
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.translation.TranslationApiCredentials
import seeyuer.sayin.translation.TranslationEnd
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.plainTextButtonColors
import seeyuer.sayin.ui.translationEndText
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun CloudTranslationProvider.titleRes() = when (this) {
    CloudTranslationProvider.Qwen -> R.string.settings_translation_cloud_provider
    CloudTranslationProvider.Tencent -> R.string.settings_translation_tencent
    CloudTranslationProvider.Bilibili -> R.string.settings_translation_bilibili
    CloudTranslationProvider.Azure -> R.string.settings_translation_azure
    CloudTranslationProvider.Google -> R.string.settings_translation_google
}

internal fun CloudTranslationProvider.detailTitleRes() = when (this) {
    CloudTranslationProvider.Qwen -> R.string.settings_translation_qwen_detail
    CloudTranslationProvider.Tencent -> R.string.settings_translation_tencent_detail
    CloudTranslationProvider.Bilibili -> R.string.settings_translation_bilibili_detail
    CloudTranslationProvider.Azure, CloudTranslationProvider.Google -> titleRes()
}

private val CloudTranslationProvider.logo: ImageVector
    get() = when (this) {
        CloudTranslationProvider.Qwen -> KitIcons.Lobe.QwenColor
        CloudTranslationProvider.Tencent -> KitIcons.Lobe.TencentcloudColor
        CloudTranslationProvider.Bilibili -> KitIcons.Lobe.Bilibiliindex
        CloudTranslationProvider.Azure -> KitIcons.Lobe.AzureColor
        CloudTranslationProvider.Google -> KitIcons.Lobe.GoogleColor
    }

@Composable
internal fun CloudTranslationSettingsContent(session: SpeakSession, openService: (CloudTranslationProvider) -> Unit) {
    val manager = session.polish
    val active = session.cloudTranslationProvider.takeIf(session::translationServiceReady)
    val available = CloudTranslationProvider.entries.associateWith { provider ->
        session.translationAccountFor(provider) ?: session.translationAccounts(provider).singleOrNull()
    }
    RecognitionNote(SayInIcon.Upload, stringResource(R.string.settings_translation_cloud_upload))
    CloudServiceCards(
        providers = CloudTranslationProvider.entries,
        current = active,
        status = { provider ->
            val api = session.translationApiSettingsFor(provider)
            when {
                !provider.requiresCredentials -> R.string.settings_translation_cloud_no_key
                api != null -> when {
                    api.readFailed -> R.string.settings_engine_cloud_read_error
                    api.busy -> R.string.cloud_loading
                    api.credentials != null -> R.string.settings_engine_cloud_configured_short
                    else -> R.string.settings_engine_cloud_missing_short
                }
                manager.state == PolishConfigState.Corrupt -> R.string.settings_engine_cloud_read_error
                manager.saving -> R.string.cloud_loading
                available[provider] != null -> R.string.settings_engine_cloud_configured_short
                else -> R.string.settings_engine_cloud_missing_short
            }
        },
        title = { it.titleRes() },
        logo = { provider ->
            ProviderLogo(provider.logo, Modifier.size(36.dp),
                tint = MiuixTheme.colorScheme.primary.takeIf { provider == CloudTranslationProvider.Bilibili })
        },
        busy = manager.saving,
        canSelect = session.canChangeModels,
        activeIcon = null,
        activeTag = "translation-current-cloud",
        tagPrefix = "translation-cloud",
        onOpen = openService,
        onSelect = { provider ->
            available[provider]?.let {
                session.selectTranslationAccount(provider, it.id)
            }
            session.selectCloudTranslationProvider(provider)
        },
        watermark = { it.logo },
        canConfigure = { it.requiresCredentials },
        canOpenDetails = { true },
        isAvailable = { provider ->
            when {
                provider.usesDedicatedKey -> session.translationServiceReady(provider)
                !provider.requiresCredentials -> true
                else -> manager.state != PolishConfigState.Corrupt && !manager.saving && available[provider] != null
            }
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RecognitionSectionLabel(R.string.local_model_direction)
        LocalTranslationDirectionPicker(session, cloud = true)
    }
}

internal class TranslationApiEditor(
    val provider: CloudTranslationProvider,
    private val original: TranslationApiCredentials?,
) {
    var key by mutableStateOf(original?.key.orEmpty())
    var region by mutableStateOf(original?.region.orEmpty())
    var error by mutableStateOf<Int?>(null)
    val dirty get() = key != original?.key.orEmpty() || region != original?.region.orEmpty()

    fun save(session: SpeakSession) {
        val credentials = TranslationApiCredentials.create(provider, key, region)
        if (credentials == null) {
            error = if (provider == CloudTranslationProvider.Azure) R.string.settings_translation_azure_invalid
                else R.string.settings_translation_google_invalid
            return
        }
        session.saveTranslationApiCredentials(provider, credentials, ::onSaved)
    }

    fun onSaved(success: Boolean) {
        error = if (success) null else R.string.polish_save_failed
    }
}

@Composable
internal fun TranslationApiServiceFields(
    session: SpeakSession,
    editor: TranslationApiEditor,
) {
    val settings = checkNotNull(session.translationApiSettingsFor(editor.provider))
    val showsRegion = editor.provider == CloudTranslationProvider.Azure
    val canEdit = session.canChangeModels && !settings.busy && !settings.readFailed
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TranslationCredentialField(
            label = stringResource(R.string.polish_key),
            value = editor.key,
            onValueChange = {
                if (it.length <= 256) {
                    editor.key = it
                    editor.error = null
                }
            },
            modifier = Modifier.testTag("translation-cloud-key"),
            enabled = canEdit,
            keyboardType = KeyboardType.Password,
        )
        if (showsRegion) TranslationCredentialField(
            label = stringResource(R.string.settings_translation_azure_region),
            value = editor.region,
            onValueChange = {
                if (it.length <= 64) {
                    editor.region = it
                    editor.error = null
                }
            },
            modifier = Modifier.testTag("translation-azure-region"),
            enabled = canEdit,
        )
        RecognitionNote(SayInIcon.InfoCircle, stringResource(
            if (showsRegion) R.string.settings_translation_azure_region_note else R.string.settings_translation_google_key_note,
        ))
        if (settings.readFailed) {
            RecognitionNote(SayInIcon.InfoCircle, stringResource(R.string.settings_engine_cloud_read_error), warningColor())
        }
        editor.error?.let {
            RecognitionNote(SayInIcon.InfoCircle, stringResource(it), warningColor())
        }
        if (settings.credentials != null || settings.readFailed) {
            TextButton(
                stringResource(R.string.settings_translation_remove_key),
                onClick = { session.saveTranslationApiCredentials(editor.provider, null, editor::onSaved) },
                enabled = session.canChangeModels && !settings.busy && !editor.dirty,
                minHeight = 40.dp,
                colors = plainTextButtonColors(),
            )
        }
    }
}

@Composable
internal fun CloudTranslationServiceFields(
    session: SpeakSession,
    provider: CloudTranslationProvider,
    editor: PolishEditorState,
    selectedAccountId: String?,
    onSelectAccount: (String?) -> Unit,
) {
    val manager = session.polish
    val accounts = session.translationAccounts(provider)
    val canEdit = session.canChangeModels && !manager.saving
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (accounts.isNotEmpty()) {
            SettingsCard {
                WindowDropdownPreference(
                    title = stringResource(R.string.settings_translation_cloud_account),
                    items = listOf(stringResource(R.string.settings_translation_cloud_account_none)) +
                        accounts.map { it.name.ifBlank { it.model } },
                    selectedIndex = accounts.indexOfFirst { it.id == selectedAccountId } + 1,
                    enabled = canEdit,
                    onSelectedIndexChange = { onSelectAccount(accounts.getOrNull(it - 1)?.id) },
                )
            }
        }
        TranslationCredentialField(
            label = stringResource(R.string.polish_base_url),
            value = editor.baseUrl,
            onValueChange = { if (it.length <= 300) editor.updateBaseUrl(it) },
            modifier = Modifier.testTag("translation-cloud-url"),
            enabled = canEdit,
            keyboardType = KeyboardType.Uri,
        )
        TranslationCredentialField(
            label = stringResource(R.string.polish_key),
            value = editor.key,
            onValueChange = {
                if (it.length <= 8192) {
                    editor.key = it
                    editor.localError = null
                }
            },
            modifier = Modifier.testTag("translation-cloud-key"),
            enabled = canEdit,
            keyboardType = KeyboardType.Password,
        )
        if (manager.state == PolishConfigState.Corrupt) {
            RecognitionNote(SayInIcon.InfoCircle, stringResource(R.string.polish_config_corrupt), warningColor())
        }
        editor.localError?.let {
            RecognitionNote(SayInIcon.InfoCircle, stringResource(it), warningColor())
        }
    }
}

@Composable
internal fun TranslationServiceDetails(
    session: SpeakSession,
    provider: CloudTranslationProvider,
    account: PolishConfig?,
    baseUrl: String?,
    dirty: Boolean,
    modifier: Modifier,
    scroll: ScrollState,
    fields: @Composable () -> Unit,
) {
    val api = session.translationApiSettingsFor(provider)
    val credentials = api?.credentials
    val configured = when {
        api != null -> !api.busy && credentials != null
        else -> provider.endpoint(account) != null
    }
    val ready = configured && !dirty && !session.polish.saving
    var verifying by remember(provider, account, credentials, ready) { mutableStateOf(false) }
    var result by remember(provider, account, credentials, ready) { mutableStateOf<TranslationEnd?>(null) }
    LaunchedEffect(provider, account, credentials, ready, verifying) {
        if (verifying && ready) {
            result = session.verifyTranslationService(provider, account)
            verifying = false
        }
    }
    Column(
        modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TranslationPricingCard(provider, baseUrl)
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(if (provider.requiresCredentials) R.string.settings_translation_credentials else R.string.settings_cloud_service_details),
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                )
                if (provider.requiresCredentials) fields()
                else Text(stringResource(R.string.settings_translation_cloud_no_key),
                    fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                TranslationCredentialNotes(provider.requiresCredentials)
            }
        }
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            Column {
                BasicComponent(
                    title = stringResource(R.string.settings_verify_title),
                    summary = stringResource(
                        if (provider.requiresCredentials) R.string.settings_translation_verify_note
                        else R.string.settings_translation_verify_public_note,
                    ),
                    endActions = {
                        TextButton(
                            stringResource(R.string.settings_verify_action),
                            onClick = {
                                result = null
                                verifying = true
                            },
                            enabled = ready && !verifying && session.canChangeModels,
                            minHeight = 40.dp,
                            colors = plainTextButtonColors(),
                            modifier = Modifier.testTag("translation-cloud-verify"),
                        )
                    },
                )
                val status = when {
                    verifying -> R.string.cloud_testing
                    dirty -> R.string.settings_translation_verify_save
                    result == TranslationEnd.Complete -> R.string.settings_translation_verify_success
                    result == TranslationEnd.Timeout -> R.string.cloud_test_error_timeout
                    result == TranslationEnd.CloudService -> R.string.settings_translation_verify_service_error
                    result == TranslationEnd.Error -> R.string.cloud_test_error_protocol
                    else -> result?.let(::translationEndText)
                }
                status?.let {
                    val color = when {
                        result == TranslationEnd.Complete -> MiuixTheme.colorScheme.primary
                        result != null -> warningColor()
                        else -> MiuixTheme.colorScheme.onSurfaceSecondary
                    }
                    Text(stringResource(it), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        fontSize = 13.sp, color = color)
                }
            }
        }
    }
}

@Composable
private fun TranslationPricingCard(provider: CloudTranslationProvider, baseUrl: String?) {
    val uri = LocalUriHandler.current
    val (pricing, link) = when (provider) {
        CloudTranslationProvider.Qwen -> {
            val host = baseUrl?.trim()?.toHttpUrlOrNull()?.host
            val rate = when {
                host == "dashscope.aliyuncs.com" || host?.endsWith(".cn-beijing.maas.aliyuncs.com") == true ->
                    R.string.settings_translation_price_qwen_beijing
                host == "dashscope-intl.aliyuncs.com" || host?.endsWith(".ap-southeast-1.maas.aliyuncs.com") == true ->
                    R.string.settings_translation_price_qwen_singapore
                else -> R.string.settings_translation_price_qwen_region
            }
            rate to "https://help.aliyun.com/zh/model-studio/model-pricing#d4d9ec4242oj7"
        }
        CloudTranslationProvider.Tencent -> {
            val host = baseUrl?.trim()?.toHttpUrlOrNull()?.host
            val rate = if (host == "tokenhub.tencentmaas.com" || host == "tokenhub.tencentmaas.cn") {
                R.string.settings_translation_price_tencent
            } else R.string.settings_translation_price_qwen_region
            rate to "https://cloud.tencent.com/document/product/1823/130055/"
        }
        CloudTranslationProvider.Bilibili -> R.string.settings_translation_price_bilibili to "https://index-translate.bilibili.com/"
        CloudTranslationProvider.Azure -> R.string.settings_translation_price_azure to "https://azure.microsoft.com/pricing/details/translator/"
        CloudTranslationProvider.Google -> R.string.settings_translation_price_google to "https://cloud.google.com/translate/pricing"
    }
    Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.settings_translation_pricing),
                fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                when (provider) {
                    CloudTranslationProvider.Qwen -> "Qwen-MT Flash"
                    CloudTranslationProvider.Tencent -> "Hy-MT3 Lite"
                    CloudTranslationProvider.Bilibili -> provider.model
                    CloudTranslationProvider.Azure -> stringResource(R.string.settings_translation_azure_plan)
                    CloudTranslationProvider.Google -> stringResource(R.string.settings_translation_google_plan)
                },
                fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
            )
            Text(stringResource(pricing), fontSize = 15.sp, lineHeight = 21.sp)
            TextButton(
                stringResource(if (provider.requiresCredentials) R.string.cloud_cost_official else R.string.settings_translation_official_project),
                onClick = { uri.openUri(link) },
                minHeight = 40.dp,
                colors = plainTextButtonColors(),
            )
        }
    }
}

@Composable
internal fun TranslationCredentialField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
    revealPassword: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val position by animateFloatAsState(
        targetValue = if (focused || value.isNotEmpty()) 1f else 0f,
        animationSpec = tween(150),
    )
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val radius = 12.dp
    val idleOutline = if (enabled) colors.onSurfaceSecondary.copy(alpha = .8f) else colors.outline
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { contentDescription = label }
                .squircleBorder(width = if (focused) 0.dp else 1.dp, color = idleOutline, cornerRadius = radius),
            insideMargin = DpSize(14.dp, 14.dp),
            colors = TextFieldDefaults.textFieldColors(backgroundColor = Color.Transparent),
            cornerRadius = radius,
            textStyle = MiuixTheme.textStyles.main.copy(fontSize = 15.sp),
            interactionSource = interaction,
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
            visualTransformation = if (keyboardType == KeyboardType.Password && !revealPassword) {
                PasswordVisualTransformation()
            } else VisualTransformation.None,
        )
        Text(
            label,
            Modifier
                .clearAndSetSemantics { }
                .graphicsLayer {
                    val scale = 1f - .2f * position
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (isLtr) 0f else 1f, .5f)
                }
                .background(colors.surface)
                .padding(horizontal = 4.dp),
            fontSize = 15.sp,
            color = if (focused) colors.primary else colors.onSurfaceSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }) { measurables, constraints ->
        val labelInset = 10.dp.roundToPx()
        val caption = measurables[1].measure(
            constraints.offset(horizontal = -2 * labelInset).copy(minWidth = 0, minHeight = 0),
        )
        val topSpace = caption.height / 2
        val field = measurables[0].measure(constraints.offset(vertical = -topSpace))
        layout(field.width, field.height + topSpace) {
            field.placeRelative(0, topSpace)
            caption.placeRelative(labelInset, (field.height * (1f - position) / 2f).roundToInt())
        }
    }
}

@Composable
private fun TranslationCredentialNotes(showStorageNote: Boolean) {
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RecognitionNote(SayInIcon.Upload, stringResource(
            if (showStorageNote) R.string.settings_translation_cloud_upload
            else R.string.settings_translation_public_upload,
        ))
        if (showStorageNote) RecognitionNote(SayInIcon.Shield, stringResource(R.string.settings_cloud_credentials_note))
    }
}
