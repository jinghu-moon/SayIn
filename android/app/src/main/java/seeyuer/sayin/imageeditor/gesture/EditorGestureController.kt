package seeyuer.sayin.imageeditor.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChanged
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.math.ViewportTransform
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.EditorTool
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.model.MosaicMode
import seeyuer.sayin.imageeditor.model.NormalizedRect
import seeyuer.sayin.imageeditor.render.ActiveInteractionState
import seeyuer.sayin.imageeditor.render.EditorLayerCache
import kotlin.math.abs
import kotlin.math.hypot

enum class ResizeHandle {
    TopLeft, TopRight, BottomLeft, BottomRight,
    Top, Bottom, Left, Right,
    Body,
}

interface EditorGestureHost {
    val spec: ImageEditSpec
    val tool: EditorTool
    val mosaicMode: MosaicMode
    val activeColorArgb: Int
    val brushWidthRatio: Float
    val mosaicWidthRatio: Float
    val cropAspectRatio: CropAspectRatio
    val transform: ViewportTransform
    val interaction: ActiveInteractionState
    val layerCache: EditorLayerCache
    val handleHitRadiusPx: Float
    val minStrokeSamplePx: Float

    fun nextOpId(): Long
    fun onCommitSpec(next: ImageEditSpec)
    fun onTransformChanged(scale: Float, pan: Offset)
    fun onHapticFeedback()
}

private enum class GesturePhase {
    BrushDrawing,
    MosaicDrawing,
    RectCreating,
    RedactMoving,
    RedactResizing,
    CropDragging,
    PinchZooming,
    Ignored,
}

