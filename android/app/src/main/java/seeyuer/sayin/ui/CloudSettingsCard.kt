package seeyuer.sayin.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.asr.*
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

internal class CloudEditorState(profiles: CloudProfiles, val provider: CloudProvider) {
    var auth by mutableStateOf(DoubaoAuth.AppKey)
    var appKey by mutableStateOf("")
    var appId by mutableStateOf("")
    var token by mutableStateOf("")
    var qwenKey by mutableStateOf("")
    var workspaceId by mutableStateOf("")
    var deepSeekKey by mutableStateOf("")
    var tencentAppId by mutableStateOf("")
    var tencentSecretId by mutableStateOf("")
    var tencentSecretKey by mutableStateOf("")
    var reveal by mutableStateOf(false)
    private var base = profiles

    init { reset(profiles) }

    val dirty: Boolean get() = when (provider) {
        CloudProvider.Doubao -> {
            val saved = base.doubao
            auth != (saved?.auth ?: DoubaoAuth.AppKey) || appKey != saved?.appKey.orEmpty() ||
                appId != saved?.appId.orEmpty() || token != saved?.accessToken.orEmpty()
        }
        CloudProvider.Qwen -> qwenKey != base.qwen?.apiKey.orEmpty() || workspaceId != base.qwen?.workspaceId.orEmpty()
        CloudProvider.DeepSeek -> deepSeekKey != base.deepSeekKeyForEditing()
        CloudProvider.Tencent -> tencentAppId != base.tencent?.appId.orEmpty() ||
            tencentSecretId != base.tencent?.secretId.orEmpty() || tencentSecretKey != base.tencent?.secretKey.orEmpty()
    }
    val filled: Boolean get() = when (provider) {
        CloudProvider.Doubao -> if (auth == DoubaoAuth.AppKey) appKey.isNotBlank() else appId.isNotBlank() && token.isNotBlank()
        CloudProvider.Qwen -> qwenKey.isNotBlank() && workspaceId.isNotBlank()
        CloudProvider.DeepSeek -> deepSeekKey.isNotBlank()
        CloudProvider.Tencent ->
            tencentAppId.isNotBlank() && tencentSecretId.isNotBlank() && tencentSecretKey.isNotBlank()
    }

    fun reset(profiles: CloudProfiles) {
        base = profiles
        auth = profiles.doubao?.auth ?: DoubaoAuth.AppKey
        appKey = profiles.doubao?.appKey.orEmpty()
        appId = profiles.doubao?.appId.orEmpty()
        token = profiles.doubao?.accessToken.orEmpty()
        qwenKey = profiles.qwen?.apiKey.orEmpty()
        deepSeekKey = profiles.deepSeekKeyForEditing()
        workspaceId = profiles.qwen?.workspaceId.orEmpty()
        tencentAppId = profiles.tencent?.appId.orEmpty()
        tencentSecretId = profiles.tencent?.secretId.orEmpty()
        tencentSecretKey = profiles.tencent?.secretKey.orEmpty()
        reveal = false
    }

    private fun CloudProfiles.deepSeekKeyForEditing() =
        deepSeek?.apiKey.orEmpty().takeUnless { deepSeekUsesPolishKey }.orEmpty()

    fun save(settings: CloudSettings) = settings.saveCredentials(provider) {
        when (provider) {
            CloudProvider.Doubao -> when (auth) {
                DoubaoAuth.AppKey -> DoubaoCredentials(auth, appKey.trim(), "", "")
                DoubaoAuth.AppIdToken -> DoubaoCredentials(auth, "", appId.trim(), token.trim())
            }
            CloudProvider.Qwen -> QwenCredentials(qwenKey.trim(), workspaceId.trim())
            CloudProvider.DeepSeek -> DeepSeekCredentials(deepSeekKey.trim())
            CloudProvider.Tencent ->
                TencentCredentials(tencentAppId.trim(), tencentSecretId.trim(), tencentSecretKey.trim())
        }
    }
}

