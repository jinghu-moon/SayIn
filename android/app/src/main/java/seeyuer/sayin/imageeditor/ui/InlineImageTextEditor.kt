package seeyuer.sayin.imageeditor.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import seeyuer.sayin.R
import seeyuer.sayin.imageeditor.gesture.shortEdgeToScreen
import seeyuer.sayin.imageeditor.math.ViewportTransform
import seeyuer.sayin.imageeditor.math.normalizeAngle
import seeyuer.sayin.imageeditor.math.rotateBy
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.render.AnnotationRenderer
import kotlin.math.roundToInt

private enum class TextBoxHandle(val horizontal: Float, val vertical: Float, val tag: String) {
    TopLeft(0f, 0f, "top-left"),
    TopRight(1f, 0f, "top-right"),
    BottomLeft(0f, 1f, "bottom-left"),
    BottomRight(1f, 1f, "bottom-right"),
    Top(.5f, 0f, "top"),
    Bottom(.5f, 1f, "bottom"),
    Left(0f, .5f, "left"),
    Right(1f, .5f, "right");

    val left get() = horizontal == 0f
    val top get() = vertical == 0f
    fun offset(width: Float, height: Float) = Offset(horizontal * width, vertical * height)
}

@Composable
internal fun InlineImageTextEditor(
    draft: EditOp.Text,
    transform: ViewportTransform,
    onChangeText: (String) -> Unit,
    onTransform: (EditOp.Text) -> Unit,
) {
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember(draft.id) { FocusRequester() }
    val updateGeometry by rememberUpdatedState(onTransform)
    val latestDraft by rememberUpdatedState(draft)
    val latestTransform by rememberUpdatedState(transform)
    var boxSize by remember(draft.id) { mutableStateOf(IntSize.Zero) }

    val anchor = transform.srcNormToScreen(draft.x, draft.y)
    val widthPx = draft.boxWidthRatio * transform.srcWidth * transform.effectiveScale
    val heightPx = draft.boxHeightRatio * transform.srcHeight * transform.effectiveScale
    val fontPx = transform.shortEdgeToScreen(draft.sizeRatio)
    val angle = 90f * transform.turns + draft.rotationDegrees
    val boxWidth = boxSize.width.toFloat()
    val boxHeight = maxOf(boxSize.height.toFloat(), heightPx, with(density) { 34.dp.toPx() })
    val handles = TextBoxHandle.entries.map { it.offset(boxWidth, boxHeight).rotateBy(angle) }
    val safeViewport = transform.safeViewportRect
    val left = anchor.x + handles.minOf { it.x }
    val right = anchor.x + handles.maxOf { it.x }
    val top = anchor.y + handles.minOf { it.y }
    val bottom = anchor.y + handles.maxOf { it.y }
    val shiftX = (safeViewport.left - left).coerceAtLeast(0f) -
        (right - safeViewport.right).coerceIn(0f, (left - safeViewport.left).coerceAtLeast(0f))
    val shiftY = (safeViewport.top - top).coerceAtLeast(0f) -
        (bottom - safeViewport.bottom).coerceIn(0f, (top - safeViewport.top).coerceAtLeast(0f))
    val displayAnchor = Offset((anchor.x + shiftX).roundToInt().toFloat(), (anchor.y + shiftY).roundToInt().toFloat())
    val label = stringResource(R.string.image_editor_tool_text)
    val resizeLabel = stringResource(R.string.image_editor_resize_text)

    Box(
        modifier = Modifier
            .absoluteOffset { IntOffset(displayAnchor.x.toInt(), displayAnchor.y.toInt()) }
            .graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                rotationZ = angle
            }
            .width(with(density) { widthPx.toDp() })
            .onSizeChanged { boxSize = it },
    ) {
        BasicTextField(
            value = draft.text,
            onValueChange = onChangeText,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(
                    min = maxOf(34.dp, with(density) { heightPx.toDp() }),
                    max = maxOf(160.dp, with(density) { heightPx.toDp() }),
                )
                .focusRequester(focus)
                .testTag("image-editor-inline-text")
                .semantics { contentDescription = label },
            textStyle = TextStyle(
                color = Color(draft.colorArgb),
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Bold,
                fontSize = with(density) { fontPx.toSp() },
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            cursorBrush = SolidColor(SelectionBlue),
        )
    }

    if (boxSize != IntSize.Zero) {
        val touchSize = with(density) { minOf(36.dp.toPx(), boxWidth / 2f, boxHeight / 2f).toDp() }
        val touchSizePx = with(density) { touchSize.roundToPx() }
        for (handle in TextBoxHandle.entries) {
            val coordinates = remember(draft.id, handle) { HandleCoordinates() }
            Box(
                modifier = Modifier.centerAt(displayAnchor + handles[handle.ordinal], touchSizePx)
                    .size(touchSize)
                    .graphicsLayer { rotationZ = angle }
                    .onGloballyPositioned { coordinates.layout = it }
                    .testTag("image-editor-resize-text-" + handle.tag)
                    .semantics { contentDescription = resizeLabel }
                    .pointerInput(draft.id, handle) {
                        var start = Offset.Unspecified
                        var original = latestDraft
                        var initialSize = IntSize.Zero
                        detectDragGestures(
                            onDragStart = { location ->
                                start = coordinates.toRoot(location)
                                original = latestDraft
                                initialSize = boxSize
                            },
                        ) { change, _ ->
                            val current = coordinates.toRoot(change.position)
                            if (start != Offset.Unspecified && current != Offset.Unspecified) {
                                updateGeometry(resizeTextBox(
                                    original, initialSize, handle, current - start, latestTransform,
                                    minimum = Offset(56.dp.toPx(), 34.dp.toPx()),
                                ))
                            }
                            change.consume()
                        }
                    },
            )
        }
        val localCenter = Offset(boxWidth, boxHeight) / 2f
        SelectionRotationHandle(
            id = draft.id,
            tag = "image-editor-rotate-text",
            topCenter = displayAnchor + Offset(localCenter.x, 0f).rotateBy(angle),
            outward = Offset(0f, -1f).rotateBy(angle),
            pivot = displayAnchor + localCenter.rotateBy(angle),
            rotationDegrees = draft.rotationDegrees,
            viewport = safeViewport,
            drawSelection = {
                rotate(angle, displayAnchor) {
                    drawRect(SelectionBlue, displayAnchor, Size(boxWidth, boxHeight), style = Stroke(SelectionStrokeWidth.toPx()))
                    for (handle in TextBoxHandle.entries) {
                        drawSelectionHandle(displayAnchor + handle.offset(boxWidth, boxHeight))
                    }
                }
            },
            onRotate = { degrees ->
                val rotation = normalizeAngle(draft.rotationDegrees + degrees)
                val shift = (localCenter.rotateBy(draft.rotationDegrees) - localCenter.rotateBy(rotation)) / transform.effectiveScale
                updateGeometry(draft.copy(
                    x = draft.x + shift.x / transform.srcWidth,
                    y = draft.y + shift.y / transform.srcHeight,
                    boxHeightRatio = boxHeight / (transform.srcHeight * transform.effectiveScale),
                    rotationDegrees = rotation,
                ))
            },
            onFinish = { commit -> if (!commit) updateGeometry(draft) },
        )
    }

    LaunchedEffect(focus) {
        withFrameNanos { }
        if (focus.requestFocus()) {
            withFrameNanos { }
            keyboard?.show()
        }
    }
}

