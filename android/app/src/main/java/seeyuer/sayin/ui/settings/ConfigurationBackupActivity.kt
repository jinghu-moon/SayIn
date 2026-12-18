package seeyuer.sayin.ui.settings

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.text.DateFormat
import java.util.Date
import seeyuer.sayin.MainActivity
import seeyuer.sayin.R
import seeyuer.sayin.SayInApplication
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.DoubaoAuth
import seeyuer.sayin.config.*
import seeyuer.sayin.designsystem.Appearance
import seeyuer.sayin.designsystem.AppearanceMode
import seeyuer.sayin.designsystem.SayInTheme
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.ui.SpeakSendMode
import seeyuer.sayin.ui.localization.AppLanguage
import seeyuer.sayin.ui.plainTextButtonColors
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

class ConfigurationBackupActivity : AppCompatActivity() {
    private val transfer by viewModels<ConfigurationTransferViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        enableEdgeToEdge()
        setContent {
            val theme by Appearance.mode.collectAsStateWithLifecycle()
            val dark = when (theme) {
                AppearanceMode.DARK -> true
                AppearanceMode.LIGHT -> false
                AppearanceMode.SYSTEM -> isSystemInDarkTheme()
            }
            SayInTheme(dark) {
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                val app = application as SayInApplication
                BackupPages(transfer, app, ::finish) {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.OPEN_SETTINGS, SettingsRoute.Root.name)
                    })
                    finish()
                }
            }
        }
    }
}

