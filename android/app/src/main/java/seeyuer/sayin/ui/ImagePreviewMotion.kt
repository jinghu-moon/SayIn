package seeyuer.sayin.ui

import android.view.WindowInsetsController
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.PopupLayout
import kotlin.math.abs

internal fun <T> imageSheetSpring() = spring<T>(dampingRatio = .88f, stiffness = 430f)
internal fun <T> imageSheetFade(duration: Int) = tween<T>(duration, easing = FastOutSlowInEasing)

@Composable
internal fun Modifier.imageSheetPressScale(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) .965f else 1f,
        spring(dampingRatio = .84f, stiffness = 620f),
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

internal fun LayoutCoordinates.photoBounds(inWindow: Boolean = false): Rect? {
    if (!isAttached) return null
    val bottomRight = Offset(size.width.toFloat(), size.height.toFloat())
    val start = if (inWindow) localToRoot(Offset.Zero) else localToScreen(Offset.Zero)
    val end = if (inWindow) localToRoot(bottomRight) else localToScreen(bottomRight)
    if (!start.x.isFinite() || !start.y.isFinite() || !end.x.isFinite() || !end.y.isFinite()) return null
    return Rect(start, end).takeUnless { it.isEmpty }
}

internal class ImagePreviewTransition(val inWindow: Boolean, val sourceBounds: () -> Rect?) {
    val appearance = Animatable(0f)
    val overlayShowsPhoto get() = inWindow && appearance.value > 0f
}

private data class PhotoTransform(val zoom: Float = 1f, val pan: Offset = Offset.Zero, val drag: Float = 0f)

private fun fittedSize(viewport: Size, ratio: Float): Size {
    val width = minOf(viewport.width, viewport.height * ratio)
    return Size(width, width / ratio)
}

private fun PhotoTransform.zoomAt(nextZoom: Float, anchor: Offset, delta: Offset, viewport: Size, ratio: Float): PhotoTransform {
    val fit = fittedSize(viewport, ratio)
    val limitX = ((fit.width * nextZoom - viewport.width) / 2).coerceAtLeast(0f)
    val limitY = ((fit.height * nextZoom - viewport.height) / 2).coerceAtLeast(0f)
    val scale = nextZoom / zoom
    val relative = anchor - Offset(viewport.width / 2, viewport.height / 2)
    val translated = (pan - relative) * scale + relative + delta
    return PhotoTransform(nextZoom, Offset(translated.x.coerceIn(-limitX, limitX), translated.y.coerceIn(-limitY, limitY)))
}

