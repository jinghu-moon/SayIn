package seeyuer.sayin.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** One close affordance for every bottom sheet: 48dp target, 22dp icon, no background. */
@Composable
internal fun SheetCloseButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick, modifier.size(48.dp)) {
        Icon(
            VoiceLinkIcon.Close.vector,
            contentDescription,
            Modifier.size(22.dp),
            tint = MiuixTheme.colorScheme.onSurfaceSecondary,
        )
    }
}

/**
 * Keeps the last non-null value while a sheet slides out.
 *
 * [top.yukonga.miuix.kmp.overlay.OverlayBottomSheet] keeps its popup mounted during the exit
 * animation, but the caller must keep the content mounted as well. When `show` and the content are
 * driven by the same nullable state, clearing that state removes the content in the same frame, the
 * sheet collapses, and the slide-out looks like a flicker. Reading the retained value keeps the
 * last content in place until the sheet has finished animating and is removed.
 */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { mutableStateOf(value) }
    SideEffect { if (value != null) holder.value = value }
    return holder.value
}

/**
 * Like [rememberLastNonNull], but the value may legitimately be null while the sheet is open
 * (for example the image picker with no selected image). While [visible] is true the live value is
 * returned; after it becomes false the last value seen while open is kept for the exit animation.
 */
@Composable
internal fun <T : Any> rememberSheetValue(value: T?, visible: Boolean): T? {
    var last by remember { mutableStateOf(value) }
    LaunchedEffect(value, visible) { if (visible) last = value }
    return if (visible) value else last
}
