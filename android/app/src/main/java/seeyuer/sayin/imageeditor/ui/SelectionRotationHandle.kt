package seeyuer.sayin.imageeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import seeyuer.sayin.R
import seeyuer.sayin.imageeditor.math.normalizeAngle
import seeyuer.sayin.imageeditor.math.rotationSnapTarget
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.roundToInt

internal val SelectionBlue = Color(0xFF1F75DB)
internal val SelectionStrokeWidth = 1.5.dp
internal val SelectionHandleSize = 10.dp

internal fun DrawScope.drawSelectionHandle(center: Offset) {
    val side = SelectionHandleSize.toPx()
    val stroke = SelectionStrokeWidth.toPx()
    val topLeft = center - Offset(side, side) / 2f
    drawRect(Color.White, topLeft, Size(side, side))
    drawRect(
        SelectionBlue, topLeft + Offset(stroke, stroke) / 2f,
        Size(side - stroke, side - stroke), style = Stroke(stroke),
    )
}

internal class HandleCoordinates {
    var layout: LayoutCoordinates? = null

    fun toRoot(point: Offset): Offset =
        layout?.takeIf { it.isAttached }?.localToRoot(point) ?: Offset.Unspecified
}

internal fun Modifier.centerAt(center: Offset, diameterPx: Int) = absoluteOffset {
    IntOffset((center.x - diameterPx / 2f).roundToInt(), (center.y - diameterPx / 2f).roundToInt())
}

@Composable
internal fun SelectionRotationHandle(
    id: Long,
    tag: String,
    topCenter: Offset,
    outward: Offset,
    pivot: Offset,
    rotationDegrees: Float,
    viewport: Rect,
    drawSelection: DrawScope.() -> Unit,
    onRotate: (Float) -> Unit,
    onFinish: (Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val diameter = 44.dp
    val touchRadius = with(density) { diameter.roundToPx() / 2f }
    val ideal = topCenter + outward * with(density) { 32.dp.toPx() }
    val center = Offset(
        ideal.x.coerceIn(viewport.left + touchRadius, (viewport.right - touchRadius).coerceAtLeast(viewport.left + touchRadius)),
        ideal.y.coerceIn(viewport.top + touchRadius, (viewport.bottom - touchRadius).coerceAtLeast(viewport.top + touchRadius)),
    )
    val label = stringResource(R.string.image_editor_rotate)
    val coordinates = remember(id) { HandleCoordinates() }
    val geometry = rememberUpdatedState(pivot - center)
    val rotation = rememberUpdatedState(rotationDegrees)
    val rotate = rememberUpdatedState(onRotate)
    val finish = rememberUpdatedState(onFinish)

    Canvas(Modifier.fillMaxSize()) {
        drawLine(SelectionBlue, topCenter, center, strokeWidth = SelectionStrokeWidth.toPx())
        drawSelection()
    }
    Box(
        Modifier.centerAt(center, with(density) { diameter.roundToPx() })
            .size(diameter)
            .onGloballyPositioned { coordinates.layout = it }
            .testTag(tag)
            .semantics { contentDescription = label }
            .pointerInput(id) {
                coroutineScope {
                    while (isActive) {
                        var animation: Job? = null
                        var changed = false
                        var released = false
                        var finishDrag: ((Boolean) -> Unit)? = null
                        try {
                            awaitPointerEventScope {
                                val down = awaitFirstDown()
                                val rootDown = coordinates.toRoot(down.position)
                                val rootPivot = coordinates.toRoot(Offset(size.width / 2f, size.height / 2f) + geometry.value)
                                if (rootDown == Offset.Unspecified || rootPivot == Offset.Unspecified) return@awaitPointerEventScope
                                val startRadius = rootDown - rootPivot
                                if (startRadius.getDistance() <= 1f) return@awaitPointerEventScope
                                var previousAngle = startRadius.angleDegrees()
                                val initialRotation = rotation.value
                                val rotateDrag = rotate.value
                                finishDrag = finish.value
                                var dragDegrees = 0f
                                var displayedDegrees = 0f
                                var snapTarget: Float? = null
                                down.consume()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                    if (!change.pressed) {
                                        released = true
                                        change.consume()
                                        break
                                    }
                                    val point = coordinates.toRoot(change.position)
                                    if (point == Offset.Unspecified) break
                                    val radius = point - rootPivot
                                    if (radius.getDistance() > 1f) {
                                        val angle = radius.angleDegrees()
                                        dragDegrees += normalizeAngle(angle - previousAngle)
                                        previousAngle = angle
                                        if (changed || dragDegrees != 0f) {
                                            changed = true
                                            val target = rotationSnapTarget(initialRotation + dragDegrees)
                                            if (target == null) {
                                                animation?.cancel()
                                                snapTarget = null
                                                displayedDegrees = dragDegrees
                                                rotateDrag(displayedDegrees)
                                            } else if (target != snapTarget) {
                                                animation?.cancel()
                                                snapTarget = target
                                                animation = launch {
                                                    val animated = Animatable(displayedDegrees)
                                                    animated.animateTo(
                                                        target - initialRotation,
                                                        tween(160, easing = FastOutSlowInEasing),
                                                    ) {
                                                        displayedDegrees = value
                                                        rotateDrag(value)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    change.consume()
                                }
                            }
                            if (released) animation?.join()
                        } finally {
                            animation?.cancel()
                            if (changed) finishDrag?.invoke(released && isActive)
                        }
                        awaitPointerEventScope {
                            while (currentEvent.changes.any { it.pressed }) awaitPointerEvent()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val stroke = SelectionStrokeWidth.toPx()
            drawCircle(Color.White)
            drawCircle(SelectionBlue, radius = (size.minDimension - stroke) / 2f, style = Stroke(stroke))
        }
    }
}

private fun Offset.angleDegrees(): Float = atan2(y, x) * (180f / Math.PI.toFloat())
