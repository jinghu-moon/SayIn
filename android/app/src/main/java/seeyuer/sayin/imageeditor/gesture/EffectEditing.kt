package seeyuer.sayin.imageeditor.gesture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.math.ViewportTransform
import seeyuer.sayin.imageeditor.math.normalizeAngle
import seeyuer.sayin.imageeditor.math.rotateBy
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.EditorTool
import seeyuer.sayin.imageeditor.model.NormalizedRect
import seeyuer.sayin.imageeditor.render.AnnotationRenderer
import kotlin.math.min

internal val EditOp.editorTool: EditorTool
    get() = when (this) {
        is EditOp.Arrow -> EditorTool.Arrow
        is EditOp.Text -> EditorTool.Text
        is EditOp.RedactRect -> EditorTool.RedactRect
        is EditOp.BrushStroke -> EditorTool.Brush
        is EditOp.MosaicOp -> EditorTool.Mosaic
    }

internal val EditOp.strokePoints: FloatArray?
    get() = when (this) {
        is EditOp.BrushStroke -> points
        is EditOp.MosaicOp.Stroke -> points
        else -> null
    }

internal fun EditOp.rectangle(): NormalizedRect? = when (this) {
    is EditOp.RedactRect -> rect
    is EditOp.MosaicOp.Rect -> rect
    else -> null
}

internal val EditOp.rotationDegrees: Float
    get() = when (this) {
        is EditOp.Text -> rotationDegrees
        is EditOp.RedactRect -> rotationDegrees
        is EditOp.MosaicOp.Rect -> rotationDegrees
        else -> 0f
    }

internal fun EditOp.rotateRectangle(degrees: Float): EditOp = when (this) {
    is EditOp.RedactRect -> copy(rotationDegrees = normalizeAngle(rotationDegrees + degrees))
    is EditOp.MosaicOp.Rect -> copy(rotationDegrees = normalizeAngle(rotationDegrees + degrees))
    else -> this
}

internal fun ViewportTransform.effectPivot(op: EditOp, bounds: Rect): Offset =
    if (op is EditOp.Text) srcNormToScreen(op.x, op.y) else bounds.center

internal fun ViewportTransform.effectBounds(op: EditOp): Rect? {
    val bounds = op.rectangle() ?: (op as? EditOp.Text)?.let {
        AnnotationRenderer.textBounds(it, srcWidth, srcHeight)
    }
    return bounds?.let(::srcRectToScreenRect)
}

internal fun ViewportTransform.shortEdgeToScreen(ratio: Float): Float =
    ratio * min(srcWidth, srcHeight) * effectiveScale

internal fun ViewportTransform.effectHandle(op: EditOp, pos: Offset, radius: Float): ResizeHandle? {
    op.rectangle()?.let {
        val rect = srcRectToScreenRect(it)
        // Keep the body reachable even for small rectangles.
        val local = rect.center + (pos - rect.center).rotateBy(-op.rotationDegrees)
        return hitTestRectHandles(rect, local, min(radius, min(rect.width, rect.height) * .2f), includeEdges = true)
            ?.takeUnless { it == ResizeHandle.Body }
    }
    if (op !is EditOp.Arrow) return null
    val start = srcNormToScreen(op.startX, op.startY)
    val end = srcNormToScreen(op.endX, op.endY)
    val hitRadius = min(radius, (start - end).getDistance() * .4f)
    val startDistance = (pos - start).getDistance()
    val endDistance = (pos - end).getDistance()
    return when {
        startDistance <= hitRadius && startDistance <= endDistance -> ResizeHandle.ArrowStart
        endDistance <= hitRadius -> ResizeHandle.ArrowEnd
        else -> null
    }
}

internal fun ViewportTransform.hitEffect(
    ops: List<EditOp>,
    pos: Offset,
    slop: Float,
    selectEraser: Boolean,
): EditOp? {
    // This is the visual layer order used by both the canvas and export.
    val frontToBack = listOf(EditorTool.Text, EditorTool.RedactRect, EditorTool.Brush, EditorTool.Mosaic)
    for (tolerance in floatArrayOf(0f, slop)) {
        var mosaicErased = false
        for (layer in frontToBack) {
            for (index in ops.indices.reversed()) {
                val op = ops[index]
                val tool = if (op is EditOp.Arrow) EditorTool.Text else op.editorTool
                if (tool != layer || (layer == EditorTool.Mosaic && mosaicErased)) continue
                if (op is EditOp.MosaicOp.Stroke && op.isEraser) {
                    if (hitStroke(op.points, op.widthRatio, pos, 0f)) {
                        if (selectEraser) return op
                        mosaicErased = true
                    }
                    continue
                }
                if (hits(op, pos, tolerance)) return op
            }
        }
    }
    return null
}

