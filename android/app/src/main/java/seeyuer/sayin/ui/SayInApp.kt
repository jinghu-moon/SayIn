package seeyuer.sayin.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
import androidx.core.app.ActivityCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.journeyapps.barcodescanner.ScanContract
import java.util.UUID
import seeyuer.sayin.R
import seeyuer.sayin.ui.settings.SettingsRoute
import seeyuer.sayin.data.ClientIssue
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.receptionScope
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField

@Composable
internal fun SayInApp(quick: Boolean = false, onExpand: (SettingsRoute?) -> Unit = {}, onDismiss: () -> Unit = {},
    openSettings: SettingsRoute? = null, entryVersion: Int = 0, autoRecordVersion: Int = 0,
    sharedImage: android.net.Uri? = null, sharedText: String? = null, shareVersion: Int = 0,
) {
    val context = LocalContext.current
    val application = context.applicationContext as seeyuer.sayin.SayInApplication
    val model = application.model
    val repository = model.repository
    val state by repository.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    val speaking = model.speaking
    val uiLanguageTags = androidx.compose.ui.platform.LocalConfiguration.current.locales.toLanguageTags()
    LaunchedEffect(uiLanguageTags) { speaking.uiLanguageChanged(uiLanguageTags) }
    val foregroundOwner = remember { Any() }
    val activity = LocalActivity.current
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var cameraDenied by rememberSaveable { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun networkGranted(): Boolean = Build.VERSION.SDK_INT < 37 || ContextCompat.checkSelfPermission(context,
        Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    val networkPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingAction
        pendingAction = null
        permissionDenied = !granted
        if (granted) { model.foreground(foregroundOwner, true); action?.invoke() }
    }
    fun withNetwork(action: () -> Unit) {
        if (networkGranted()) { model.foreground(foregroundOwner, true); action() }
        else if (Build.VERSION.SDK_INT >= 37) { pendingAction = action; networkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
    }
    val prompt = stringResource(R.string.scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { value -> withNetwork { repository.pairQr(value) } }
    }
    fun launchScanner() {
        cameraDenied = false
        scanner.launch(pairingScanOptions(prompt))
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraDenied = !granted
        if (granted) launchScanner()
    }
    DisposableEffect(lifecycle, repository) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (networkGranted()) permissionDenied = false
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cameraDenied = false
                    model.foreground(foregroundOwner, true)
                }
                Lifecycle.Event.ON_STOP -> model.foreground(foregroundOwner, false)
                else -> Unit
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        model.foreground(foregroundOwner, lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycle.lifecycle.removeObserver(observer); model.foreground(foregroundOwner, false) }
    }
    val scan = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) launchScanner()
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }
    val pair: (String, String, String) -> Unit = { address, port, code ->
        withNetwork { repository.pairCode(address, port, code) }
    }
    val maintenance: @Composable () -> Unit = {
        state.issue?.takeIf { it !in setOf(ClientIssue.STORAGE, ClientIssue.CONNECTION, ClientIssue.LOCAL_NETWORK_PERMISSION,
            ClientIssue.PAIRING_REJECTED) }
            ?.let { Notice(stringResource(issueText(it)), SayInIcon.Alert) }
        if (permissionDenied || state.issue == ClientIssue.LOCAL_NETWORK_PERMISSION) {
            PermissionRecovery(R.string.network_permission_denied, R.string.connect_allow_network,
                permanent = permissionDenied && activity != null && Build.VERSION.SDK_INT >= 37 &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_LOCAL_NETWORK),
                onRequest = { withNetwork {} }, onSettings = {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")))
                })
        }
        if (cameraDenied && !state.busy) PermissionRecovery(R.string.camera_permission_denied, R.string.connect_camera_retry,
            permanent = activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA),
            onRequest = { cameraPermission.launch(Manifest.permission.CAMERA) }, onSettings = {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")))
            })
    }
    SayInContent(
        state = state,
        session = speaking,
        phrases = application.phrases,
        onSend = model::send,
        onSendSelection = model::sendSelection,
        clearTargetRepository = repository,
        cloudSettings = application.cloudSettings,
        quick = quick, onExpand = onExpand, onDismiss = onDismiss, openSettings = openSettings, entryVersion = entryVersion,
        autoRecordVersion = autoRecordVersion,
        sharedImage = sharedImage, sharedText = sharedText, shareVersion = shareVersion,
        onReconnect = { withNetwork(repository::connect) },
        onHistoryAction = repository::action,
        onHideHistory = repository::hideHistory,
        onCleanupHistory = repository::cleanupHistory,
        loadHistoryImage = repository::historyImage,
        loadDraftImage = repository::draftImage,
        loadEditorImage = repository::editorImage,
        onSelectImage = repository::selectImages,
        onChangeImageSelection = repository::changeImageSelection,
        onSendImage = repository::sendImage,
        onCancelImage = repository::cancelImage,
        connectionPage = {
            MobileConnectionPage(
                state,
                onSelect = { id -> withNetwork { repository.selectHost(id) } },
                onConnect = { id -> withNetwork { repository.connectHost(id) } },
                onRename = repository::renameHost,
                onForget = { repository.forget(it) },
                onAcknowledge = repository::acknowledgePairing,
                onRetryPairing = { withNetwork(repository::connect) },
                onScan = scan,
                onPair = pair,
                onCancel = repository::cancelPairing,
                onUpdateAddress = { id, address, port -> withNetwork { repository.updateAddress(address, port, id) } },
                onReplace = { id -> withNetwork { repository.prepareReplacement(id) } },
                maintenance = maintenance,
            )
        },
        connectionActions = { pairedHelp, replace ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ConnectionActions(state,
                    onScan = scan,
                    onPair = pair,
                    onCancel = repository::cancelPairing,
                    onUpdateAddress = { address, port -> withNetwork { repository.updateAddress(address, port) } },
                    onForget = { repository.forget() },
                    onSelectHost = { hostId -> withNetwork { repository.selectHost(hostId) } },
                    onReplace = {
                        val hostId = state.selectedHostId
                        replace { withNetwork { repository.prepareReplacement(hostId) } }
                    },
                    pairedHelp = pairedHelp)
                maintenance()
            }
        },
    )
}