internal fun CloudProvider.titleRes() = when (this) {
    CloudProvider.Doubao -> R.string.settings_cloud_service_name
    CloudProvider.Qwen -> R.string.cloud_qwen
    CloudProvider.Tencent -> R.string.cloud_tencent
    CloudProvider.DeepSeek -> R.string.cloud_deepseek
}

internal fun CloudProvider.activeTitleRes() = when (this) {
    CloudProvider.Doubao -> R.string.cloud_doubao_active
    CloudProvider.Qwen -> R.string.cloud_qwen_active
    else -> titleRes()
}

internal fun CloudProvider.shortTitleRes() = when (this) {
    CloudProvider.Doubao -> R.string.settings_cloud_provider_doubao
    CloudProvider.Qwen -> R.string.cloud_qwen
    CloudProvider.Tencent -> R.string.cloud_tencent_short
    CloudProvider.DeepSeek -> R.string.polish_provider_deepseek
}

@Composable
internal fun CloudSettingsCard(
    editor: CloudEditorState,
    settings: CloudSettings,
    state: CloudSettingsState,
    onOpenHotwords: (() -> Unit)? = null,
    hotwordCount: Int = 0,
) {
    val provider = editor.provider
    val config = state.configFor(provider)
    var confirmClear by remember { mutableStateOf(false) }
    val transformation = if (editor.reveal) androidx.compose.ui.text.input.VisualTransformation.None
        else PasswordVisualTransformation()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        key(provider) { CloudCostCard(provider, settings.costs) }
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(SayInIcon.Cloud.vector, null, Modifier.size(14.dp), tint = MiuixTheme.colorScheme.primary)
                    Spacer(Modifier.width(7.dp))
                    Text(stringResource(if (provider == CloudProvider.DeepSeek) R.string.cloud_deepseek_upload
                        else R.string.settings_cloud_upload_note), fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary, lineHeight = 17.sp)
                }
                Row(verticalAlignment = Alignment.Top) {
                    Icon(SayInIcon.Shield.vector, null, Modifier.size(14.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
                    Spacer(Modifier.width(7.dp))
                    Text(stringResource(R.string.settings_cloud_credentials_note), fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary, lineHeight = 17.sp)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column {
                if (provider == CloudProvider.Tencent) {
                    Text(TencentRecognition.MODEL, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    Spacer(Modifier.height(10.dp))
                    TextField(editor.tencentAppId, { if (it.length <= 20) editor.tencentAppId = it },
                        Modifier.fillMaxWidth().testTag("cloud-tencent-app-id"),
                        label = stringResource(R.string.cloud_tencent_app_id), singleLine = true, enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false))
                    Spacer(Modifier.height(10.dp))
                    TextField(editor.tencentSecretId, { if (it.length <= 128) editor.tencentSecretId = it },
                        Modifier.fillMaxWidth().testTag("cloud-tencent-secret-id"),
                        label = stringResource(R.string.cloud_tencent_secret_id), singleLine = true, enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        visualTransformation = transformation)
                    Spacer(Modifier.height(10.dp))
                    SecretField(editor.tencentSecretKey, { if (it.length <= 128) editor.tencentSecretKey = it },
                        editor, !state.busy, R.string.cloud_tencent_secret_key, "cloud-tencent-secret-key")
                } else if (provider == CloudProvider.Qwen) {
                    Text(QwenRecognition.MODEL, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    Spacer(Modifier.height(10.dp))
                    TextField(editor.workspaceId, { if (it.length <= 63) editor.workspaceId = it },
                        Modifier.fillMaxWidth().testTag("cloud-qwen-workspace"),
                        label = stringResource(R.string.cloud_qwen_workspace), singleLine = true, enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                    Spacer(Modifier.height(10.dp))
                    SecretField(editor.qwenKey, { editor.qwenKey = it }, editor, !state.busy,
                        R.string.cloud_qwen_api_key, "cloud-qwen-key")
                } else if (provider == CloudProvider.DeepSeek) {
                    if (state.profiles.deepSeekUsesPolishKey) {
                        Text(stringResource(R.string.cloud_deepseek_shared), fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary)
                        Spacer(Modifier.height(10.dp))
                    }
                    SecretField(editor.deepSeekKey, { editor.deepSeekKey = it }, editor, !state.busy,
                        if (state.profiles.deepSeekUsesPolishKey) R.string.cloud_deepseek_separate_key else R.string.cloud_deepseek_key,
                        "cloud-deepseek-key")
                    if (!state.profiles.deepSeekUsesPolishKey) state.deepSeekPolishAccount?.let { account ->
                        TextButton(
                            stringResource(R.string.cloud_deepseek_use_polish_key, account.label),
                            onClick = { settings.useDeepSeekPolishAccount(account.id) },
                            enabled = !state.busy && !editor.dirty && state.issue != CloudIssue.Storage,
                            modifier = Modifier.testTag("cloud-deepseek-use-polish"),
                        )
                    }
                } else {
                    Text(stringResource(R.string.settings_cloud_auth_method), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurfaceSecondary)
                    Spacer(Modifier.height(8.dp))
                    TabRowWithContour(
                        tabs = listOf(stringResource(R.string.cloud_app_key), stringResource(R.string.settings_cloud_auth_token)),
                        selectedTabIndex = if (editor.auth == DoubaoAuth.AppKey) 0 else 1,
                        onTabSelected = {
                            if (!state.busy) {
                                editor.auth = if (it == 0) DoubaoAuth.AppKey else DoubaoAuth.AppIdToken
                                editor.appKey = ""; editor.appId = ""; editor.token = ""
                            }
                        },
                        colors = TabRowDefaults.tabRowColors(
                            backgroundColor = MiuixTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                            selectedBackgroundColor = MiuixTheme.colorScheme.surface,
                            selectedContentColor = MiuixTheme.colorScheme.primary,
                        ),
                        modifier = Modifier.fillMaxWidth().alpha(if (state.busy) .5f else 1f).testTag("cloud-auth-method"),
                    )
                    if (editor.auth == DoubaoAuth.AppKey) {
                        Spacer(Modifier.height(12.dp))
                        SecretField(editor.appKey, { editor.appKey = it }, editor, !state.busy,
                            R.string.cloud_app_key, "cloud-app-key")
                    } else {
                        Spacer(Modifier.height(12.dp))
                        TextField(editor.appId, { if (it.length <= 4096) editor.appId = it },
                            Modifier.fillMaxWidth().testTag("cloud-app-id"),
                            label = stringResource(R.string.cloud_app_id), singleLine = true, enabled = !state.busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            visualTransformation = transformation)
                        Spacer(Modifier.height(10.dp))
                        SecretField(editor.token, { editor.token = it }, editor, !state.busy,
                            R.string.cloud_token, "cloud-token")
                    }
                }
                val issue = state.issue.takeIf { it == CloudIssue.Storage || state.actionProvider == provider }
                val message = issue?.let { cloudIssueText(it, provider) } ?: when {
                    editor.dirty && !state.busy -> R.string.settings_cloud_dirty
                    state.status == CloudSettingsStatus.Loading -> R.string.cloud_loading
                    state.actionProvider != provider -> null
                    else -> when (state.status) {
                        CloudSettingsStatus.Loading -> R.string.cloud_loading
                        CloudSettingsStatus.Saving -> R.string.cloud_saving
                        CloudSettingsStatus.Clearing -> R.string.cloud_clearing
                        CloudSettingsStatus.Testing -> R.string.cloud_testing
                        CloudSettingsStatus.Tested -> R.string.cloud_tested
                        CloudSettingsStatus.Saved -> R.string.cloud_saved
                        CloudSettingsStatus.Ready -> null
                    }
                }
                message?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(it), fontSize = 11.5.sp,
                        color = if (issue != null) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceSecondary)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                title = stringResource(R.string.settings_verify_title),
                summary = stringResource(R.string.settings_verify_sub),
                endActions = {
                    TextButton(stringResource(R.string.settings_verify_action), onClick = { settings.test(provider) },
                        enabled = config != null && !state.busy && !editor.dirty && state.issue != CloudIssue.Storage, minHeight = 40.dp,
                        colors = plainTextButtonColors(), modifier = Modifier.testTag("cloud-test"))
                },
            )
        }

        if (onOpenHotwords != null) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    title = stringResource(R.string.settings_hotwords),
                    startAction = { Icon(SayInIcon.Input.vector, null, Modifier.size(24.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary) },
                    endActions = {
                        Text(
                            stringResource(R.string.settings_hotwords_count_only, hotwordCount),
                            fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(17.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceSecondary)
                    },
                    onClick = onOpenHotwords,
                )
            }
        }

        if (config != null || state.issue == CloudIssue.Storage) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    title = stringResource(R.string.cloud_clear),
                    startAction = { Icon(SayInIcon.Clear.vector, null, Modifier.size(22.dp), tint = MiuixTheme.colorScheme.error) },
                    titleColor = BasicComponentColors(color = MiuixTheme.colorScheme.error, disabledColor = MiuixTheme.colorScheme.error),
                    enabled = !state.busy,
                    onClick = { confirmClear = true },
                )
            }
        }
    }
    WindowDialog(
        title = stringResource(R.string.cloud_clear_confirm_title),
        summary = stringResource(when {
            state.issue == CloudIssue.Storage -> R.string.cloud_reset_all_summary
            provider == CloudProvider.DeepSeek && state.profiles.deepSeekUsesPolishKey -> R.string.cloud_deepseek_unlink
            else -> R.string.cloud_clear_confirm_message
        }),
        show = confirmClear,
        onDismissRequest = { confirmClear = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.asr_cancel), onClick = { confirmClear = false },
                modifier = Modifier.weight(1f).testTag("cloud-clear-cancel"))
            TextButton(stringResource(R.string.cloud_clear_confirm), onClick = {
                confirmClear = false; settings.clear(provider)
            }, modifier = Modifier.weight(1f).testTag("cloud-clear-confirm"))
        }
    }
}

