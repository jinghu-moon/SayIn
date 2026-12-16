package seeyuer.sayin.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.R
import seeyuer.miuix.component.LocalToastHostState
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastTone
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.localNetworkPermitted
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.ui.ConnectionPresentation
import seeyuer.sayin.ui.connectionHelpText
import seeyuer.sayin.ui.connectionPresentation
import seeyuer.sayin.ui.connectionStatusText
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class DiagnosticPermissions(val overlay: Boolean, val notifications: Boolean, val localNetwork: Boolean?) {
    companion object {
        fun read(context: Context) = DiagnosticPermissions(
            Settings.canDrawOverlays(context),
            NotificationManagerCompat.from(context).areNotificationsEnabled(),
            if (Build.VERSION.SDK_INT >= 37) context.localNetworkPermitted() else null,
        )
    }
}

@Composable
internal fun DiagnosticsPage(state: ClientState, modifier: Modifier, scroll: ScrollState) {
    val context = LocalContext.current
    val toasts = LocalToastHostState.current
    val settingsUnavailable = stringResource(R.string.settings_storage_system_unavailable)
    val copyFailed = stringResource(R.string.history_copy_failed)
    fun openSystemSettings(action: String) {
        if (!context.openDiagnosticSettings(action)) {
            toasts?.show(ToastData(settingsUnavailable,
                ToastTone.Danger, dedupeKey = "system-settings-unavailable"))
        }
    }
    var permissions by remember(context) { mutableStateOf(DiagnosticPermissions.read(context)) }
    LifecycleResumeEffect(context) {
        permissions = DiagnosticPermissions.read(context)
        onPauseOrDispose {}
    }
    var copyConfirmation by remember { mutableIntStateOf(0) }
    val copied = copyConfirmation != 0
    LaunchedEffect(copyConfirmation) {
        if (copied) {
            delay(2000)
            copyConfirmation = 0
        }
    }

    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val success = if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight
    val successBackground = if (dark) YuePalette.SuccessContainerDark else success.copy(alpha = .12f)
    val warning = warningColor()
    val warningBackground = if (dark) YuePalette.WarningContainerDark else YuePalette.WarningContainerLight
    val attentionCount = listOf(!state.storageHealthy, permissions.localNetwork == false).count { it }
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val device = "${Build.MANUFACTURER} ${Build.MODEL}"
    val androidVersion = stringResource(R.string.settings_diagnostics_android_version, Build.VERSION.RELEASE, Build.VERSION.SDK_INT)

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (attentionCount > 0) {
                DiagnosticSection(stringResource(R.string.settings_diagnostics_attention, attentionCount)) {
                    if (!state.storageHealthy) {
                        DiagnosticStatusRow(
                            SayInIcon.Database, stringResource(R.string.connection_status_storage),
                            stringResource(R.string.error_storage), warning, warningBackground,
                        )
                    }
                    if (permissions.localNetwork == false) {
                        if (!state.storageHealthy) HorizontalDivider(Modifier.padding(start = 68.dp))
                        DiagnosticStatusRow(
                            SayInIcon.Wifi, stringResource(R.string.settings_diagnostics_local_network),
                            stringResource(R.string.settings_diagnostics_network_summary), warning, warningBackground,
                            onOpen = { openSystemSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) },
                        )
                    }
                }
            } else if (state.ready) {
                DiagnosticSection(stringResource(R.string.settings_diagnostics_state)) {
                    DiagnosticStatusRow(
                        SayInIcon.Check, stringResource(R.string.settings_diagnostics_normal),
                        stringResource(R.string.settings_diagnostics_normal_summary), success, successBackground,
                    )
                }
            }
            DiagnosticSection(stringResource(R.string.settings_diagnostics_connection)) {
                DiagnosticConnectionCard(state, success, successBackground)
            }
            DiagnosticSection(stringResource(R.string.settings_diagnostics_app)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DiagnosticField(R.string.settings_diagnostics_version, BuildConfig.VERSION_NAME, Modifier.weight(1f), BuildConfig.BUILD_TYPE)
                        DiagnosticField(R.string.settings_diagnostics_locale, locale, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DiagnosticField(R.string.settings_diagnostics_android, androidVersion, Modifier.weight(1f))
                        DiagnosticField(R.string.settings_diagnostics_device, device, Modifier.weight(1f))
                    }
                }
            }
            if (!permissions.overlay || !permissions.notifications) {
                DiagnosticSection(stringResource(R.string.settings_diagnostics_optional_permissions)) {
                    if (!permissions.overlay) {
                        DiagnosticStatusRow(
                            SayInIcon.Phone, stringResource(R.string.settings_diagnostics_overlay),
                            stringResource(R.string.settings_diagnostics_overlay_summary), warning, warningBackground,
                            onOpen = { openSystemSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) },
                        )
                    }
                    if (!permissions.notifications) {
                        if (!permissions.overlay) HorizontalDivider(Modifier.padding(start = 68.dp))
                        DiagnosticStatusRow(
                            SayInIcon.Alert, stringResource(R.string.settings_diagnostics_notification),
                            stringResource(R.string.settings_diagnostics_notification_summary), warning, warningBackground,
                            onOpen = { openSystemSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS) },
                        )
                    }
                }
            }
        }
        val copyLabel = stringResource(R.string.settings_diagnostics_copy)
        Button(
            onClick = {
                val text = context.diagnosticsText(state, DiagnosticPermissions.read(context), locale, androidVersion, device)
                val successCopy = runCatching {
                    checkNotNull(context.getSystemService(ClipboardManager::class.java))
                        .setPrimaryClip(ClipData.newPlainText(copyLabel, text))
                }.isSuccess
                if (successCopy) copyConfirmation++ else
                    toasts?.show(ToastData(copyFailed, ToastTone.Danger,
                        dedupeKey = "diagnostics-copy-failed"))
            },
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp)
                .testTag("diagnostics-copy").semantics { liveRegion = LiveRegionMode.Polite },
            minHeight = 56.dp, cornerRadius = 28.dp,
            colors = if (copied) ButtonDefaults.buttonColors(color = successBackground, contentColor = success)
            else ButtonDefaults.buttonColorsPrimary(),
        ) {
            Icon((if (copied) SayInIcon.Check else SayInIcon.Copy).vector, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (copied) stringResource(R.string.settings_diagnostics_copied) else copyLabel, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DiagnosticConnectionCard(state: ClientState, success: Color, successBackground: Color) {
    val colors = MiuixTheme.colorScheme
    val presentation = state.connectionPresentation
    val online = state.connection == Connection.ONLINE
    val address = state.address.takeIf { it.isNotBlank() }
    val computer = state.pairedTargets.firstOrNull { it.hostId == state.selectedHostId }
    val name = computer?.alias?.takeIf { it.isNotBlank() } ?: computer?.systemName?.takeIf { it.isNotBlank() }
    val target = state.foregroundApplication?.name?.takeIf { online && it.isNotBlank() }
    val statusLabel = when {
        online -> R.string.connection_status_connected
        presentation == ConnectionPresentation.Offline && !state.discovering -> R.string.connection_status_offline
        else -> connectionStatusText(state)
    }
    val showDetails = presentation !in setOf(
        ConnectionPresentation.Ready, ConnectionPresentation.Storage, ConnectionPresentation.Permission,
    )

    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DiagnosticIcon(SayInIcon.Computer, colors.primary, colors.primary.copy(alpha = .12f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name ?: address ?: stringResource(R.string.settings_diagnostics_computer), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (name != null && address != null) Text(address, fontSize = 12.sp, color = colors.onSurfaceSecondary)
                if (target != null) Text(
                    stringResource(R.string.settings_diagnostics_target_summary, target),
                    fontSize = 12.sp, color = colors.onSurfaceSecondary,
                )
            }
            DiagnosticChip(
                stringResource(statusLabel),
                if (online) success else colors.onSurfaceSecondary,
                if (online) successBackground else colors.surfaceContainerHigh,
                dot = true,
                modifier = Modifier.widthIn(max = 112.dp),
            )
        }
        if (showDetails) {
            if (online) {
                DiagnosticChip(stringResource(connectionStatusText(state)), warningColor(), warningColor().copy(alpha = .13f))
            }
            Text(stringResource(connectionHelpText(presentation)), fontSize = 13.sp, color = colors.onSurfaceSecondary)
        }
    }
}

@Composable
private fun DiagnosticSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp), cornerRadius = 22.dp) {
            Column(content = content)
        }
    }
}

