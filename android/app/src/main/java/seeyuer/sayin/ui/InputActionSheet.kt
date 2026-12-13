package seeyuer.sayin.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.data.*
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.UUID

@Composable
internal fun InputToolButton(
    tool: DraftTool, surface: DraftToolSurface, enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit,
) {
    val description = stringResource(tool.labelRes)
    val scheme = MiuixTheme.colorScheme
    val system = LocalViewConfiguration.current
    val configuration = remember(system) {
        object : ViewConfiguration by system {
            override val longPressTimeoutMillis = if (system.longPressTimeoutMillis > 500L) system.longPressTimeoutMillis else 450L
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides configuration) {
        Box(Modifier.size(DraftToolWidth).clip(RoundedCornerShape(12.dp)).testTag(tool.testTag())
            .semantics { contentDescription = description }
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = stringResource(R.string.input_force),
                onLongClick = onLongClick, onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(tool.icon(surface).vector, null, Modifier.size(21.dp),
                tint = if (enabled) scheme.onSurfaceSecondary else scheme.disabledOnSurface)
        }
    }
}

@Composable
internal fun InputActionSheet(
    ref: String?, state: ClientState, available: Boolean, send: (InputEvent) -> Unit,
    changeRef: (String?) -> Unit, connect: () -> Unit,
) {
    val context = LocalContext.current
    val input = state.input
    // A changed or expired target needs a fresh inspection. An unknown outcome
    // must never offer the same retry prompt. Neither state retains a preview.
    val rejected = (input as? InputState.Finished)?.takeIf {
        it.status == "rejected" && it.reason != "clear_no_content" && !it.review
    }
    val dialog = if (rejected != null) {
        InputState.Blocked(InputRequest(rejected.pending.id, rejected.pending.action, state.receptionScope,
            skip = false, preview = true), rejected.reason.orEmpty())
    } else (input as? InputState.Dialog)?.takeIf { it.request.ref == ref }
    val dispatch by rememberUpdatedState(send)
    DisposableEffect(ref) {
        onDispose { if (ref != null) dispatch(InputEvent.Dismiss(ref)) }
    }
    LaunchedEffect(ref, available, input) {
        if (ref != null && (!available || input is InputState.Executing || input is InputState.Recovering)) changeRef(null)
    }
    val feedback = when (input) {
        is InputState.Finished -> {
            val text = stringResource(input.feedback())
            if (input.direct && input.status in setOf("cleared", "requested"))
                stringResource(R.string.input_direct_feedback, text) else text
        }
        is InputState.Unknown -> stringResource(R.string.input_unknown)
        else -> null
    }
    LaunchedEffect(input, available) {
        if (!available || rejected != null) return@LaunchedEffect
        val pending = when (input) {
            is InputState.Finished -> input.pending
            is InputState.Unknown -> input.pending
            else -> return@LaunchedEffect
        }
        Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
        dispatch(InputEvent.Dismiss(pending.id))
        changeRef(null)
    }
    val visible = available && dialog != null && (dialog !is InputState.Inspecting || dialog.request.preview)
    val dismiss = {
        (rejected?.pending?.id ?: ref)?.let { send(InputEvent.Dismiss(it)) }
        changeRef(null)
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = visible, onDismissRequest = dismiss) {
        if (dialog != null) InputSheetContent(dialog, state,
            dismiss = dismiss,
            confirm = { skip ->
                send(InputEvent.Confirm(dialog.request.ref, skip))
                changeRef(null)
            },
            check = {
                dismiss()
                if (state.receptionScope == null) connect() else {
                    val next = UUID.randomUUID().toString()
                    changeRef(next)
                    send(InputEvent.Inspect(next, dialog.request.action, state.receptionScope, force = true))
                }
            },
        )
    }
}

private fun InputState.Finished.feedback() = when {
    review -> R.string.input_review
    status == "uncertain" -> R.string.input_unknown
    status == "rejected" -> inputReason(reason)
    status == "cleared" -> R.string.input_cleared
    pending.method == InputMethod.Escape -> R.string.input_escaped
    pending.method == InputMethod.Enter -> R.string.input_entered
    else -> R.string.input_requested
}

private fun inputReason(reason: String?) = when (reason) {
    "target_changed", "FOCUS_CHANGED" -> R.string.input_changed
    "action_expired" -> R.string.input_expired
    "probe_timeout" -> R.string.input_timeout
    "protected_field" -> R.string.input_protected
    "read_only" -> R.string.input_readonly
    "ime_composing", "clear_ime_composing", "submit_ime_composing" -> R.string.input_composing
    "no_input", "NO_FOREGROUND_TARGET", "RECEIVER_FOCUSED" -> R.string.input_focus
    "ELEVATED_TARGET" -> R.string.input_permission
    "inactive_device" -> R.string.input_inactive
    "input_paused" -> R.string.input_offline
    "unsupported_version" -> R.string.input_version
    "input_busy" -> R.string.input_busy
    "clear_selection_failed" -> R.string.input_selection
    "clear_no_content" -> R.string.input_nothing
    "STORAGE_UNAVAILABLE" -> R.string.input_storage
    else -> R.string.input_failed
}

@Composable
internal fun InputSheetContent(
    dialog: InputState.Dialog, state: ClientState, dismiss: () -> Unit, confirm: (Boolean) -> Unit, check: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val plan = dialog as? InputState.Confirming
    val submit = dialog.request.action == DesktopInputAction.Submit
    val terminal = plan?.surface?.terminal == true
    val title = when {
        terminal && submit -> R.string.input_enter_question
        terminal -> R.string.input_escape_question
        submit -> R.string.input_submit_question
        else -> R.string.input_clear_question
    }
    val help = when {
        dialog is InputState.Blocked -> inputReason(dialog.reason)
        plan == null -> R.string.input_checking
        plan.surface == InputSurface.Window -> R.string.input_window_help
        terminal && submit -> R.string.input_enter_help
        terminal -> R.string.input_escape_help
        plan.method == InputMethod.Keyboard -> R.string.input_keyboard_help
        submit -> R.string.input_submit_help
        else -> R.string.input_clear_help
    }
    val button = when {
        dialog is InputState.Blocked -> if (state.receptionScope == null) R.string.input_connect else R.string.input_recheck
        terminal && submit -> R.string.input_enter
        terminal -> R.string.input_escape
        submit -> R.string.input_submit
        else -> R.string.input_clear
    }
    val computer = state.selectedTarget?.displayName ?: stringResource(R.string.input_computer)
    var skip by remember(dialog.request.ref) { mutableStateOf(dialog.request.skip) }
    var consumed by remember(dialog.request.ref) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp).testTag("input-sheet"),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).semantics { heading() })
                    Row(Modifier.weight(1f, fill = false).clip(RoundedCornerShape(20.dp))
                        .background(scheme.surfaceContainerHigh).padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        val app = plan?.application
                        val icon = state.foregroundApplication?.takeIf { it.name == app }?.icon
                        if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(16.dp))
                        else Icon(SayInIcon.Computer.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
                        Text(if (app == null) computer else stringResource(R.string.input_destination, computer, app),
                            fontSize = 12.sp, color = scheme.onSurfaceSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text(stringResource(help), color = scheme.onSurfaceSecondary, fontSize = 14.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (dialog !is InputState.Inspecting) {
                val card = plan?.card ?: (dialog as InputState.Blocked).card
                InputPreview(card, terminal)
            }
            if (plan != null && !plan.required) {
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("input-skip")
                        .toggleable(value = skip, role = Role.Checkbox, onValueChange = { skip = it }),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Checkbox(state = ToggleableState(skip), onClick = null)
                        Text(stringResource(R.string.input_skip), fontSize = 15.sp)
                    }
                    if (skip) Text(stringResource(R.string.input_skip_help), fontSize = 13.sp, color = scheme.onSurfaceSecondary)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = dismiss, modifier = Modifier.weight(1f).testTag("input-cancel"), minHeight = 48.dp) {
                Text(stringResource(R.string.assist_cancel))
            }
            val destructive = !submit && plan != null
            Button(
                onClick = {
                    if (!consumed) {
                        consumed = true
                        if (plan != null) confirm(skip) else check()
                    }
                },
                enabled = !consumed && dialog !is InputState.Inspecting,
                modifier = Modifier.weight(1f).testTag("input-confirm"), minHeight = 48.dp,
                colors = ButtonDefaults.buttonColors(
                    color = if (destructive) scheme.error else scheme.primary,
                    contentColor = if (destructive) scheme.onError else scheme.onPrimary,
                ),
            ) { Text(stringResource(button)) }
        }
    }
}

