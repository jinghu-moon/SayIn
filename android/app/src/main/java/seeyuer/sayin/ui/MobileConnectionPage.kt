package seeyuer.sayin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.data.ClientIssue
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.ComputerKind
import seeyuer.sayin.data.PairedTarget
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.menu.WindowIconDropdownMenu
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class ComputerAction { Edit, Details, Unpair }

@Composable
internal fun MobileConnectionPage(
    state: ClientState,
    onSelect: (String) -> Unit,
    onConnect: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onForget: (String) -> Unit,
    onAcknowledge: (String) -> Unit,
    onRetryPairing: () -> Unit,
    onScan: () -> Unit,
    onPair: (String, String, String) -> Unit,
    onCancel: () -> Unit,
    onUpdateAddress: (String, String, String) -> Unit,
    onReplace: (String) -> Unit,
    maintenance: @Composable () -> Unit,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var openHostId by rememberSaveable { mutableStateOf<String?>(null) }
    var action by rememberSaveable { mutableStateOf(ComputerAction.Edit) }
    val pairing = state.connection in setOf(Connection.PAIRING, Connection.APPROVAL)
    val pairInProgress = pairing || state.pairingRecoveryPending || state.replacingPair
    val canConnect = state.storageHealthy && !pairInProgress && state.connection != Connection.LOADING
    val showPairing = state.storageHealthy && state.issue != ClientIssue.LOCAL_NETWORK_PERMISSION && (adding || pairInProgress)
    val completedId = state.pairingCompletedHostId
    LaunchedEffect(completedId) {
        if (completedId != null) {
            adding = false
            openHostId = completedId
            action = ComputerAction.Edit
        }
    }
    val selected = state.pairedTargets.firstOrNull { it.hostId == state.selectedHostId }
    val otherComputers = state.pairedTargets.filter { it.hostId != selected?.hostId }
    val openHost = state.pairedTargets.firstOrNull { it.hostId == openHostId }
    val colors = MiuixTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp).testTag("page-Connection"),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (state.pairedTargets.isEmpty() && state.storageHealthy && state.connection != Connection.LOADING) {
                    Panel {
                        Text(stringResource(R.string.connection_empty), fontWeight = FontWeight.SemiBold)
                        Caption(stringResource(R.string.connection_empty_hint))
                    }
                }
                if (selected != null) {
                    ComputerGroup(
                        R.string.connection_in_use, listOf(selected), selected = true,
                        state, canConnect, onSelect, onConnect,
                        onAction = { id, value -> openHostId = id; action = value },
                    )
                }
                if (selected == null && state.pairedTargets.isNotEmpty()) Caption(stringResource(R.string.connection_choose_target))
                if (otherComputers.isNotEmpty()) {
                    ComputerGroup(
                        R.string.connection_other_computers, otherComputers, selected = false,
                        state, canConnect, onSelect, onConnect,
                        onAction = { id, value -> openHostId = id; action = value },
                    )
                }
                if (canConnect && state.issue != ClientIssue.LOCAL_NETWORK_PERMISSION && state.pairedTargets.size < 8) {
                    Button(
                        onClick = { adding = true },
                        modifier = Modifier.fillMaxWidth().border(1.dp, colors.primary, CircleShape).testTag("add-computer"),
                        minHeight = 48.dp, cornerRadius = 100.dp,
                        colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = colors.primary),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(SayInIcon.Plus.vector, null, Modifier.size(20.dp), tint = colors.primary)
                            Text(stringResource(R.string.connection_pair_new_computer), color = colors.primary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (!state.storageHealthy) Notice(stringResource(R.string.error_storage), SayInIcon.Alert)
                if (state.connection == Connection.LOADING) Caption(stringResource(R.string.loading_storage))
                if (!pairInProgress && selected != null && state.connection == Connection.ONLINE && !state.ready) {
                    Notice(stringResource(connectionHelpText(state.connectionPresentation)), SayInIcon.Alert)
                }
                if (!showPairing) maintenance()
            }
        }
    }
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        title = stringResource(R.string.connection_add_computer),
        show = showPairing,
        allowDismiss = !pairing && !state.replacingPair,
        onDismissRequest = { adding = false },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pairing || state.pairingRecoveryPending) {
                Text(stringResource(connectionText(state.connection)), fontWeight = FontWeight.SemiBold)
                Caption(stringResource(connectionHelpText(state.connectionPresentation)))
                if (state.pairingRecoveryPending && !state.busy) Action(R.string.connection_retry_pairing, onClick = onRetryPairing)
            } else if (!state.replacingPair) {
                Caption(stringResource(R.string.connect_step_open))
            }
            ConnectionActions(state, onScan, onPair, {
                adding = false
                onCancel()
            }, { _, _ -> }, {}, addingOnly = true)
            if (state.issue == ClientIssue.CONNECTION) Notice(stringResource(R.string.error_connection), SayInIcon.Alert)
            maintenance()
        }
    }
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        title = stringResource(when (action) {
            ComputerAction.Edit -> R.string.connection_edit_computer
            ComputerAction.Details -> R.string.connection_device_details
            ComputerAction.Unpair -> R.string.unpair_title
        }),
        show = openHost != null,
        onDismissRequest = {
            openHostId = null
            completedId?.let(onAcknowledge)
        },
    ) {
        if (openHost != null) key(openHost.hostId, action) {
            val close = {
                openHostId = null
                if (completedId == openHost.hostId) onAcknowledge(openHost.hostId)
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (action) {
                    ComputerAction.Edit -> ComputerEditor(openHost, selected, completedId == openHost.hostId, close) { alias, setTarget ->
                        onRename(openHost.hostId, alias)
                        if (setTarget) onSelect(openHost.hostId)
                        close()
                    }
                    ComputerAction.Details -> {
                        var editingAddress by remember { mutableStateOf(false) }
                        var endpoint by remember { mutableStateOf(TextFieldValue("${openHost.address}:${openHost.port}")) }
                        ComputerIdentity(openHost)
                        if (openHost.alias.isNotEmpty()) Caption(stringResource(R.string.connection_device_alias, openHost.alias))
                        Text(stringResource(R.string.connection_endpoint, openHost.address, openHost.port))
                        if (editingAddress) {
                            EndpointField(endpoint) { endpoint = it }
                            val address = parseComputerAddress(endpoint.text)
                            Action(R.string.connection_save_address, primary = true, enabled = address != null) {
                                if (address != null) onUpdateAddress(openHost.hostId, address.first, address.second.toString())
                                editingAddress = false
                            }
                        } else {
                            Action(R.string.connection_update_address) { editingAddress = true }
                            if (openHost.hostId == selected?.hostId && !state.busy && !state.discovering) {
                                Action(if (state.pairingRejected) R.string.connection_repair else R.string.connection_replace_pairing) {
                                    close()
                                    onReplace(openHost.hostId)
                                }
                            }
                        }
                    }
                    ComputerAction.Unpair -> {
                        Text(openHost.displayName, fontWeight = FontWeight.SemiBold)
                        Caption(stringResource(R.string.connection_device_short_id, openHost.shortId))
                        Caption(stringResource(R.string.unpair_message))
                        if (openHost.hostId == selected?.hostId && state.pairedTargets.size > 1) {
                            Caption(stringResource(R.string.connection_choose_target))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(stringResource(R.string.keep_computer), close, Modifier.weight(1f), minHeight = 48.dp)
                            val dark = colors.background.luminance() < .5f
                            TextButton(stringResource(R.string.unpair_computer), { onForget(openHost.hostId); close() },
                                Modifier.weight(1f).testTag("unpair-confirm"), minHeight = 48.dp,
                                colors = ButtonDefaults.textButtonColors(
                                    color = if (dark) YuePalette.ErrorContainerDark else YuePalette.ErrorContainerLight,
                                    textColor = if (dark) YuePalette.ErrorDark else YuePalette.ErrorLight))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComputerGroup(
    title: Int,
    computers: List<PairedTarget>,
    selected: Boolean,
    state: ClientState,
    canConnect: Boolean,
    onSelect: (String) -> Unit,
    onConnect: (String) -> Unit,
    onAction: (String, ComputerAction) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val warning = if (dark) YuePalette.WarningDark else YuePalette.WarningLight
    val warningFill = if (dark) YuePalette.WarningContainerDark else YuePalette.WarningContainerLight
    val offline = selected && state.connection == Connection.OFFLINE && !state.discovering
    val outline = if (offline) lerp(colors.surface, warning, .48f) else colors.primary
    val shape = RoundedCornerShape(24.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), Modifier.padding(start = 8.dp).semantics { heading() },
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceSecondary)
        Card(
            modifier = if (selected) Modifier.fillMaxWidth().border(1.dp, outline, shape) else Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            insideMargin = PaddingValues(horizontal = 12.dp),
            colors = CardDefaults.defaultColors(color = colors.surface, contentColor = colors.onSurface),
        ) {
            computers.forEachIndexed { index, computer ->
                key(computer.hostId) {
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp))
                    val connection = when {
                        selected && state.discovering -> Connection.CONNECTING
                        selected -> state.connection
                        computer.hostId == state.secondaryHostId -> state.secondaryConnection
                        else -> null
                    }
                    ComputerRow(
                        computer, selected, connection, canConnect,
                        manageEnabled = state.storageHealthy && !state.pairingRecoveryPending &&
                            !state.replacingPair && state.connection !in setOf(Connection.PAIRING, Connection.APPROVAL),
                        connectPermitted = state.issue != ClientIssue.LOCAL_NETWORK_PERMISSION,
                        pairingRejected = selected && state.pairingRejected,
                        warning, warningFill,
                        onSelect = { onSelect(computer.hostId) },
                        onConnect = { onConnect(computer.hostId) },
                        onAction = { onAction(computer.hostId, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ComputerRow(
    computer: PairedTarget,
    selected: Boolean,
    connection: Connection?,
    canConnect: Boolean,
    manageEnabled: Boolean,
    connectPermitted: Boolean,
    pairingRejected: Boolean,
    warning: Color,
    warningFill: Color,
    onSelect: () -> Unit,
    onConnect: () -> Unit,
    onAction: (ComputerAction) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val connected = connection == Connection.ONLINE
    val offline = connection == Connection.OFFLINE
    val status = when (connection) {
        Connection.OFFLINE -> if (pairingRejected) R.string.connection_pairing_rejected else R.string.connection_status_offline
        null -> R.string.connection_waiting_to_connect
        else -> connectionText(connection)
    }
    val primaryFill = colors.primary.copy(alpha = .12f)
    val tone = when {
        connected -> if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight
        offline -> warning
        else -> colors.onSurfaceSecondary
    }
    val identity = if (selected) Modifier else Modifier.selectable(
        selected = false, enabled = canConnect, role = Role.Button, onClick = onSelect,
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 65.dp).testTag("computer-${computer.hostId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 64.dp).then(identity).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val iconColor = when {
                !selected -> colors.onSurfaceSecondary
                offline -> warning
                else -> colors.primary
            }
            val iconFill = when {
                !selected -> colors.surfaceContainer
                offline -> warningFill
                else -> primaryFill
            }
            val icon = when (computer.kind) {
                ComputerKind.Laptop -> SayInIcon.Laptop
                ComputerKind.Tablet -> SayInIcon.Tablet
                else -> SayInIcon.Computer
            }
            Box(Modifier.size(36.dp).background(iconFill, if (selected) RoundedCornerShape(12.dp) else CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(icon.vector, null, Modifier.size(20.dp).testTag("computer-icon-${computer.hostId}-${icon.name}"), tint = iconColor)
                if (selected) {
                    Box(Modifier.align(Alignment.BottomEnd).offset(x = 1.dp, y = 1.dp).size(12.dp)
                        .background(tone, CircleShape).border(2.dp, colors.surface, CircleShape)
                        .testTag("computer-status-dot-${computer.hostId}"))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(computer.displayName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!selected) Box(Modifier.size(6.dp).background(tone, CircleShape))
                    Text(stringResource(status), fontSize = 12.sp, color = tone)
                }
            }
        }
        val actionLabel = when {
            connected && !selected -> R.string.connection_use_computer
            offline && !pairingRejected && connectPermitted -> R.string.reconnect
            connection == null && !selected && connectPermitted -> R.string.connection_connect_computer
            else -> null
        }
        if (canConnect && actionLabel != null) {
            val pillFill = when {
                offline -> warningFill
                connected -> lerp(colors.surface, colors.primary, if (dark) .24f else .11f)
                dark -> YuePalette.Neutral850
                else -> YuePalette.Neutral200
            }
            val pillInk = when {
                offline -> warning
                connected -> lerp(colors.primary, colors.onSurface, if (dark) .5f else .27f)
                else -> colors.onSurface
            }
            Button(
                onClick = if (connected) onSelect else onConnect,
                modifier = Modifier.testTag("computer-${if (connected) "use" else "connect"}-${computer.hostId}"),
                minHeight = 48.dp, cornerRadius = 24.dp,
                insideMargin = PaddingValues(0.dp),
                colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = pillInk),
            ) {
                Box(
                    Modifier.sizeIn(minWidth = 54.dp, minHeight = 32.dp)
                        .background(pillFill, CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(actionLabel), color = pillInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (manageEnabled) WindowIconDropdownMenu(
            DropdownEntry(listOf(
                DropdownItem(stringResource(R.string.connection_edit_computer), onClick = { onAction(ComputerAction.Edit) }),
                DropdownItem(stringResource(R.string.connection_device_details), onClick = { onAction(ComputerAction.Details) }),
                DropdownItem(stringResource(R.string.unpair_computer), onClick = { onAction(ComputerAction.Unpair) }),
            )),
            Modifier.size(48.dp).testTag("computer-more-${computer.hostId}"), minHeight = 48.dp, minWidth = 48.dp,
        ) {
            Icon(SayInIcon.More.vector, stringResource(R.string.connection_device_more, computer.displayName), Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ComputerIdentity(computer: PairedTarget) {
    Panel {
        Caption(stringResource(R.string.connection_device_system_name))
        Text(computer.systemName ?: stringResource(R.string.connection_device_unknown_name))
        Caption(stringResource(R.string.connection_device_id))
        Text(computer.hostId, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}

@Composable
private fun ComputerEditor(computer: PairedTarget, selected: PairedTarget?, newlyPaired: Boolean,
    onDismiss: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var alias by rememberSaveable { mutableStateOf(computer.alias) }
    var setTarget by rememberSaveable { mutableStateOf(false) }
    if (newlyPaired) Text(stringResource(R.string.connection_pairing_completed), fontWeight = FontWeight.SemiBold)
    ComputerIdentity(computer)
    TextField(alias, { if (it.length <= 40 && it.none(Char::isISOControl)) alias = it },
        Modifier.fillMaxWidth().testTag("computer-alias"), label = stringResource(R.string.connection_device_alias_label), singleLine = true)
    Caption(stringResource(R.string.connection_device_alias_hint))
    if (selected?.hostId == computer.hostId) {
        Caption(stringResource(R.string.connection_current_target))
    } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(setTarget, role = Role.Checkbox) { setTarget = it },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(androidx.compose.ui.state.ToggleableState(setTarget), onClick = null)
            Text(stringResource(R.string.connection_make_target))
        }
        if (selected != null) Caption(stringResource(R.string.connection_target_name, selected.displayName))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(stringResource(if (newlyPaired) R.string.connection_setup_later else android.R.string.cancel),
            onDismiss, Modifier.weight(1f), minHeight = 48.dp)
        TextButton(stringResource(R.string.connection_save_computer), { onSave(alias.trim(), setTarget) },
            Modifier.weight(1f).testTag("save-computer"), minHeight = 48.dp, colors = ButtonDefaults.textButtonColorsPrimary())
    }
}