suspend fun PointerInputScope.handleEditorGestures(host: EditorGestureHost) {
    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false)
        val downPos = firstDown.position

        val transform = host.transform
        val interaction = host.interaction
        val spec = host.spec
        val tool = host.tool

        var phase: GesturePhase = GesturePhase.Ignored
        var activeHandle: ResizeHandle? = null
        val dragOriginScreen = downPos
        var initialRectInRot = NormalizedRect.Full
        var initialRedactOp: EditOp.RedactRect? = null
        var lastSampleScreen = downPos

        when (tool) {
            EditorTool.Brush -> {
                if (transform.cropScreenRect.contains(downPos)) {
                    phase = GesturePhase.BrushDrawing
                    interaction.selectedRedactId = null
                    interaction.activeBrushColorArgb = host.activeColorArgb
                    interaction.activeBrushWidthRatio = host.brushWidthRatio
                    interaction.isDrawingBrush = true
                    val p = transform.screenToSrcNorm(downPos, clampToCrop = true)
                    interaction.beginStroke(p.x, p.y, host.layerCache.workWidth.toFloat(), host.layerCache.workHeight.toFloat())
                }
            }

            EditorTool.Mosaic -> {
                if (transform.cropScreenRect.contains(downPos)) {
                    interaction.selectedRedactId = null
                    when (host.mosaicMode) {
                        MosaicMode.Brush, MosaicMode.Eraser -> {
                            phase = GesturePhase.MosaicDrawing
                            val p = transform.screenToSrcNorm(downPos, clampToCrop = true)
                            interaction.beginStroke(p.x, p.y, host.layerCache.mosaicWidth.toFloat(), host.layerCache.mosaicHeight.toFloat())
                            host.layerCache.beginRealtimeMosaicStroke(
                                u = p.x,
                                v = p.y,
                                widthRatio = host.mosaicWidthRatio,
                                isEraser = host.mosaicMode == MosaicMode.Eraser,
                            )
                            interaction.invalidateDraw()
                        }
                        MosaicMode.Rect -> {
                            phase = GesturePhase.RectCreating
                            interaction.draftRectIsMosaic = true
                            val p = transform.screenToSrcNorm(downPos, clampToCrop = true)
                            interaction.draftRectInSrc = NormalizedRect(p.x, p.y, p.x, p.y)
                            interaction.invalidateDraw()
                        }
                    }
                }
            }

            EditorTool.RedactRect -> {
                val hitResult = hitTestRedactRects(spec, interaction.selectedRedactId, downPos, transform, host.handleHitRadiusPx)
                if (hitResult != null) {
                    val (op, handle) = hitResult
                    interaction.selectedRedactId = op.id
                    initialRedactOp = op
                    initialRectInRot = RotationMath.srcRectToRotRect(op.rect, transform.turns)
                    activeHandle = handle
                    phase = if (handle == ResizeHandle.Body) GesturePhase.RedactMoving else GesturePhase.RedactResizing
                    host.onHapticFeedback()
                } else {
                    interaction.selectedRedactId = null
                    if (transform.cropScreenRect.contains(downPos)) {
                        phase = GesturePhase.RectCreating
                        interaction.draftRectIsMosaic = false
                        interaction.draftRectColorArgb = host.activeColorArgb
                        val p = transform.screenToSrcNorm(downPos, clampToCrop = true)
                        interaction.draftRectInSrc = NormalizedRect(p.x, p.y, p.x, p.y)
                        interaction.invalidateDraw()
                    }
                }
            }

            EditorTool.Crop -> {
                val cropHandle = hitTestRectHandles(transform.cropScreenRect, downPos, host.handleHitRadiusPx, includeEdges = true)
                if (cropHandle != null) {
                    phase = GesturePhase.CropDragging
                    activeHandle = cropHandle
                    initialRectInRot = transform.cropRectInRot
                    host.onHapticFeedback()
                }
            }
        }

        try {
            if (phase != GesturePhase.Ignored) {
                interaction.isInteracting = true
            }

            while (true) {
                val event: PointerEvent = awaitPointerEvent()
                val pressedChanges = event.changes.filter { it.pressed }

                if (pressedChanges.size >= 2) {
                    if (phase != GesturePhase.PinchZooming) {
                        if (phase == GesturePhase.MosaicDrawing) {
                            host.layerCache.rebuildMosaic(spec)
                        }
                        interaction.cancelActiveStroke()
                        phase = GesturePhase.PinchZooming
                        interaction.isInteracting = true
                    }
                    val zoom = event.calculateZoom()
                    val pan = event.calculatePan()
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (zoom != 1f || pan != Offset.Zero) {
                        val (nextScale, nextPan) = host.transform.applyZoomAndPan(centroid, zoom, pan)
                        host.onTransformChanged(nextScale, nextPan)
                    }
                    pressedChanges.forEach { if (it.positionChanged()) it.consume() }
                    continue
                }

                if (pressedChanges.isEmpty()) {
                    if (event.changes.none { it.changedToUpIgnoreConsumed() }) return@awaitEachGesture
                    break
                }

                val change = pressedChanges.first()
                if (!change.positionChanged()) continue
                change.consume()

                when (phase) {
                    GesturePhase.BrushDrawing -> {
                        for (hist in change.historical) {
                            if (distance(hist.position, lastSampleScreen) >= host.minStrokeSamplePx) {
                                val p = host.transform.screenToSrcNorm(hist.position, clampToCrop = true)
                                interaction.appendStrokePoint(p.x, p.y, host.layerCache.workWidth.toFloat(), host.layerCache.workHeight.toFloat())
                                lastSampleScreen = hist.position
                            }
                        }
                        if (distance(change.position, lastSampleScreen) >= host.minStrokeSamplePx) {
                            val p = host.transform.screenToSrcNorm(change.position, clampToCrop = true)
                            interaction.appendStrokePoint(p.x, p.y, host.layerCache.workWidth.toFloat(), host.layerCache.workHeight.toFloat())
                            lastSampleScreen = change.position
                        }
                    }

                    GesturePhase.MosaicDrawing -> {
                        val isEraser = host.mosaicMode == MosaicMode.Eraser
                        val sampleStep = host.minStrokeSamplePx
                        for (hist in change.historical) {
                            if (distance(hist.position, lastSampleScreen) >= sampleStep) {
                                val p = host.transform.screenToSrcNorm(hist.position, clampToCrop = true)
                                interaction.appendStrokePoint(p.x, p.y, host.layerCache.mosaicWidth.toFloat(), host.layerCache.mosaicHeight.toFloat())
                                host.layerCache.appendRealtimeMosaicStroke(p.x, p.y, host.mosaicWidthRatio, isEraser)
                                lastSampleScreen = hist.position
                            }
                        }
                        if (distance(change.position, lastSampleScreen) >= sampleStep) {
                            val p = host.transform.screenToSrcNorm(change.position, clampToCrop = true)
                            interaction.appendStrokePoint(p.x, p.y, host.layerCache.mosaicWidth.toFloat(), host.layerCache.mosaicHeight.toFloat())
                            host.layerCache.appendRealtimeMosaicStroke(p.x, p.y, host.mosaicWidthRatio, isEraser)
                            lastSampleScreen = change.position
                        }
                    }

                    GesturePhase.RectCreating -> {
                        val startSrc = host.transform.screenToSrcNorm(dragOriginScreen, clampToCrop = true)
                        val curSrc = host.transform.screenToSrcNorm(change.position, clampToCrop = true)
                        interaction.draftRectInSrc = NormalizedRect(startSrc.x, startSrc.y, curSrc.x, curSrc.y).normalized()
                        interaction.invalidateDraw()
                    }

                    GesturePhase.RedactMoving, GesturePhase.RedactResizing -> {
                        val dxRot = (change.position.x - dragOriginScreen.x) / (host.transform.effectiveScale * host.transform.rotWidth)
                        val dyRot = (change.position.y - dragOriginScreen.y) / (host.transform.effectiveScale * host.transform.rotHeight)
                        val updatedRot = applyHandleDelta(
                            base = initialRectInRot,
                            handle = activeHandle ?: ResizeHandle.Body,
                            dx = dxRot,
                            dy = dyRot,
                            bounds = host.transform.cropRectInRot,
                            minNormW = 24f / (host.transform.effectiveScale * host.transform.rotWidth),
                            minNormH = 24f / (host.transform.effectiveScale * host.transform.rotHeight),
                            aspectRatioPx = null,
                            rotW = host.transform.rotWidth,
                            rotH = host.transform.rotHeight,
                        )
                        interaction.draggingRedactOverride = RotationMath.rotRectToSrcRect(updatedRot, host.transform.turns)
                        interaction.invalidateDraw()
                    }

                    GesturePhase.CropDragging -> {
                        val dxRot = (change.position.x - dragOriginScreen.x) / (host.transform.effectiveScale * host.transform.rotWidth)
                        val dyRot = (change.position.y - dragOriginScreen.y) / (host.transform.effectiveScale * host.transform.rotHeight)
                        val minCropPx = 64f
                        val updatedRot = applyHandleDelta(
                            base = initialRectInRot,
                            handle = activeHandle ?: ResizeHandle.Body,
                            dx = dxRot,
                            dy = dyRot,
                            bounds = NormalizedRect.Full,
                            minNormW = (minCropPx / host.transform.rotWidth).coerceAtMost(0.5f),
                            minNormH = (minCropPx / host.transform.rotHeight).coerceAtMost(0.5f),
                            aspectRatioPx = host.cropAspectRatio.ratio,
                            rotW = host.transform.rotWidth,
                            rotH = host.transform.rotHeight,
                        )
                        interaction.draggingCropOverride = RotationMath.rotRectToSrcRect(updatedRot, host.transform.turns)
                        interaction.invalidateDraw()
                    }

                    GesturePhase.PinchZooming, GesturePhase.Ignored -> Unit
                }
            }

            when (phase) {
                GesturePhase.BrushDrawing -> {
                    val points = interaction.finishAndExtractPoints()
                    if (points.size >= 2) {
                        val op = EditOp.BrushStroke(
                            id = host.nextOpId(),
                            colorArgb = interaction.activeBrushColorArgb,
                            widthRatio = interaction.activeBrushWidthRatio,
                            points = points,
                        )
                        host.layerCache.commitBrushStroke(op)
                        host.onCommitSpec(spec.copy(ops = spec.ops + op))
                    }
                }

                GesturePhase.MosaicDrawing -> {
                    val points = interaction.finishAndExtractPoints()
                    if (points.size >= 2) {
                        val op = EditOp.MosaicOp.Stroke(
                            id = host.nextOpId(),
                            widthRatio = host.mosaicWidthRatio,
                            points = points,
                            isEraser = host.mosaicMode == MosaicMode.Eraser,
                        )
                        host.onCommitSpec(spec.copy(ops = spec.ops + op))
                    }
                }

                GesturePhase.RectCreating -> {
                    val draft = interaction.draftRectInSrc
                    interaction.draftRectInSrc = null
                    interaction.invalidateDraw()
                    if (draft != null) {
                        val screenRect = host.transform.srcRectToScreenRect(draft)
                        if (screenRect.width >= 10f && screenRect.height >= 10f) {
                            if (interaction.draftRectIsMosaic) {
                                val op = EditOp.MosaicOp.Rect(host.nextOpId(), draft)
                                host.layerCache.drawMosaicRect(draft)
                                host.onCommitSpec(spec.copy(ops = spec.ops + op))
                            } else {
                                val op = EditOp.RedactRect(host.nextOpId(), interaction.draftRectColorArgb, draft)
                                interaction.selectedRedactId = op.id
                                host.onCommitSpec(spec.copy(ops = spec.ops + op))
                            }
                        }
                    }
                }

                GesturePhase.RedactMoving, GesturePhase.RedactResizing -> {
                    val op = initialRedactOp
                    val overrideRect = interaction.draggingRedactOverride
                    interaction.draggingRedactOverride = null
                    interaction.invalidateDraw()
                    if (op != null && overrideRect != null && overrideRect != op.rect) {
                        val updatedOps = spec.ops.map { if (it.id == op.id) op.copy(rect = overrideRect) else it }
                        host.onCommitSpec(spec.copy(ops = updatedOps))
                    }
                }

                GesturePhase.CropDragging -> {
                    val nextCrop = interaction.draggingCropOverride
                    interaction.draggingCropOverride = null
                    interaction.invalidateDraw()
                    if (nextCrop != null && nextCrop != spec.cropRect) {
                        host.onCommitSpec(spec.copy(cropRect = nextCrop))
                    }
                }

                GesturePhase.PinchZooming, GesturePhase.Ignored -> Unit
            }

            interaction.isInteracting = false
        } finally {
            if (interaction.isInteracting) {
                if (phase == GesturePhase.MosaicDrawing) host.layerCache.rebuildMosaic(spec)
                interaction.cancelActiveStroke()
                interaction.isInteracting = false
            }
        }
    }
}

