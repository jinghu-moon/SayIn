package seeyuer.sayin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.abs

internal data class PhotoFrame(val image: ImageBitmap, val bounds: Rect?)

@Composable
internal fun FullscreenPhotoDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
        }
        content()
    }
}

internal val ImageZoomSemantics = SemanticsPropertyKey<Float>("Image zoom")

/** Visible photo bounds, expressed in physical screen pixels so a floating host can share them. */
internal fun fittedImageRect(area: Rect, image: ImageBitmap): Rect {
    val scale = minOf(area.width / image.width, area.height / image.height)
    val half = Offset(image.width * scale * .5f, image.height * scale * .5f)
    return Rect(area.center - half, area.center + half)
}

@Composable
internal fun ImageLightbox(
    image: ImageBitmap?,
    failed: Boolean,
    onDismiss: () -> Unit,
    onEdit: ((PhotoFrame) -> Unit)?,
    origin: Rect?,
    returnBounds: () -> Rect?,
    available: Boolean,
) {
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestReturnBounds by rememberUpdatedState(returnBounds)
    val scope = rememberCoroutineScope()
    var frame by remember { mutableStateOf(Rect.Zero) }
    val enter = remember { Animatable(0f) }
    var exitFrom by remember { mutableStateOf<Rect?>(null) }
    var exitTo by remember { mutableStateOf<Rect?>(null) }
    var closing by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val slideBack = remember { Animatable(0f) }
    var exitScrim by remember { mutableStateOf(1f) }
    val fit = if (image != null) fittedImageRect(frame, image) else Rect.Zero
    val latestFit by rememberUpdatedState(fit)
    val latestImage by rememberUpdatedState(image)
    val latestFrame by rememberUpdatedState(frame)
    fun dragFraction(): Float = (drag.y / (frame.height * .5f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    fun displayedRect(): Rect {
        val scale = zoom * (1f - dragFraction() * .25f)
        val half = Offset(fit.width * scale * .5f, fit.height * scale * .5f)
        val center = fit.center + offset + drag
        return Rect(center - half, center + half)
    }
    fun shownRect(): Rect = origin?.let { interpolateImageRect(it, displayedRect(), enter.value.coerceIn(0f, 1f)) } ?: displayedRect()
    fun close() {
        if (closing) return
        settling?.cancel()
        exitFrom = shownRect()
        exitTo = latestReturnBounds()
        exitScrim = enter.value.coerceIn(0f, 1f) * (1f - dragFraction() * .8f)
        closing = true
    }
    LaunchedEffect(available) { if (!available) close() }
    LaunchedEffect(frame.width > 0f, closing) {
        if (closing) {
            slideBack.animateTo(1f, spring(dampingRatio = .95f, stiffness = 480f))
            latestDismiss()
        } else if (frame.width > 0f) {
            enter.animateTo(1f, spring(dampingRatio = .95f, stiffness = 480f))
        }
    }

    FullscreenPhotoDialog(::close) {
        Box(Modifier.fillMaxSize().onPhotoScreenBounds { frame = it }.testTag("image-preview-dialog")) {
            val scrim = if (closing) (1f - slideBack.value) * exitScrim
                else enter.value * (1f - dragFraction() * .8f)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim.coerceIn(0f, 1f))))
            if (image == null) {
                if (failed) Text(stringResource(R.string.image_preview_failed), Modifier.align(Alignment.Center),
                    color = Color.White, fontSize = 13.sp)
                else CircularProgressIndicator(Modifier.align(Alignment.Center), size = 28.dp, strokeWidth = 2.dp)
            } else Image(image, stringResource(R.string.image_preview), Modifier.fillMaxSize()
                .graphicsLayer {
                    if (fit.width > 0f && fit.height > 0f) {
                        val target = if (closing) {
                            val start = exitFrom ?: fit
                            exitTo?.let { interpolateImageRect(start, it, slideBack.value) } ?: start
                        } else shownRect()
                        scaleX = target.width / fit.width
                        scaleY = target.height / fit.height
                        translationX = target.center.x - fit.center.x
                        translationY = target.center.y - fit.center.y
                        alpha = if (closing && exitTo == null) 1f - slideBack.value else if (origin == null) enter.value else 1f
                    } else alpha = 0f
                }, contentScale = ContentScale.Fit)
            Box(Modifier.fillMaxSize()
                .pointerInput(closing) {
                    if (closing) return@pointerInput
                    detectTapGestures(onDoubleTap = { point ->
                        if (latestImage == null) return@detectTapGestures
                        val previous = zoom
                        zoom = if (zoom > 1.01f) 1f else 2.2f
                        val localCenter = latestFit.center - latestFrame.topLeft
                        offset = clampLightboxPan((point - localCenter) * (1f - zoom / previous), latestFit, latestFrame, zoom)
                    })
                }
                .pointerInput(closing) {
                    if (closing) return@pointerInput
                    val closeDistance = 120.dp.toPx()
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        settling?.cancel()
                        drag = Offset.Zero
                        var total = Offset.Zero
                        var mode = LightboxGesture.Pending
                        try {
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed >= 2) {
                                    mode = LightboxGesture.Zoom
                                    drag = Offset.Zero
                                }
                                val pan = event.calculatePan()
                                total += pan
                                if (mode == LightboxGesture.Pending && total.getDistance() > viewConfiguration.touchSlop) {
                                    mode = when {
                                        zoom > 1.01f -> LightboxGesture.Zoom
                                        total.y > abs(total.x) -> LightboxGesture.Dismiss
                                        else -> LightboxGesture.Ignored
                                    }
                                }
                                when (mode) {
                                    LightboxGesture.Zoom -> {
                                        val previous = zoom
                                        zoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        if (centroid.x.isFinite() && centroid.y.isFinite()) {
                                            val pivot = centroid - (latestFit.center - latestFrame.topLeft) - offset
                                            offset = clampLightboxPan(offset + pan + pivot * (1f - zoom / previous), latestFit, latestFrame, zoom)
                                        }
                                    }
                                    LightboxGesture.Dismiss -> drag = Offset(total.x * .4f, (total.y * .8f).coerceAtLeast(0f))
                                    else -> Unit
                                }
                                if (mode == LightboxGesture.Zoom || mode == LightboxGesture.Dismiss) {
                                    event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                                }
                            } while (pressed > 0)
                            if (mode == LightboxGesture.Dismiss && drag.y >= closeDistance) close()
                        } finally {
                            if (!closing && drag != Offset.Zero) {
                                val from = drag
                                settling = scope.launch {
                                    Animatable(0f).animateTo(1f, spring(dampingRatio = .9f, stiffness = 500f)) {
                                        drag = from * (1f - value)
                                    }
                                    drag = Offset.Zero
                                }
                            }
                        }
                    }
                }.semantics { this[ImageZoomSemantics] = zoom }.testTag("image-lightbox-gestures"))
            IconButton(::close, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).size(48.dp), enabled = !closing) {
                Icon(VoiceLinkIcon.Close.vector, stringResource(R.string.image_close), Modifier.size(24.dp), tint = Color.White)
            }
            if (onEdit != null && image != null) IconButton({ onEdit(PhotoFrame(image, shownRect())) },
                Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp).size(48.dp), enabled = !closing) {
                Icon(VoiceLinkIcon.PhotoEdit.vector, stringResource(R.string.image_editor_edit), Modifier.size(24.dp), tint = Color.White)
            }
        }
    }
}

private enum class LightboxGesture { Pending, Zoom, Dismiss, Ignored }

private fun clampLightboxPan(offset: Offset, image: Rect, frame: Rect, zoom: Float): Offset {
    val horizontal = ((image.width * zoom - frame.width) * .5f).coerceAtLeast(0f)
    val vertical = ((image.height * zoom - frame.height) * .5f).coerceAtLeast(0f)
    return Offset(offset.x.coerceIn(-horizontal, horizontal), offset.y.coerceIn(-vertical, vertical))
}

internal fun Modifier.onPhotoScreenBounds(onBounds: (Rect) -> Unit): Modifier = onGloballyPositioned { coordinates ->
    val origin = coordinates.positionOnScreen()
    if (origin.x.isFinite() && origin.y.isFinite()) {
        onBounds(Rect(origin, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
    }
}

internal fun interpolateImageRect(from: Rect, to: Rect, fraction: Float): Rect = Rect(
    from.topLeft + (to.topLeft - from.topLeft) * fraction,
    from.bottomRight + (to.bottomRight - from.bottomRight) * fraction,
)
