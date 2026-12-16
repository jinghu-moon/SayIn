package seeyuer.sayin.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.R
import seeyuer.miuix.component.LocalToastHostState
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastTone
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AboutPage(
    onOpenHelp: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier,
    scroll: ScrollState,
) {
    val toasts = LocalToastHostState.current
    val linkUnavailable = stringResource(R.string.open_link_unavailable)
    val uriHandler = LocalUriHandler.current
    Column(modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 16.dp)) {
        AboutBrand(Modifier.fillMaxWidth().padding(top = 40.dp, bottom = 32.dp))
        Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
            AboutLink(R.string.settings_about_help, SayInIcon.HelpCircle, onClick = onOpenHelp)
            AboutLinkDivider()
            AboutLink(R.string.settings_about_homepage, SayInIcon.World, external = true) {
                try {
                    uriHandler.openUri("https://github.com/jinghu-moon/SayIn")
                } catch (_: IllegalArgumentException) {
                    toasts?.show(ToastData(linkUnavailable, ToastTone.Danger,
                        dedupeKey = "open-link-unavailable"))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
            AboutLink(R.string.settings_about_licenses, SayInIcon.Scale,
                summary = R.string.settings_about_licenses_summary, onClick = onOpenLicenses)
            AboutLinkDivider()
            AboutLink(R.string.settings_about_diagnostics, SayInIcon.Activity,
                summary = R.string.settings_about_diagnostics_summary, onClick = onOpenDiagnostics)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AboutBrand(modifier: Modifier) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painterResource(R.drawable.sayin_brand),
            contentDescription = null,
            modifier = Modifier.size(92.dp).dropShadow(
                RoundedCornerShape(25.dp),
                Shadow(radius = 14.dp, color = Color.Black.copy(alpha = if (dark) .35f else .10f), offset = DpOffset(0.dp, 6.dp)),
            ),
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.app_name), fontSize = 30.sp, fontWeight = FontWeight.Bold,
            color = colors.onBackground, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AboutBadge(stringResource(R.string.settings_about_summary, BuildConfig.VERSION_NAME),
                if (dark) YuePalette.Neutral800 else YuePalette.Neutral200, colors.onBackground)
            if (BuildConfig.DEBUG) {
                AboutBadge(stringResource(R.string.settings_debug_build),
                    if (dark) YuePalette.WarningContainerDark else YuePalette.WarningContainerLight, warningColor())
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.settings_about_tagline), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = colors.onBackground, textAlign = TextAlign.Center)
            Text(stringResource(R.string.settings_about_description), fontSize = 13.sp, color = colors.onSurfaceSecondary,
                textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AboutBadge(text: String, background: Color, foreground: Color) {
    Text(text, Modifier.background(background, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = foreground, textAlign = TextAlign.Center)
}

@Composable
private fun AboutLink(
    @StringRes title: Int,
    icon: SayInIcon,
    @StringRes summary: Int? = null,
    external: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).background(if (dark) YuePalette.Neutral800 else YuePalette.Neutral200, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon.vector, null, Modifier.size(19.dp), tint = if (dark) colors.onSurface else YuePalette.Neutral700)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(title), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (summary != null) Text(stringResource(summary), fontSize = 12.sp, color = colors.onSurfaceSecondary)
        }
        val arrow = if (external) SayInIcon.ArrowUpRight else SayInIcon.ChevronRight
        val rotation = if (!external && LocalLayoutDirection.current == LayoutDirection.Rtl) 180f else 0f
        Icon(arrow.vector, null, Modifier.size(16.dp).rotate(rotation), tint = colors.onSurfaceSecondary)
    }
}

@Composable
private fun AboutLinkDivider() {
    HorizontalDivider(Modifier.padding(start = 64.dp, end = 16.dp))
}