private fun ViewportTransform.hits(op: EditOp, pos: Offset, slop: Float): Boolean = when (op) {
    is EditOp.Arrow -> {
        val start = srcNormToScreen(op.startX, op.startY)
        val end = srcNormToScreen(op.endX, op.endY)
        val width = shortEdgeToScreen(op.widthRatio)
        val length = (end - start).getDistance()
        val head = min(length * .45f, width * 4f)
        val axis = if (length > 0f) (end - start) / length else Offset.Zero
        val side = Offset(-axis.y, axis.x) * (head * .55f)
        val base = end - axis * head
        val limit = width * .5f + slop
        distanceToSegment(pos, start, end) <= limit ||
            distanceToSegment(pos, base + side, end) <= limit ||
            distanceToSegment(pos, base - side, end) <= limit
    }
    is EditOp.BrushStroke -> hitStroke(op.points, op.widthRatio, pos, slop)
    is EditOp.MosaicOp.Stroke -> hitStroke(op.points, op.widthRatio, pos, slop)
    else -> effectBounds(op)?.let { bounds ->
        val pivot = effectPivot(op, bounds)
        bounds.inflate(slop).contains(pivot + (pos - pivot).rotateBy(-op.rotationDegrees))
    } == true
}

private fun ViewportTransform.hitStroke(points: FloatArray, width: Float, pos: Offset, slop: Float): Boolean {
    if (points.size < 2) return false
    var previous = srcNormToScreen(points[0], points[1])
    val radius = shortEdgeToScreen(width) * .5f + slop
    if ((pos - previous).getDistance() <= radius) return true
    for (index in 2 until points.size step 2) {
        val next = srcNormToScreen(points[index], points[index + 1])
        if (distanceToSegment(pos, previous, next) <= radius) return true
        previous = next
    }
    return false
}

private fun distanceToSegment(point: Offset, start: Offset, end: Offset): Float {
    val span = end - start
    val squaredLength = span.x * span.x + span.y * span.y
    if (squaredLength == 0f) return (point - start).getDistance()
    val delta = point - start
    val fraction = ((delta.x * span.x + delta.y * span.y) / squaredLength).coerceIn(0f, 1f)
    return (point - (start + span * fraction)).getDistance()
}

internal fun ViewportTransform.dragEffect(
    op: EditOp,
    handle: ResizeHandle,
    down: Offset,
    pos: Offset,
    minSizePx: Float,
): EditOp {
    val delta = pos - down
    val origin = screenToRotPx(down)
    val target = screenToRotPx(pos)
    val rotDelta = Offset((target.x - origin.x) / rotWidth, (target.y - origin.y) / rotHeight)
    val srcDelta = RotationMath.rotNormToSrcNorm(rotDelta.x, rotDelta.y, turns) -
        RotationMath.rotNormToSrcNorm(0f, 0f, turns)
    return when (op) {
        is EditOp.Arrow -> {
            val start = Offset(op.startX, op.startY)
            val end = Offset(op.endX, op.endY)
            val moved = Offset(
                srcDelta.x.coerceIn(-min(start.x, end.x), 1f - maxOf(start.x, end.x)),
                srcDelta.y.coerceIn(-min(start.y, end.y), 1f - maxOf(start.y, end.y)),
            )
            val newStart = when (handle) {
                ResizeHandle.ArrowStart -> (start + srcDelta).clampToImage()
                ResizeHandle.Body -> start + moved
                else -> start
            }
            val newEnd = when (handle) {
                ResizeHandle.ArrowEnd -> (end + srcDelta).clampToImage()
                ResizeHandle.Body -> end + moved
                else -> end
            }
            if (newStart == newEnd) op else op.copy(startX = newStart.x, startY = newStart.y, endX = newEnd.x, endY = newEnd.y)
        }
        is EditOp.Text -> {
            val point = (Offset(op.x, op.y) + srcDelta).clampToImage()
            op.copy(x = point.x, y = point.y)
        }
        is EditOp.RedactRect, is EditOp.MosaicOp.Rect -> {
            val rect = RotationMath.srcRectToRotRect(checkNotNull(op.rectangle()), turns)
            val angle = op.rotationDegrees
            val localDelta = if (handle == ResizeHandle.Body) delta else delta.rotateBy(-angle)
            val localX = localDelta.x / (effectiveScale * rotWidth)
            val localY = localDelta.y / (effectiveScale * rotHeight)
            val full = NormalizedRect.Full
            val bounds = NormalizedRect(
                minOf(full.left, rect.left), minOf(full.top, rect.top),
                maxOf(full.right, rect.right), maxOf(full.bottom, rect.bottom),
            )
            val moved = applyHandleDelta(
                rect, handle, localX, localY, bounds,
                min(rect.width, minSizePx / (effectiveScale * rotWidth)),
                min(rect.height, minSizePx / (effectiveScale * rotHeight)),
                null, rotWidth, rotHeight,
            )
            val centered = if (angle != 0f && handle != ResizeHandle.Body) {
                val centerDelta = Offset((moved.centerX - rect.centerX) * rotWidth, (moved.centerY - rect.centerY) * rotHeight)
                val compensation = centerDelta.rotateBy(angle) - centerDelta
                val dx = compensation.x / rotWidth
                val dy = compensation.y / rotHeight
                NormalizedRect(moved.left + dx, moved.top + dy, moved.right + dx, moved.bottom + dy)
            } else moved
            val updated = RotationMath.rotRectToSrcRect(centered, turns)
            when (op) {
                is EditOp.RedactRect -> op.copy(rect = updated)
                is EditOp.MosaicOp.Rect -> op.copy(rect = updated)
            }
        }
        is EditOp.BrushStroke, is EditOp.MosaicOp.Stroke -> op
    }
}

private fun Offset.clampToImage() = Offset(x.coerceIn(0f, .999f), y.coerceIn(0f, .999f))