@Composable
internal fun Action(label: Int, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val icon = when (label) {
        R.string.scan_qr -> SayInIcon.Scan
        R.string.send_to_computer -> SayInIcon.Send
        R.string.reconnect -> SayInIcon.Wifi
        R.string.mobile_connect_action -> SayInIcon.Computer
        else -> null
    }
    Button(onClick, Modifier.fillMaxWidth(), enabled = enabled, minHeight = 48.dp,
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            icon?.let { Icon(it.vector, null, Modifier.size(20.dp)) }
            Text(stringResource(label))
        }
    }
}

internal fun connectionText(value: Connection): Int = when (value) {
    Connection.LOADING -> R.string.loading_storage
    Connection.OFFLINE -> R.string.connection_offline
    Connection.CONNECTING -> R.string.connecting
    Connection.PAIRING -> R.string.pairing
    Connection.APPROVAL -> R.string.waiting_approval
    Connection.ONLINE -> R.string.connected
}
internal fun issueText(value: ClientIssue): Int = when (value) {
    ClientIssue.INVALID_PAIRING -> R.string.error_pairing
    ClientIssue.PAIRING_REJECTED -> R.string.connection_pairing_rejected_help
    ClientIssue.PAIRING_BUSY -> R.string.v3_error_pairing_busy
    ClientIssue.PAIR_ALREADY_EXISTS -> R.string.v3_error_pair_already_exists
    ClientIssue.PAIR_REPLACE_BLOCKED -> R.string.v3_error_pair_replace_blocked
    ClientIssue.CONNECTION -> R.string.error_connection
    ClientIssue.CONNECTION_SLOT_BUSY -> R.string.connection_slot_busy
    ClientIssue.STORAGE -> R.string.error_storage
    ClientIssue.INVALID_TEXT -> R.string.error_text
    ClientIssue.QUOTA -> R.string.error_quota
    ClientIssue.NOT_READY -> R.string.error_not_ready
    ClientIssue.PROTOCOL -> R.string.error_protocol
    ClientIssue.VERSION_MISMATCH -> R.string.v3_error_version_mismatch
    ClientIssue.LOCAL_NETWORK_PERMISSION -> R.string.network_permission_denied
    ClientIssue.DISCOVERY -> R.string.error_discovery
    ClientIssue.CANDIDATE_CONNECTION -> R.string.error_candidate_connection
    ClientIssue.TLS_REQUIRED -> R.string.error_tls
}
internal fun imageDeliveryFailure(reason: String?): Int? = when (reason) {
    "image_export_failed" -> R.string.image_export_failed
    "image_saved_path_unavailable" -> R.string.image_saved_path_unavailable
    "image_saved_paste_unavailable" -> R.string.image_saved_paste_unavailable
    else -> null
}


internal fun receiptCause(reason: String?): Int? = when (reason) {
        "receiver_focused" -> R.string.receipt_receiver_focused
        "target_missing" -> R.string.receipt_target_missing
        "elevated_target" -> R.string.receipt_elevated_target
        "modifier_held" -> R.string.receipt_modifier_held
        "session_unavailable" -> R.string.receipt_session_unavailable
        "automatic_target_changed" -> R.string.receipt_automatic_target_changed
        else -> null
}

/** Permission recovery never forgets a host or starts a new pairing implicitly. */
@Composable
internal fun PermissionRecovery(message: Int, request: Int, permanent: Boolean, onRequest: () -> Unit, onSettings: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Notice(stringResource(message), SayInIcon.Shield)
        Action(if (permanent) R.string.connect_open_settings else request, primary = true,
            onClick = if (permanent) onSettings else onRequest)
    }
}