private fun hitTestRedactRects(
    spec: ImageEditSpec,
    selectedId: Long?,
    pos: Offset,
    transform: ViewportTransform,
    hitRadiusPx: Float,
): Pair<EditOp.RedactRect, ResizeHandle>? {
    if (selectedId != null) {
        val selected = spec.ops.firstOrNull { it.id == selectedId } as? EditOp.RedactRect
        if (selected != null) {
            val screenRect = transform.srcRectToScreenRect(selected.rect)
            val handle = hitTestRectHandles(screenRect, pos, hitRadiusPx, includeEdges = false)
            if (handle != null) return selected to handle
        }
    }
    for (i in spec.ops.lastIndex downTo 0) {
        val op = spec.ops[i] as? EditOp.RedactRect ?: continue
        val screenRect = transform.srcRectToScreenRect(op.rect)
        if (screenRect.inflate(6f).contains(pos)) {
            return op to ResizeHandle.Body
        }
    }
    return null
}

private fun hitTestRectHandles(
    rect: Rect,
    pos: Offset,
    radius: Float,
    includeEdges: Boolean,
): ResizeHandle? {
    val corners = listOf(
        ResizeHandle.TopLeft to Offset(rect.left, rect.top),
        ResizeHandle.TopRight to Offset(rect.right, rect.top),
        ResizeHandle.BottomLeft to Offset(rect.left, rect.bottom),
        ResizeHandle.BottomRight to Offset(rect.right, rect.bottom),
    )
    corners.minByOrNull { distance(pos, it.second) }?.let { (handle, pt) ->
        if (distance(pos, pt) <= radius) return handle
    }
    if (includeEdges) {
        val edges = listOf(
            ResizeHandle.Top to Offset(rect.center.x, rect.top),
            ResizeHandle.Bottom to Offset(rect.center.x, rect.bottom),
            ResizeHandle.Left to Offset(rect.left, rect.center.y),
            ResizeHandle.Right to Offset(rect.right, rect.center.y),
        )
        edges.minByOrNull { distance(pos, it.second) }?.let { (handle, pt) ->
            if (distance(pos, pt) <= radius) return handle
        }
    }
    return if (rect.contains(pos)) ResizeHandle.Body else null
}