private fun resizeTextBox(
    original: EditOp.Text,
    boxSize: IntSize,
    handle: TextBoxHandle,
    delta: Offset,
    transform: ViewportTransform,
    minimum: Offset,
): EditOp.Text {
    val sourceDelta = delta.rotateBy(-(90f * transform.turns + original.rotationDegrees))
    val sourceWidth = transform.srcWidth * transform.effectiveScale
    val sourceHeight = transform.srcHeight * transform.effectiveScale
    val height = boxSize.height / sourceHeight
    val crop = transform.cropRectInSrc
    val right = original.x + original.boxWidthRatio
    val bottom = original.y + height
    val maxWidth = if (original.rotationDegrees != 0f) {
        maxOf(original.boxWidthRatio, crop.width)
    } else if (handle.left) right - minOf(original.x, crop.left) else maxOf(right, crop.right) - original.x
    val widthDelta = sourceDelta.x * (handle.horizontal * 2f - 1f)
    val width = (original.boxWidthRatio + widthDelta / sourceWidth)
        .coerceIn(minOf(minimum.x / sourceWidth, maxWidth), maxWidth)
    val resized = original.copy(
        boxWidthRatio = width,
        boxHeightRatio = 0f,
    )
    val contentHeight = AnnotationRenderer.textBounds(resized, transform.srcWidth, transform.srcHeight).height
    val minHeight = maxOf(minimum.y / sourceHeight, contentHeight)
    val maxHeight = if (original.rotationDegrees != 0f) {
        maxOf(height, crop.height)
    } else if (handle.top) bottom - minOf(original.y, crop.top) else maxOf(bottom, crop.bottom) - original.y
    val heightDelta = sourceDelta.y * (handle.vertical * 2f - 1f)
    val newHeight = (height + heightDelta / sourceHeight)
        .coerceIn(minOf(minHeight, maxHeight), maxHeight)
    val shift = Offset(
        if (handle.left) (original.boxWidthRatio - width) * sourceWidth else 0f,
        if (handle.top) (height - newHeight) * sourceHeight else 0f,
    ).rotateBy(original.rotationDegrees)
    return resized.copy(
        x = original.x + shift.x / sourceWidth,
        y = original.y + shift.y / sourceHeight,
        boxHeightRatio = newHeight,
    )
}