@Composable
private fun BackupPages(
    transfer: ConfigurationTransferViewModel,
    app: SayInApplication,
    close: () -> Unit,
    openLanguageSettings: () -> Unit,
) {
    val state by transfer.configuration.collectAsStateWithLifecycle()
    val writeIssue by transfer.writeIssue.collectAsStateWithLifecycle()
    val ready = state is ConfigStoreState.Ready
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), transfer::openImport)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"), transfer::saveExport)
    val chooseImport = { transfer.chooseImport { open.launch(arrayOf("*/*")) } }
    val enabled = !transfer.busy && !transfer.choosingFile
    val step = transfer.step
    val back = {
        if (enabled) when (step) {
            ConfigurationTransferStep.Home -> close()
            ConfigurationTransferStep.Preview -> transfer.returnToImport()
            else -> transfer.show(ConfigurationTransferStep.Home)
        }
    }
    BackHandler(step != ConfigurationTransferStep.Home || !enabled, back)
    val title = when (step) {
        ConfigurationTransferStep.Home -> R.string.configuration_backup
        ConfigurationTransferStep.Export -> R.string.configuration_export
        ConfigurationTransferStep.Import -> R.string.configuration_import
        ConfigurationTransferStep.Preview -> R.string.configuration_preview
        ConfigurationTransferStep.Done -> R.string.configuration_result
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            SmallTopAppBar(
                title = stringResource(title),
                navigationIcon = {
                    IconButton(onClick = back, enabled = enabled, modifier = Modifier.size(48.dp)) {
                        Icon(SayInIcon.ArrowLeft.vector, stringResource(R.string.settings_back), Modifier.size(22.dp))
                    }
                },
            )
        },
    ) { padding ->
        key(step) {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp).testTag("configuration-${step.name.lowercase()}"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (step) {
                    ConfigurationTransferStep.Home -> {
                        ConfigurationRecovery(app.configuration, app.model.speaking, showBackupEntry = false)
                        SettingsCard {
                            ArrowPreference(stringResource(R.string.configuration_export), enabled = ready && enabled,
                                modifier = Modifier.testTag("configuration-export-entry"),
                                startAction = startIcon(SayInIcon.Upload), onClick = { transfer.show(ConfigurationTransferStep.Export) })
                            ArrowPreference(stringResource(R.string.configuration_import), enabled = enabled,
                                modifier = Modifier.testTag("configuration-import-entry"),
                                startAction = startIcon(SayInIcon.Download), onClick = { transfer.show(ConfigurationTransferStep.Import) })
                        }
                    }
                    ConfigurationTransferStep.Export -> {
                        SettingsCard {
                            SwitchPreference(title = stringResource(R.string.configuration_include_keys), checked = transfer.includeKeys,
                                modifier = Modifier.testTag("configuration-include-keys"),
                                summary = pluralStringResource(R.plurals.configuration_key_count, transfer.secretCount, transfer.secretCount),
                                enabled = enabled, onCheckedChange = { transfer.includeKeys = it })
                            SwitchPreference(title = stringResource(R.string.configuration_include_lexicon), checked = transfer.includeLexicon,
                                modifier = Modifier.testTag("configuration-include-lexicon"),
                                enabled = enabled, onCheckedChange = { transfer.includeLexicon = it })
                        }
                        BackupNote(R.string.configuration_export_contents)
                        if (!transfer.includeKeys) BackupNote(R.string.configuration_export_without_keys)
                        PasswordFields(transfer, enabled, confirm = true)
                        TextButton(stringResource(R.string.configuration_generate_password), transfer::generatePassword, enabled = enabled,
                            colors = plainTextButtonColors())
                        BackupNote(R.string.configuration_export_password_note)
                        if (writeIssue != null) {
                            BackupNote(R.string.configuration_save_failed)
                            SettingsCard {
                                SwitchPreference(title = stringResource(R.string.configuration_export_saved),
                                    checked = transfer.exportSavedVersion, enabled = enabled,
                                    onCheckedChange = { transfer.exportSavedVersion = it })
                            }
                        }
                        val name = stringResource(R.string.configuration_filename, LocalDate.now().toString())
                        BackupAction(R.string.configuration_choose_destination, "configuration-choose-destination",
                            enabled && ready && transfer.passwordsMatch && (writeIssue == null || transfer.exportSavedVersion)) {
                            transfer.beginExport(name, save::launch)
                        }
                    }
                    ConfigurationTransferStep.Import -> {
                        if (!ready) ConfigurationRecovery(app.configuration, app.model.speaking, showBackupEntry = false)
                        SettingsCard {
                            ArrowPreference(stringResource(R.string.configuration_choose_file),
                                summary = transfer.displayFileName.orEmpty(), enabled = enabled,
                                modifier = Modifier.testTag("configuration-open-file"),
                                startAction = startIcon(SayInIcon.Folder), onClick = chooseImport)
                        }
                        if (transfer.fileSelected) {
                            PasswordFields(transfer, enabled, confirm = false)
                            BackupAction(R.string.configuration_unlock, "configuration-unlock", enabled && ready && transfer.validPassword, transfer::unlock)
                        }
                    }
                    ConfigurationTransferStep.Preview -> transfer.plan?.let { plan ->
                        PreviewConfiguration(plan, app, enabled, chooseImport)
                        BackupAction(R.string.configuration_apply, "configuration-apply", enabled && ready, transfer::apply)
                    }
                    ConfigurationTransferStep.Done -> {
                        Card(Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(if (transfer.importedResult) R.string.configuration_applied else R.string.configuration_exported),
                                    style = MiuixTheme.textStyles.title4)
                                transfer.displayFileName?.let { Text(it) }
                                if (transfer.missingKeyCount > 0) Text(pluralStringResource(R.plurals.configuration_missing_keys,
                                    transfer.missingKeyCount, transfer.missingKeyCount),
                                    modifier = Modifier.testTag("configuration-missing-key-summary"))
                                if (transfer.missingModelCount > 0) Text(pluralStringResource(R.plurals.configuration_missing_models,
                                    transfer.missingModelCount, transfer.missingModelCount))
                                if (transfer.languageFailed) {
                                    BackupNote(R.string.configuration_language_failed)
                                    TextButton(stringResource(R.string.settings_app_language), openLanguageSettings)
                                }
                            }
                        }
                        BackupAction(R.string.configuration_finish, "configuration-finish", enabled, close)
                    }
                }
                transfer.error?.let { issue ->
                    val message = stringResource(issue.messageRes())
                    val file = transfer.displayFileName
                    Text(if (issue == ConfigurationTransferError.PartialFile && file != null) "$message\n$file" else message,
                        color = MiuixTheme.colorScheme.error, modifier = Modifier.testTag("configuration-error"))
                }
                if (transfer.busy) Text(stringResource(R.string.configuration_working), modifier = Modifier.testTag("configuration-working"))
            }
        }
    }
}