private fun applyHandleDelta(
    base: NormalizedRect,
    handle: ResizeHandle,
    dx: Float,
    dy: Float,
    bounds: NormalizedRect,
    minNormW: Float,
    minNormH: Float,
    aspectRatioPx: Float?,
    rotW: Float,
    rotH: Float,
): NormalizedRect {
    if (handle == ResizeHandle.Body) {
        val w = base.width
        val h = base.height
        val l = (base.left + dx).coerceIn(bounds.left, bounds.right - w)
        val t = (base.top + dy).coerceIn(bounds.top, bounds.bottom - h)
        return NormalizedRect(l, t, l + w, t + h)
    }

    var l = base.left
    var t = base.top
    var r = base.right
    var b = base.bottom

    when (handle) {
        ResizeHandle.TopLeft -> { l += dx; t += dy }
        ResizeHandle.TopRight -> { r += dx; t += dy }
        ResizeHandle.BottomLeft -> { l += dx; b += dy }
        ResizeHandle.BottomRight -> { r += dx; b += dy }
        ResizeHandle.Left -> l += dx
        ResizeHandle.Right -> r += dx
        ResizeHandle.Top -> t += dy
        ResizeHandle.Bottom -> b += dy
        ResizeHandle.Body -> Unit
    }

    if (aspectRatioPx == null) {
        l = l.coerceIn(bounds.left, r - minNormW)
        r = r.coerceIn(l + minNormW, bounds.right)
        t = t.coerceIn(bounds.top, b - minNormH)
        b = b.coerceIn(t + minNormH, bounds.bottom)
        return NormalizedRect(l, t, r, b)
    }

    val normRatio = aspectRatioPx * (rotH / rotW)
    val anchorRight = handle == ResizeHandle.TopLeft || handle == ResizeHandle.BottomLeft || handle == ResizeHandle.Left
    val anchorBottom = handle == ResizeHandle.TopLeft || handle == ResizeHandle.TopRight || handle == ResizeHandle.Top

    val rawW = (r - l).coerceAtLeast(minNormW)
    val rawH = (b - t).coerceAtLeast(minNormH)
    var targetW: Float
    var targetH: Float
    if (abs(dx) * rotW >= abs(dy) * rotH) {
        targetW = rawW
        targetH = targetW / normRatio
    } else {
        targetH = rawH
        targetW = targetH * normRatio
    }

    val maxW = if (anchorRight) base.right - bounds.left else bounds.right - base.left
    val maxH = if (anchorBottom) base.bottom - bounds.top else bounds.bottom - base.top
    if (targetW > maxW) {
        targetW = maxW
        targetH = targetW / normRatio
    }
    if (targetH > maxH) {
        targetH = maxH
        targetW = targetH * normRatio
    }
    if (targetW < minNormW) {
        targetW = minNormW
        targetH = targetW / normRatio
    }
    if (targetH < minNormH) {
        targetH = minNormH
        targetW = targetH * normRatio
    }

    val finalL = if (anchorRight) base.right - targetW else base.left
    val finalR = if (anchorRight) base.right else base.left + targetW
    val finalT = if (anchorBottom) base.bottom - targetH else base.top
    val finalB = if (anchorBottom) base.bottom else base.top + targetH
    return NormalizedRect(finalL, finalT, finalR, finalB).normalized()
}

private fun distance(a: Offset, b: Offset): Float = hypot(a.x - b.x, a.y - b.y)
