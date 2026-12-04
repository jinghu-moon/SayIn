package seeyuer.sayin.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import seeyuer.sayin.R
import seeyuer.sayin.config.AppConfigRepository
import seeyuer.sayin.config.ConfigException
import seeyuer.sayin.config.ConfigIssue
import seeyuer.sayin.config.ConfigStoreState
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.plainTextButtonColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun ConfigurationRecovery(
    repository: AppConfigRepository,
    session: SpeakSession,
    showBackupEntry: Boolean = true,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsStateWithLifecycle()
    val writeIssue by repository.writeIssue.collectAsStateWithLifecycle()
    val broken = state is ConfigStoreState.Unavailable
    val cleanup = (state as? ConfigStoreState.Ready)?.cleanupPending == true
    if (!broken && !cleanup && writeIssue == null) return
    val scope = rememberCoroutineScope()
    var confirmReset by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var operationIssue by remember { mutableStateOf<ConfigIssue?>(null) }

    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("configuration-recovery")) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when {
                broken -> R.string.configuration_unavailable
                cleanup -> R.string.configuration_cleanup_pending
                else -> R.string.configuration_save_failed
            }
            Text(stringResource(title), style = MiuixTheme.textStyles.title4)
            if (broken) Text(stringResource(R.string.configuration_recovery_description))
            if (operationIssue != null) {
                Text(stringResource(if (operationIssue == ConfigIssue.Busy) R.string.configuration_busy else R.string.configuration_operation_failed))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(stringResource(if (broken || cleanup) R.string.configuration_retry else R.string.configuration_dismiss), {
                    if (broken || cleanup) {
                        pending = true
                        operationIssue = null
                        val retry = repository.retryRead()
                        scope.launch {
                            operationIssue = (retry.await().exceptionOrNull() as? ConfigException)?.issue
                            pending = false
                        }
                    } else repository.acknowledgeWriteIssue()
                }, Modifier.weight(1f), enabled = !pending)
                if (broken) TextButton(stringResource(R.string.configuration_reset), { confirmReset = true },
                    Modifier.weight(1f).testTag("configuration-reset"), enabled = !pending)
            }
            if (broken && showBackupEntry) TextButton(stringResource(R.string.configuration_backup), {
                context.startActivity(android.content.Intent(context, ConfigurationBackupActivity::class.java))
            }, Modifier.fillMaxWidth(), enabled = !pending)
        }
    }

    WindowDialog(title = stringResource(R.string.configuration_reset),
        summary = stringResource(R.string.configuration_reset_description), show = confirmReset,
        onDismissRequest = { confirmReset = false }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.polish_cancel_action), { confirmReset = false }, Modifier.weight(1f))
            TextButton(stringResource(R.string.configuration_reset), {
                confirmReset = false
                if (!session.beginConfigurationApply()) operationIssue = ConfigIssue.Busy
                else {
                    pending = true
                    operationIssue = null
                    val reset = repository.resetUnavailable { true }
                    session.finishConfigurationOperation(reset)
                    scope.launch {
                        operationIssue = (reset.await().exceptionOrNull() as? ConfigException)?.issue
                        pending = false
                    }
                }
            }, Modifier.weight(1f).testTag("configuration-confirm-reset"), colors = plainTextButtonColors())
        }
    }
}