@Composable
private fun PasswordFields(transfer: ConfigurationTransferViewModel, enabled: Boolean, confirm: Boolean) {
    var show by remember { mutableStateOf(false) }
    TranslationCredentialField(stringResource(R.string.configuration_password), transfer.password,
        { if (it.length <= 512) transfer.password = it }, Modifier.testTag("configuration-password"), enabled,
        KeyboardType.Password, show)
    if (confirm) TranslationCredentialField(stringResource(R.string.configuration_confirm_password), transfer.confirmPassword,
        { if (it.length <= 512) transfer.confirmPassword = it }, Modifier.testTag("configuration-confirm-password"), enabled,
        KeyboardType.Password, show)
    TextButton(stringResource(if (show) R.string.configuration_hide_password else R.string.configuration_show_password),
        { show = !show }, colors = plainTextButtonColors(), enabled = enabled)
    if (transfer.password.isNotEmpty() && !transfer.validPassword) BackupNote(R.string.configuration_password_length)
    else if (confirm && transfer.confirmPassword.isNotEmpty() && !transfer.passwordsMatch) BackupNote(R.string.configuration_password_mismatch)
}

@Composable
private fun PreviewConfiguration(
    plan: ConfigurationImportPlan,
    app: SayInApplication,
    enabled: Boolean,
    chooseImport: () -> Unit,
) {
    var accountDetails by remember { mutableStateOf(false) }
    val before = plan.previousCore
    val after = plan.config.core
    val activeModel = app.model.speaking.localModels.catalog
    Card(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.configuration_export_date, DateFormat.getDateTimeInstance().format(Date(plan.exportedAt))))
            Text(stringResource(R.string.configuration_core_replacement))
            if (before.send.mode != after.send.mode || before.send.seconds != after.send.seconds) {
                val send = stringResource(if (after.send.mode == SpeakSendMode.Automatic) R.string.settings_policy_auto else R.string.settings_policy_manual)
                Text(stringResource(R.string.configuration_send_change, send, after.send.seconds))
            }
            if (before.send.rules != after.send.rules) BackupNote(R.string.configuration_send_rules_change)
            if (before.polish.auto != after.polish.auto) BackupNote(
                if (after.polish.auto) R.string.configuration_auto_polish_on else R.string.configuration_auto_polish_off)
            if (before.polish.processing != after.polish.processing || before.polish.localModelId != after.polish.localModelId ||
                before.polish.activeId != after.polish.activeId) {
                Text(stringResource(R.string.configuration_refinement_change, stringResource(after.polish.processing.labelRes())))
            }
            if (before.asr.source != after.asr.source || before.asr.provider != after.asr.provider || before.asr.modelId != after.asr.modelId) {
                val recognition = if (after.asr.source == seeyuer.sayin.ui.SpeakInputSource.Cloud) stringResource(when (after.asr.provider) {
                    CloudProvider.Doubao -> R.string.settings_cloud_provider_doubao
                    CloudProvider.Qwen -> R.string.cloud_qwen
                    CloudProvider.Tencent -> R.string.cloud_tencent
                    CloudProvider.DeepSeek -> R.string.cloud_deepseek
                })
                    else if (after.asr.source == seeyuer.sayin.ui.SpeakInputSource.Local) {
                        val id = after.asr.modelId ?: activeModel.defaultRecognitionId
                        activeModel.recognition.firstOrNull { it.id == id }?.name ?: id
                    } else stringResource(R.string.configuration_keyboard)
                Text(stringResource(R.string.configuration_recognition_change, recognition))
            }
            if (before.translation != after.translation) {
                val translator = if (after.translation.cloud) stringResource(after.translation.provider.titleRes())
                    else {
                        val id = after.translation.modelId ?: activeModel.defaultTranslationId
                        activeModel.translation.firstOrNull { it.id == id }?.name ?: id
                    }
                Text(stringResource(R.string.configuration_translation_change, translator))
            }
            if (plan.sourceLanguage != plan.targetLanguage) {
                Text(stringResource(R.string.configuration_language_change,
                    stringResource(AppLanguage.entries.single { it.tag == plan.sourceLanguage }.labelRes),
                    stringResource(AppLanguage.entries.single { it.tag == plan.targetLanguage }.labelRes)))
            }
            if (plan.replacesLexicon) Text(stringResource(R.string.configuration_lexicon_change,
                plan.previousPhraseCount, plan.config.lexicon.phrases.phrases.size))
            else BackupNote(R.string.configuration_lexicon_retained)
            if (!plan.exportsKeys) BackupNote(R.string.configuration_keys_omitted)
        }
    }
    SettingsCard {
        ArrowPreference(stringResource(R.string.configuration_accounts),
            summary = stringResource(R.string.configuration_account_changes,
                plan.accounts.count { it.action != ImportedAccountAction.Removed },
                plan.accounts.count { it.action == ImportedAccountAction.Removed }),
            onClick = { accountDetails = !accountDetails }, enabled = enabled)
    }
    if (accountDetails) for (account in plan.accounts) {
        Card(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (account.name.isNotBlank()) Text(account.name, style = MiuixTheme.textStyles.title4)
                account.previousScope?.let {
                    BackupNote(R.string.configuration_previous_scope)
                    AccountDestination(it)
                    BackupNote(R.string.configuration_incoming_scope)
                }
                AccountDestination(account.scope)
                val action = when (account.action) {
                    ImportedAccountAction.Added -> R.string.configuration_account_added
                    ImportedAccountAction.Replaced -> R.string.configuration_account_replaced
                    ImportedAccountAction.KeptKey -> R.string.configuration_account_kept
                    ImportedAccountAction.NeedsKey -> R.string.configuration_account_needs_key
                    ImportedAccountAction.ClearedForChangedScope -> R.string.configuration_account_cleared
                    ImportedAccountAction.Removed -> R.string.configuration_account_removed
                }
                BackupNote(action)
            }
        }
    }
    for (account in plan.accounts.filter { it.action in setOf(ImportedAccountAction.ClearedForChangedScope, ImportedAccountAction.NeedsKey) }) {
        Text(stringResource(R.string.configuration_credential_needed, account.name.ifBlank { account.scope.endpoint }))
    }
    for (model in plan.unavailableModels) {
        Text(
            stringResource(R.string.configuration_model_needed, activeModel.all.firstOrNull { it.id == model }?.name ?: model),
            modifier = Modifier.testTag("configuration-model-needed"),
        )
    }
    TextButton(stringResource(R.string.configuration_change_file), chooseImport, enabled = enabled, colors = plainTextButtonColors())
}