@Composable
private fun SecretField(value: String, update: (String) -> Unit, editor: CloudEditorState, enabled: Boolean,
                        label: Int, tag: String) {
    val transformation = if (editor.reveal) androidx.compose.ui.text.input.VisualTransformation.None
        else PasswordVisualTransformation()
    TextField(value, { if (it.length <= 4096) update(it) }, Modifier.fillMaxWidth().testTag(tag),
        label = stringResource(label), singleLine = true, enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        visualTransformation = transformation,
        trailingIcon = {
            IconButton(onClick = { editor.reveal = !editor.reveal }, enabled = enabled,
                modifier = Modifier.size(48.dp).testTag("cloud-reveal")) {
                Icon(
                    (if (editor.reveal) SayInIcon.EyeOff else SayInIcon.Eye).vector,
                    stringResource(if (editor.reveal) R.string.cloud_hide_secret else R.string.cloud_show_secret),
                    Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
            }
        })
}

private fun cloudIssueText(issue: CloudIssue, provider: CloudProvider): Int = when (issue) {
    CloudIssue.Configuration -> R.string.cloud_error_configuration
    CloudIssue.Storage -> R.string.cloud_error_storage
    CloudIssue.Network -> R.string.cloud_test_error_network
    CloudIssue.Authentication -> R.string.cloud_error_authentication
    CloudIssue.AccessDenied -> when (provider) {
        CloudProvider.Doubao -> R.string.cloud_error_doubao_access_denied
        CloudProvider.Qwen -> R.string.cloud_error_qwen_access_denied
        CloudProvider.Tencent -> R.string.cloud_error_tencent_access_denied
        CloudProvider.DeepSeek -> R.string.cloud_error_deepseek_access_denied
    }
    CloudIssue.Quota -> R.string.cloud_error_quota
    CloudIssue.Timeout -> R.string.cloud_test_error_timeout
    CloudIssue.Protocol -> R.string.cloud_test_error_protocol
    CloudIssue.Service -> R.string.cloud_error_service
}
