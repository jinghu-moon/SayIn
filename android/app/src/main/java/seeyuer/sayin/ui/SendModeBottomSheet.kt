package seeyuer.sayin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.SegmentSelector
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SendModeBottomSheet(
    session: SpeakSession,
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onSettings: () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        insideMargin = AppSheetInsideMargin,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        val colors = MiuixTheme.colorScheme
        val delayEnabled = show && session.sendMode == SpeakSendMode.Automatic
        val labelColor = if (delayEnabled) colors.onSurface else colors.disabledOnSurface
        val valueColor = if (delayEnabled) colors.onSurfaceSecondary else colors.disabledOnSurface
        var delayDraft by remember(session.sendMode, session.autoSendSeconds) { mutableIntStateOf(session.autoSendSeconds) }

        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)
                .verticalScroll(rememberScrollState()).testTag("send-mode-sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.mobile_send_mode), style = MiuixTheme.textStyles.title3)
            SegmentSelector(
                options = SpeakSendMode.entries,
                selected = session.sendMode,
                onSelect = { mode -> if (show && mode != session.sendMode) session.changeSendMode(mode) },
                label = { mode ->
                    stringResource(if (mode == SpeakSendMode.Manual) R.string.settings_policy_manual else R.string.settings_policy_auto)
                },
                enabled = show,
                modifier = Modifier.testTag("send-mode-tabs"),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_send_policy_wait), Modifier.weight(1f), fontSize = 14.sp, color = labelColor)
                Text(stringResource(R.string.settings_send_policy_seconds, delayDraft), fontSize = 13.sp, color = valueColor)
            }
            Slider(
                value = delayDraft.toFloat(),
                onValueChange = { if (delayEnabled) delayDraft = it.roundToInt() },
                onValueChangeFinished = { if (delayEnabled) session.changeAutoSendSeconds(delayDraft) },
                valueRange = SpeakInteraction.MIN_DELAY_SECONDS.toFloat()..SpeakInteraction.MAX_DELAY_SECONDS.toFloat(),
                steps = SpeakInteraction.MAX_DELAY_SECONDS - SpeakInteraction.MIN_DELAY_SECONDS - 1,
                enabled = delayEnabled,
                modifier = Modifier.fillMaxWidth().testTag("send-mode-wait"),
            )
            if (session.currentAppSendPolicy != AppSendPolicy.Inherit) Text(
                stringResource(R.string.draft_tool_send_mode_override),
                fontSize = 12.sp, lineHeight = 17.sp, color = colors.primary,
            )
            TextButton(
                stringResource(R.string.draft_tool_send_mode_more), onSettings,
                Modifier.fillMaxWidth().testTag("send-mode-settings"),
                enabled = show,
                minHeight = 48.dp, colors = plainTextButtonColors(),
            )
        }
    }
}