@Composable
private fun AccountDestination(scope: AuthScope) {
    Text(scope.endpoint)
    when (scope) {
        is AuthScope.Azure -> if (scope.region.isNotEmpty()) Text(stringResource(R.string.configuration_region, scope.region))
        is AuthScope.Doubao -> when (scope.auth) {
            DoubaoAuth.AppKey -> Text(stringResource(R.string.cloud_app_key))
            DoubaoAuth.AppIdToken -> Text(stringResource(R.string.configuration_scope_app_id, scope.appId))
        }
        is AuthScope.Polish -> {
            Text(stringResource(providerLabel(scope.provider)))
            Text(stringResource(
                if (scope.protocol == PolishProtocol.Chat) R.string.polish_protocol_chat else R.string.polish_protocol_messages,
            ) + " · " + when (scope.auth) {
                PolishAuth.Bearer -> "Bearer"
                PolishAuth.XApiKey -> "x-api-key"
            })
        }
        else -> Unit
    }
}

@Composable
private fun BackupAction(label: Int, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(stringResource(label), onClick, Modifier.fillMaxWidth().testTag(tag), enabled = enabled,
        colors = ButtonDefaults.textButtonColors(color = MiuixTheme.colorScheme.primary, textColor = MiuixTheme.colorScheme.onPrimary))
}

@Composable
private fun BackupNote(res: Int) {
    Text(stringResource(res), color = MiuixTheme.colorScheme.onSurfaceSecondary, style = MiuixTheme.textStyles.body2)
}

private fun ConfigurationTransferError.messageRes(): Int = when (this) {
    ConfigurationTransferError.FileType -> R.string.configuration_file_type
    ConfigurationTransferError.Version -> R.string.configuration_file_version
    ConfigurationTransferError.TooLarge -> R.string.configuration_file_size
    ConfigurationTransferError.Password -> R.string.configuration_password_length
    ConfigurationTransferError.Authentication -> R.string.configuration_file_authentication
    ConfigurationTransferError.InvalidPayload -> R.string.configuration_file_payload
    ConfigurationTransferError.Read -> R.string.configuration_file_read
    ConfigurationTransferError.Write -> R.string.configuration_file_write
    ConfigurationTransferError.PartialFile -> R.string.configuration_file_partial
    ConfigurationTransferError.Storage -> R.string.configuration_operation_failed
    ConfigurationTransferError.Busy -> R.string.configuration_busy
    ConfigurationTransferError.UnsupportedLanguage -> R.string.configuration_language_unsupported
    ConfigurationTransferError.Unsaved -> R.string.configuration_save_failed
    ConfigurationTransferError.Stale -> R.string.configuration_preview_changed
}