@Composable
private fun DiagnosticStatusRow(
    icon: SayInIcon,
    title: String,
    description: String,
    tint: Color,
    background: Color,
    onOpen: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DiagnosticIcon(icon, tint, background)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(description, fontSize = 12.sp, color = colors.onSurfaceSecondary)
        }
        if (onOpen != null) {
            Box(
                Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(CircleShape).clickable(role = Role.Button, onClick = onOpen),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.heightIn(min = 32.dp).background(colors.primary.copy(alpha = .12f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.settings_diagnostics_enable),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticIcon(icon: SayInIcon, tint: Color, background: Color) {
    Box(Modifier.size(42.dp).background(background, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(icon.vector, null, Modifier.size(22.dp), tint = tint)
    }
}

@Composable
private fun DiagnosticChip(text: String, color: Color, background: Color, dot: Boolean = false, modifier: Modifier = Modifier) {
    Row(
        modifier.background(background, CircleShape).padding(horizontal = 9.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) Box(Modifier.size(6.dp).background(color, CircleShape))
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = color)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticField(label: Int, value: String, modifier: Modifier, badge: String? = null) {
    val colors = MiuixTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(label), fontSize = 12.sp, color = colors.onSurfaceSecondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(value, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (badge != null) DiagnosticChip(badge, colors.onSurface, colors.surfaceContainerHigh)
        }
    }
}

private fun Context.openDiagnosticSettings(action: String): Boolean {
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    val intent = when (action) {
        Settings.ACTION_APP_NOTIFICATION_SETTINGS -> Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION -> Intent(action, appDetails.data)
        else -> appDetails
    }
    return runCatching { startActivity(intent) }.isSuccess ||
        (intent !== appDetails && runCatching { startActivity(appDetails) }.isSuccess)
}

private fun Context.diagnosticsText(
    state: ClientState,
    permissions: DiagnosticPermissions,
    locale: String,
    androidVersion: String,
    device: String,
): String = buildString {
    fun field(label: Int, value: String) { appendLine("${getString(label)}: $value") }
    fun boolean(value: Boolean) = getString(if (value) R.string.settings_diagnostics_true else R.string.settings_diagnostics_false)
    fun permission(value: Boolean?) = getString(when (value) {
        true -> R.string.settings_diagnostics_yes
        false -> R.string.settings_diagnostics_no
        null -> R.string.settings_diagnostics_na
    })
    val none = getString(R.string.settings_diagnostics_none)
    field(R.string.settings_diagnostics_version, BuildConfig.VERSION_NAME)
    field(R.string.settings_diagnostics_build, BuildConfig.BUILD_TYPE)
    field(R.string.settings_diagnostics_android, androidVersion)
    field(R.string.settings_diagnostics_device, device)
    field(R.string.settings_diagnostics_locale, locale)
    appendLine()
    field(R.string.settings_diagnostics_state, state.connection.name)
    field(R.string.settings_diagnostics_target, state.foregroundApplication?.name?.ifBlank { none } ?: none)
    field(R.string.settings_diagnostics_computer, state.address.ifBlank { none })
    field(R.string.settings_diagnostics_active, boolean(state.active))
    field(R.string.settings_diagnostics_paused, boolean(state.paused))
    field(R.string.settings_diagnostics_storage, getString(
        if (state.storageHealthy) R.string.settings_diagnostics_healthy else R.string.settings_diagnostics_unhealthy,
    ))
    appendLine()
    field(R.string.settings_diagnostics_overlay, permission(permissions.overlay))
    field(R.string.settings_diagnostics_notification, permission(permissions.notifications))
    field(R.string.settings_diagnostics_local_network, permission(permissions.localNetwork))
}