@Composable
internal fun FullscreenImagePreview(
    image: ImageBitmap?,
    failed: Boolean = false,
    transition: ImagePreviewTransition? = null,
    pageIndex: Int = 0,
    pageCount: Int = 1,
    previousImage: ImageBitmap? = null,
    nextImage: ImageBitmap? = null,
    onPageChange: (Int) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val latestDismiss by rememberUpdatedState(onDismiss)
    val scope = rememberCoroutineScope()
    val appearance = transition?.appearance ?: remember { Animatable(0f) }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    var transform by remember { mutableStateOf(PhotoTransform()) }
    var motion by remember { mutableStateOf<Job?>(null) }
    var closing by remember { mutableStateOf(false) }
    var pageOffset by remember { mutableFloatStateOf(0f) }
    val ratio = image?.let { it.width.toFloat() / it.height }
    val ready = !viewport.isEmpty
    val dismiss = {
        motion?.cancel()
        closing = true
    }
    LaunchedEffect(ready, closing) {
        if (closing) {
            appearance.animateTo(0f, imageSheetSpring())
            latestDismiss()
        } else if (ready) {
            appearance.animateTo(1f, imageSheetSpring())
        }
    }
    fun settle(target: PhotoTransform) {
        motion?.cancel()
        val start = transform
        motion = scope.launch {
            animate(0f, 1f, animationSpec = imageSheetSpring()) { fraction, _ ->
                transform = PhotoTransform(
                    start.zoom + (target.zoom - start.zoom) * fraction,
                    start.pan + (target.pan - start.pan) * fraction,
                    start.drag + (target.drag - start.drag) * fraction,
                )
            }
            transform = target
        }
    }

    val inWindow = transition?.inWindow == true
    val previewLabel = stringResource(R.string.image_preview)
    val content: @Composable () -> Unit = {
        BoxWithConstraints(
            Modifier.fillMaxSize().onGloballyPositioned { viewport = it.photoBounds(inWindow) ?: Rect.Zero }
                .drawBehind {
                    val reduced = (transform.drag / (264.dp.toPx())).coerceIn(0f, .85f)
                    drawRect(Color.Black, alpha = appearance.value.coerceIn(0f, 1f) * (1f - reduced))
                }
                .testTag("image-preview-dialog").semantics { if (inWindow) paneTitle = previewLabel },
            contentAlignment = Alignment.Center,
        ) {
            if (image == null || ratio == null) {
                if (failed) Text(stringResource(R.string.image_preview_failed), color = Color.White, fontSize = 13.sp)
                else CircularProgressIndicator(size = 28.dp, strokeWidth = 2.dp)
            } else {
                val width = minOf(maxWidth, maxHeight * ratio)
                Box(
                    Modifier.fillMaxSize().pointerInput(ratio, pageIndex) {
                        val dismissDistance = 120.dp.toPx()
                        val doubleTapDistance = 48.dp.toPx()
                        var lastTapTime: Long? = null
                        var lastTap = Offset.Zero
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (closing) return@awaitEachGesture
                            motion?.cancel()
                            val area = Size(size.width.toFloat(), size.height.toFloat())
                            val initial = transform
                            var total = Offset.Zero
                            var panning = false
                            var dragging = initial.drag > 0f
                            var pinching = false
                            var paging = false
                            var tap = true
                            var cancelled = false
                            var lastEventTime = down.uptimeMillis
                            do {
                                val event = awaitPointerEvent()
                                lastEventTime = event.changes.first().uptimeMillis
                                if (event.changes.any { it.isConsumed }) {
                                    cancelled = true
                                    break
                                }
                                val pan = event.calculatePan()
                                total += pan
                                if (event.changes.count { it.pressed } > 1) {
                                    pinching = true
                                    dragging = false
                                    tap = false
                                    val next = (transform.zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                    transform = transform.zoomAt(next, event.calculateCentroid(useCurrent = false), pan, area, ratio)
                                } else if (!pinching) {
                                    val moved = total.getDistance() > viewConfiguration.touchSlop
                                    if (moved) tap = false
                                    if (initial.zoom > 1.02f && (moved || panning)) {
                                        val delta = if (panning) pan else total
                                        panning = true
                                        transform = transform.zoomAt(transform.zoom, Offset.Zero, delta, area, ratio)
                                    } else if (initial.zoom <= 1.02f && moved && abs(total.x) > abs(total.y)) {
                                        paging = true
                                        tap = false
                                        val hasNeighbor = if (total.x < 0f) pageIndex < pageCount - 1 else pageIndex > 0
                                        pageOffset = if (hasNeighbor) total.x.coerceIn(-area.width, area.width) else total.x * .2f
                                    } else if (dragging || (moved && total.y > abs(total.x))) {
                                        dragging = true
                                        tap = false
                                        transform = initial.copy(drag = (initial.drag + total.y).coerceAtLeast(0f))
                                    }
                                }
                                if (dragging || panning || pinching || paging) event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed } && !closing)

                            val previousTap = lastTapTime
                            lastTapTime = null
                            if (paging) {
                                val next = pageIndex + if (total.x < 0f) 1 else -1
                                val changePage = !cancelled && abs(total.x) >= 64.dp.toPx() && next in 0 until pageCount
                                val start = pageOffset
                                motion = scope.launch {
                                    val target = if (changePage) if (start < 0f) -area.width else area.width else 0f
                                    animate(start, target, animationSpec = imageSheetSpring()) { value, _ -> pageOffset = value }
                                    if (changePage) onPageChange(next)
                                    pageOffset = 0f
                                }
                            } else if (!cancelled && dragging && transform.drag >= dismissDistance) {
                                dismiss()
                            } else if (transform.drag > 0f) {
                                settle(PhotoTransform())
                            } else if (tap && !cancelled && !closing &&
                                lastEventTime - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                if (previousTap != null && down.uptimeMillis - previousTap in 40L..viewConfiguration.doubleTapTimeoutMillis &&
                                    (down.position - lastTap).getDistance() <= doubleTapDistance) {
                                    settle(if (transform.zoom > 1.02f) PhotoTransform()
                                        else transform.zoomAt(2.2f, down.position, Offset.Zero, area, ratio))
                                } else {
                                    lastTap = down.position
                                    lastTapTime = lastEventTime
                                }
                            }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    val neighbor = if (pageOffset < 0f) nextImage else previousImage
                    neighbor?.let { adjacent ->
                        Image(
                            adjacent, null, Modifier.fillMaxSize().graphicsLayer {
                                translationX = pageOffset + if (pageOffset < 0f) size.width else -size.width
                            }, contentScale = ContentScale.Fit,
                        )
                    }
                    Image(
                        image, previewLabel,
                        Modifier.size(width, width / ratio).graphicsLayer {
                            val progress = appearance.value.coerceIn(0f, 1f)
                            val gesture = transform
                            val dragScale = 1f - (gesture.drag / 264.dp.toPx()).coerceIn(0f, 1f) * .28f
                            val zoom = gesture.zoom * dragScale
                            // The sheet can change height while the full-screen preview is open.
                            val origin = if (ready && progress < 1f) transition?.sourceBounds?.invoke() else null
                            val originScaleX = origin?.let { it.width / size.width } ?: .97f
                            val originScaleY = origin?.let { it.height / size.height } ?: .97f
                            val originOffset = origin?.let { it.center - viewport.center } ?: Offset.Zero
                            scaleX = originScaleX + (zoom - originScaleX) * progress
                            scaleY = originScaleY + (zoom - originScaleY) * progress
                            translationX = originOffset.x * (1f - progress) + (gesture.pan.x + pageOffset) * progress
                            translationY = originOffset.y * (1f - progress) + (gesture.pan.y + gesture.drag) * progress
                            alpha = when {
                                inWindow && progress == 0f -> 0f
                                origin != null -> 1f
                                else -> progress
                            }
                        },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            IconButton(
                onClick = dismiss,
                enabled = !closing,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).size(48.dp)
                    .testTag("image-preview-close")
                    .graphicsLayer { alpha = appearance.value * (1f - transform.drag / 105.dp.toPx()).coerceIn(0f, 1f) },
            ) {
                Icon(SayInIcon.Close.vector, stringResource(R.string.image_close), Modifier.size(24.dp), tint = Color.White)
            }
        }
    }
    if (inWindow) {
        val visible = remember { mutableStateOf(true) }
        PopupLayout(
            visible = visible,
            enterTransition = EnterTransition.None,
            exitTransition = ExitTransition.None,
            enableWindowDim = false,
            enableBackHandler = false,
        ) {
            val controller = LocalView.current.windowInsetsController
            DisposableEffect(controller) {
                val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                val previous = controller?.systemBarsAppearance ?: 0
                controller?.setSystemBarsAppearance(0, bars)
                onDispose { controller?.setSystemBarsAppearance(previous, bars) }
            }
            val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
            NavigationBackHandler(state = backState, onBackCompleted = dismiss)
            content()
        }
    } else {
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { window?.setDimAmount(0f) }
            content()
        }
    }
}