@Composable
private fun InputPreview(card: InputCard, terminal: Boolean) {
    val scheme = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val edge = scheme.onSurfaceSecondary.copy(alpha = .32f)
    val background = if (card is InputCard.Readable) Modifier.background(scheme.surfaceContainerHigh)
        else Modifier.drawBehind {
            drawRoundRect(edge, cornerRadius = CornerRadius(16.dp.toPx()), style = Stroke(1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
        }
    Column(Modifier.fillMaxWidth().clip(shape).then(background).padding(16.dp).testTag("input-preview"),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (card is InputCard.Readable) {
            val objects = card.count > 0 || card.hint || !card.complete
            var expanded by remember(card) { mutableStateOf(false) }
            var overflow by remember(card) { mutableStateOf(false) }
            if (card.text.isNotEmpty()) Text(card.text, fontSize = 16.sp, modifier = Modifier.testTag("input-text"),
                maxLines = if (expanded) Int.MAX_VALUE else if (objects) 2 else 3, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
            if (objects) {
                Row(Modifier.align(if (card.text.isEmpty()) Alignment.CenterHorizontally else Alignment.Start)
                    .clip(RoundedCornerShape(14.dp)).background(scheme.primary.copy(alpha = .09f))
                    .padding(horizontal = 10.dp, vertical = 6.dp).testTag("input-objects"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(SayInIcon.Photo.vector, null, Modifier.size(16.dp), tint = scheme.primary)
                    Text(if (card.count > 0 && card.complete && !card.hint)
                        pluralStringResource(R.plurals.input_objects, card.count, card.count)
                        else stringResource(R.string.input_objects_hint), color = scheme.primary, fontSize = 13.sp)
                }
            }
            if (expanded && card.truncated) Text(stringResource(R.string.input_limit), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
            if (overflow || card.truncated) Text(stringResource(if (expanded) R.string.input_less else R.string.input_more),
                color = scheme.primary, modifier = Modifier.testTag("input-expand").clickable(role = Role.Button) { expanded = !expanded }
                    .padding(vertical = 10.dp))
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                if (card == InputCard.Password) Icon(SayInIcon.Shield.vector, null, Modifier.size(20.dp), tint = scheme.onSurfaceSecondary)
                Text(stringResource(when {
                    terminal -> R.string.input_terminal_card
                    card == InputCard.Empty -> R.string.input_empty
                    card == InputCard.Password -> R.string.input_password
                    else -> R.string.input_unavailable
                }), fontSize = 14.sp, color = scheme.onSurfaceSecondary)
            }
        }
    }
}
