package seeyuer.sayin.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import seeyuer.sayin.R
import seeyuer.sayin.data.CLEAR_TARGET_CHECK_TIMEOUT_MS
import seeyuer.sayin.data.ClearTargetPhase
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.DesktopInputAction
import seeyuer.sayin.data.SayInRepository
import seeyuer.sayin.data.receptionScope
import seeyuer.sayin.data.selectedTarget
import seeyuer.sayin.data.supports
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ClearTargetSheet(
    id: String?,
    action: DesktopInputAction,
    state: ClientState,
    available: Boolean,
    repository: SayInRepository?,
    onIdChange: (String?) -> Unit,
) {
    val scope = state.receptionScope
    val preparedScope = remember(id) { scope }
    val computer = remember(id) { state.selectedTarget?.displayName }
    val observedApplication = remember(id) { state.foregroundApplication?.name }
    val current = state.clearTarget?.takeIf { it.id == id }
    val phase = current?.phase
    val submit = action == DesktopInputAction.Submit
    val context = LocalContext.current
    val feedbackMillis = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(1_200, containsText = true, containsControls = true) ?: 1_200L
    var expired by remember(id) { mutableStateOf(false) }
    var checkTimedOut by remember(id) { mutableStateOf(false) }
    var confirmed by remember(id) { mutableStateOf(false) }
    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(id, available) {
        if (!available && id != null) onIdChange(null)
    }
    LaunchedEffect(id, phase, feedbackMillis) {
        if (id != null && (phase == ClearTargetPhase.Cleared || phase == ClearTargetPhase.Empty)) {
            delay(feedbackMillis)
            onIdChange(null)
        }
    }
    LaunchedEffect(id, phase) {
        if (!submit && id != null && phase == ClearTargetPhase.Uncertain) {
            Toast.makeText(context, R.string.clear_target_unknown, Toast.LENGTH_SHORT).show()
            onIdChange(null)
        }
    }
    val missingResult = phase == null || phase == ClearTargetPhase.Checking
    LaunchedEffect(id, missingResult) {
        if (id != null && missingResult) {
            delay(CLEAR_TARGET_CHECK_TIMEOUT_MS)
            checkTimedOut = true
        }
    }
    val timedOut = !confirmed && missingResult && checkTimedOut
    LaunchedEffect(id, timedOut) {
        if (id != null && timedOut) repository?.dismissClear(id)
    }
    LaunchedEffect(id, current?.expiresAt) {
        current?.expiresAt?.takeIf { it > 0 }?.let {
            delay((it - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            expired = true
            if (!confirmed && id != null) repository?.dismissClear(id)
        }
    }
    DisposableEffect(id, repository) {
        onDispose { if (id != null) repository?.dismissClear(id) }
    }
    val invalidated = !confirmed && (expired || (preparedScope != null && preparedScope != scope))
    val busyWithDifferentRequest = current == null && state.clearTarget?.phase == ClearTargetPhase.Executing
    val canClear = available && !invalidated && !checkTimedOut && !confirmed && phase == ClearTargetPhase.Ready
    val message = when {
        invalidated -> R.string.clear_target_changed
        !state.supports(action) && !confirmed -> if (state.ready) R.string.clear_target_update else R.string.clear_target_offline
        !confirmed && busyWithDifferentRequest -> R.string.clear_target_busy
        timedOut || phase == ClearTargetPhase.Ready && checkTimedOut -> R.string.clear_target_timeout
        phase == ClearTargetPhase.Ready -> if (submit) R.string.submit_target_confirm_help else R.string.clear_target_confirm_help
        phase == ClearTargetPhase.Executing -> R.string.clear_target_executing
        phase == ClearTargetPhase.Cleared -> R.string.clear_target_cleared
        phase == ClearTargetPhase.ClearRequested -> R.string.clear_target_requested
        phase == ClearTargetPhase.SubmitRequested -> R.string.submit_target_requested
        phase == ClearTargetPhase.Empty -> R.string.clear_target_empty
        phase == ClearTargetPhase.Unknown || phase == ClearTargetPhase.Uncertain ->
            if (submit) R.string.submit_target_unknown else R.string.clear_target_unknown
        phase == ClearTargetPhase.Rejected -> when (current.reason) {
            "CLEAR_CHANGED", "clear_target_changed", "clear_expired", "FOCUS_CHANGED", "submit_target_changed" -> R.string.clear_target_changed
            "SUBMIT_UNSUPPORTED" -> R.string.submit_target_unsupported
            "CLEAR_BUSY" -> R.string.clear_target_busy
            "CLEAR_PAUSED" -> R.string.clear_target_offline
            "CLEAR_INACTIVE_DEVICE" -> R.string.clear_target_inactive_device
            "CLEAR_WINDOWS_TERMINAL" -> R.string.clear_target_windows_terminal
            "CLEAR_UNSUPPORTED" -> if (observedApplication.equals("Windows Terminal", ignoreCase = true)) {
                R.string.clear_target_windows_terminal
            } else R.string.clear_target_unsupported_application
            "CLEAR_UNSUPPORTED_TERMINAL" -> R.string.clear_target_unsupported
            "CLEAR_PASSWORD", "CLEAR_READ_ONLY", "SUBMIT_PASSWORD", "SUBMIT_READ_ONLY" -> R.string.clear_target_protected
            "CLEAR_IME_COMPOSING", "SUBMIT_IME_COMPOSING", "clear_ime_composing", "submit_ime_composing" ->
                R.string.desktop_input_ime_composing
            "clear_failed" -> R.string.clear_target_failed
            "clear_selection_failed" -> R.string.clear_target_selection_failed
            "CLEAR_TIMEOUT" -> R.string.clear_target_timeout
            "NO_FOREGROUND_TARGET", "CLEAR_NO_INPUT", "SUBMIT_NO_INPUT" -> R.string.clear_target_focus
            else -> if (submit) R.string.submit_target_unavailable else R.string.clear_target_unavailable
        }
        confirmed -> R.string.clear_target_executing
        else -> R.string.clear_target_checking
    }
    val canRecheck = state.supports(action) && scope != null && !busyWithDifferentRequest &&
        ((!confirmed && (invalidated || timedOut || phase == ClearTargetPhase.Ready && checkTimedOut)) ||
            phase == ClearTargetPhase.Rejected)
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = id != null && available, onDismissRequest = { onIdChange(null) }) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(if (submit) R.string.submit_target_title else R.string.clear_target_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.focusRequester(titleFocus).focusable().semantics { heading() })
            LaunchedEffect(id) { titleFocus.requestFocus() }
            computer?.let { Text(stringResource(R.string.clear_target_computer, it)) }
            current?.application?.let { Text(stringResource(R.string.clear_target_application, it)) }
            Text(stringResource(message), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { onIdChange(null) }, modifier = Modifier.weight(1f), minHeight = 48.dp) {
                    Text(stringResource(if (confirmed || phase == ClearTargetPhase.Empty) R.string.clear_target_close else R.string.assist_cancel))
                }
                if (canRecheck) {
                    Button(
                        onClick = {
                            val next = java.util.UUID.randomUUID().toString()
                            onIdChange(next)
                            repository?.prepareDesktopInput(next, scope, action)
                        },
                        modifier = Modifier.weight(1f), minHeight = 48.dp,
                    ) { Text(stringResource(R.string.clear_target_recheck)) }
                } else if (!confirmed && phase != ClearTargetPhase.Empty) {
                    Button(
                        onClick = {
                            if (canClear && id != null && !confirmed) {
                                confirmed = true
                                repository?.commitClear(id)
                            }
                        },
                        enabled = canClear,
                        modifier = Modifier.weight(1f).testTag(if (submit) "submit-target-confirm" else "clear-target-confirm"),
                        minHeight = 48.dp,
                        colors = ButtonDefaults.buttonColors(
                            color = MiuixTheme.colorScheme.error,
                            contentColor = MiuixTheme.colorScheme.onError,
                        ),
                    ) { Text(stringResource(if (submit) R.string.submit_target_confirm else R.string.clear_target_confirm)) }
                }
            }
        }
    }
}
