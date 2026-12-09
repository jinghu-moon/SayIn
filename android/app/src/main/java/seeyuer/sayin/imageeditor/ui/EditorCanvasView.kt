package seeyuer.sayin.imageeditor.ui

import android.graphics.Bitmap
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import seeyuer.sayin.imageeditor.gesture.EditorGestureHost
import seeyuer.sayin.imageeditor.gesture.handleEditorGestures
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val BRAND_BLUE_ARGB = 0xFF1F75DB.toInt()
private const val EDITOR_BG_ARGB = 0xFF0B0B0D.toInt()
private const val CROP_SCRIM_ARGB = 0xA6000000.toInt()

private object EditorMotion {
    fun <T> spatialSpring() = spring<T>(dampingRatio = 0.88f, stiffness = 430f)
    fun <T> snappySpring() = spring<T>(dampingRatio = 0.84f, stiffness = 600f)
}

private class MutableGestureHost(
    override val interaction: ActiveInteractionState,
    override val layerCache: EditorLayerCache,
    override val handleHitRadiusPx: Float,
    override val minStrokeSamplePx: Float,
    private val nextIdProvider: () -> Long,
    private val commitCallback: (ImageEditSpec) -> Unit,
    private val transformCallback: (Float, Offset) -> Unit,
    private val hapticCallback: () -> Unit,
) : EditorGestureHost {
    override var spec: ImageEditSpec = ImageEditSpec()
    override var tool: EditorTool = EditorTool.RedactRect
    override var mosaicMode: MosaicMode = MosaicMode.Brush
    override var activeColorArgb: Int = 0xFF121212.toInt()
    override var brushWidthRatio: Float = 0.018f
    override var mosaicWidthRatio: Float = 0.055f
    override var cropAspectRatio: CropAspectRatio = CropAspectRatio.Free
    override var transform: ViewportTransform = ViewportTransform(
        srcWidth = 1f,
        srcHeight = 1f,
        rotationTurns = 0,
        cropRectInSrc = NormalizedRect.Full,
        viewportRect = Rect.Zero,
        isCropMode = false,
    )

    override fun nextOpId(): Long = nextIdProvider()
    override fun onCommitSpec(next: ImageEditSpec) = commitCallback(next)
    override fun onTransformChanged(scale: Float, pan: Offset) = transformCallback(scale, pan)
    override fun onHapticFeedback() = hapticCallback()
}

private class MotionAnchorState(
    var lastTurns: Int,
    var lastBaseScale: Float,
    var lastRenderedCrop: NormalizedRect,
)

internal val EditorCanvasTopInset = 78.dp
internal val EditorCanvasBottomInset = 164.dp

@Composable
fun EditorCanvasView(
    displayBitmap: Bitmap,
    naturalWidth: Int,
    naturalHeight: Int,
    spec: ImageEditSpec,
    tool: EditorTool,
    mosaicMode: MosaicMode,
    activeColorArgb: Int,
    brushWidthRatio: Float,
    mosaicWidthRatio: Float,
    cropAspectRatio: CropAspectRatio,
    userScale: Float,
    userPan: Offset,
    interaction: ActiveInteractionState,
    layerCache: EditorLayerCache?,
    gesturesEnabled: Boolean,
    onNextOpId: () -> Long,
    onCommitSpec: (ImageEditSpec) -> Unit,
    onTransformChanged: (Float, Offset) -> Unit,
    onDeleteSelectedRedact: () -> Unit,
    onViewportTransformReady: (ViewportTransform) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val topInsetPx = with(density) { EditorCanvasTopInset.toPx() }
    val bottomInsetPx = with(density) { EditorCanvasBottomInset.toPx() }
    val cropSideInsetPx = with(density) { 22.dp.toPx() }
    val handleHitRadiusPx = with(density) { 22.dp.toPx() }
    val minStrokeSamplePx = with(density) { 1.5.dp.toPx() }

    val isCropMode = tool == EditorTool.Crop

    val fullViewportRect = remember(canvasSize, topInsetPx, bottomInsetPx) {
        if (canvasSize.width == 0 || canvasSize.height == 0) {
            Rect.Zero
        } else {
            Rect(
                left = 0f,
                top = topInsetPx,
                right = canvasSize.width.toFloat(),
                bottom = (canvasSize.height - bottomInsetPx).coerceAtLeast(topInsetPx + 1f),
            )
        }
    }

    val targetViewportRect = remember(fullViewportRect, isCropMode, cropSideInsetPx) {
        if (fullViewportRect == Rect.Zero || !isCropMode) {
            fullViewportRect
        } else {
            Rect(
                left = cropSideInsetPx,
                top = fullViewportRect.top,
                right = (fullViewportRect.right - cropSideInsetPx).coerceAtLeast(cropSideInsetPx + 1f),
                bottom = fullViewportRect.bottom,
            )
        }
    }

    val transform = remember(
        naturalWidth,
        naturalHeight,
        spec.normalizedTurns,
        spec.cropRect,
        targetViewportRect,
        isCropMode,
        userScale,
        userPan,
    ) {
        ViewportTransform(
            srcWidth = naturalWidth.toFloat().coerceAtLeast(1f),
            srcHeight = naturalHeight.toFloat().coerceAtLeast(1f),
            rotationTurns = spec.normalizedTurns,
            cropRectInSrc = spec.cropRect,
            viewportRect = targetViewportRect,
            isCropMode = isCropMode,
            userScale = userScale,
            userPan = userPan,
        )
    }

    LaunchedEffect(transform) {
        onViewportTransformReady(transform)
    }

    // 纯绘制期 Animatable 通道（绝不在 Composition 阶段读取 .value）
    val cropTransition = remember { Animatable(if (isCropMode) 1f else 0f) }
    val visualRotationOffset = remember { Animatable(0f) }
    val visualScaleFactor = remember { Animatable(1f) }
    val animatedCropInSrc: Animatable<Rect, AnimationVector4D> = remember {
        Animatable(spec.cropRect.toComposeRect(), Rect.VectorConverter)
    }

    val motionAnchor = remember {
        MotionAnchorState(
            lastTurns = spec.normalizedTurns,
            lastBaseScale = transform.baseScale,
            lastRenderedCrop = spec.cropRect,
        )
    }

    // 1. 裁剪模式 <-> 编辑模式：视口平滑推拉 + 双指缩放柔和归位
    LaunchedEffect(isCropMode) {
        val target = if (isCropMode) 1f else 0f
        cropTransition.animateTo(target, EditorMotion.spatialSpring())
        if (isCropMode && (userScale != 1f || userPan != Offset.Zero)) {
            onTransformChanged(1f, Offset.Zero)
        }
    }

    // 2. 90° 阻尼弹簧旋转 + 缩放比无缝接管
    LaunchedEffect(spec.normalizedTurns) {
        val newTurns = spec.normalizedTurns
        val oldTurns = motionAnchor.lastTurns
        if (newTurns != oldTurns && fullViewportRect.width > 0f) {
            val rawDeltaTurns = ((newTurns - oldTurns) % 4 + 4) % 4
            val deltaDeg = when (rawDeltaTurns) {
                1 -> 90f
                2 -> 180f
                3 -> -90f
                else -> 0f
            }
            val newBaseScale = transform.baseScale.coerceAtLeast(1e-4f)
            val currentVisualScale = motionAnchor.lastBaseScale * visualScaleFactor.value
            val startScaleFactor = (currentVisualScale / newBaseScale).coerceIn(0.25f, 4f)
            val startAngle = visualRotationOffset.value - deltaDeg

            motionAnchor.lastTurns = newTurns
            motionAnchor.lastBaseScale = newBaseScale

            visualRotationOffset.snapTo(startAngle)
            visualScaleFactor.snapTo(startScaleFactor)
            coroutineScope {
                launch { visualRotationOffset.animateTo(0f, EditorMotion.snappySpring()) }
                launch { visualScaleFactor.animateTo(1f, EditorMotion.snappySpring()) }
            }
        } else {
            motionAnchor.lastTurns = newTurns
            motionAnchor.lastBaseScale = transform.baseScale
        }
    }

    LaunchedEffect(transform.baseScale) {
        if (motionAnchor.lastTurns == spec.normalizedTurns && !visualScaleFactor.isRunning) {
            motionAnchor.lastBaseScale = transform.baseScale
        }
    }

    // 3. 裁剪框比例预设 / 复位 / 撤销时弹簧形变
    LaunchedEffect(spec.cropRect) {
        val target = spec.cropRect.toComposeRect()
        if (spec.cropRect == motionAnchor.lastRenderedCrop) {
            animatedCropInSrc.snapTo(target)
        } else {
            motionAnchor.lastRenderedCrop = spec.cropRect
            animatedCropInSrc.animateTo(target, EditorMotion.snappySpring())
        }
    }

    val drawResources = remember(density) { EditorDrawResources(density.density) }
    val liveViewport = remember { LiveDrawViewport() }

    val gestureHost = remember(layerCache, interaction) {
        layerCache?.let { cache ->
            MutableGestureHost(
                interaction = interaction,
                layerCache = cache,
                handleHitRadiusPx = handleHitRadiusPx,
                minStrokeSamplePx = minStrokeSamplePx,
                nextIdProvider = onNextOpId,
                commitCallback = onCommitSpec,
                transformCallback = onTransformChanged,
                hapticCallback = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
            )
        }
    }
    gestureHost?.apply {
        this.spec = spec
        this.tool = tool
        this.mosaicMode = mosaicMode
        this.activeColorArgb = activeColorArgb
        this.brushWidthRatio = brushWidthRatio
        this.mosaicWidthRatio = mosaicWidthRatio
        this.cropAspectRatio = cropAspectRatio
        this.transform = transform
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(EDITOR_BG_ARGB))
            .onSizeChanged { canvasSize = it },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (gestureHost != null && gesturesEnabled) {
                        Modifier.pointerInput(gestureHost) {
                            handleEditorGestures(gestureHost)
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (fullViewportRect.width <= 0f || fullViewportRect.height <= 0f) return@Canvas

            @Suppress("UNUSED_VARIABLE")
            val tick = interaction.drawTick
            val cropP = cropTransition.value
            val rotDeg = visualRotationOffset.value
            val rotScale = visualScaleFactor.value

            val activeCropInSrc = interaction.draggingCropOverride ?: animatedCropInSrc.value.toNormalizedRect()
            motionAnchor.lastRenderedCrop = activeCropInSrc

            liveViewport.evaluate(
                base = transform,
                fullViewport = fullViewportRect,
                cropSideInsetPx = cropSideInsetPx,
                cropProgress = cropP,
                liveCropInSrc = activeCropInSrc,
            )

            val alphaP = cropP.coerceIn(0f, 1f)
            val isSpinning = abs(rotDeg) > 0.05f || abs(rotScale - 1f) > 0.001f

            drawIntoCanvas { composeCanvas ->
                val native = composeCanvas.nativeCanvas
                val workW = (layerCache?.workWidth ?: displayBitmap.width).toFloat()
                val workH = (layerCache?.workHeight ?: displayBitmap.height).toFloat()

                liveViewport.buildBitmapMatrix(
                    displayBitmap.width.toFloat(),
                    displayBitmap.height.toFloat(),
                    drawResources.displayMatrix,
                )
                liveViewport.buildBitmapMatrix(workW, workH, drawResources.workMatrix)

                val contentSave = native.save()
                if (isSpinning) {
                    native.translate(liveViewport.pivotX, liveViewport.pivotY)
                    native.rotate(rotDeg)
                    native.scale(rotScale, rotScale)
                    native.translate(-liveViewport.pivotX, -liveViewport.pivotY)
                }

                val clipTarget = if (alphaP <= 0.001f) liveViewport.cropScreenRectF else liveViewport.fullScreenRectF
                native.clipRect(clipTarget)

                // 1. 底层原图
                native.drawBitmap(displayBitmap, drawResources.displayMatrix, drawResources.bitmapPaint)

                if (layerCache != null) {
                    // 2. 半分辨率马赛克离屏层
                    liveViewport.buildBitmapMatrix(
                        layerCache.mosaicWidth.toFloat(),
                        layerCache.mosaicHeight.toFloat(),
                        drawResources.mosaicMatrix,
                    )
                    native.drawBitmap(
                        layerCache.mosaicImageBitmap.asAndroidBitmap(),
                        drawResources.mosaicMatrix,
                        drawResources.bitmapPaint,
                    )

                    // 3. 静态画笔层 + 正在画的 1 条活跃轨迹
                    native.drawBitmap(
                        layerCache.inkImageBitmap.asAndroidBitmap(),
                        drawResources.workMatrix,
                        drawResources.bitmapPaint,
                    )
                    if (interaction.isDrawingBrush) {
                        native.save()
                        native.concat(drawResources.workMatrix)
                        drawResources.activeBrushPaint.color = interaction.activeBrushColorArgb
                        drawResources.activeBrushPaint.strokeWidth =
                            interaction.activeBrushWidthRatio * min(workW, workH)
                        native.drawPath(interaction.activeBrushPath, drawResources.activeBrushPaint)
                        native.restore()
                    }
                }

                // 4. 顶层矢量矩形遮挡
                native.save()
                native.concat(drawResources.workMatrix)
                for (op in spec.ops) {
                    if (op is EditOp.RedactRect) {
                        val rectNorm = if (op.id == interaction.selectedRedactId && interaction.draggingRedactOverride != null) {
                            interaction.draggingRedactOverride!!
                        } else {
                            op.rect
                        }
                        drawResources.redactFillPaint.color = op.colorArgb or 0xFF000000.toInt()
                        drawResources.tempRectF.set(
                            rectNorm.left * workW,
                            rectNorm.top * workH,
                            rectNorm.right * workW,
                            rectNorm.bottom * workH,
                        )
                        native.drawRect(drawResources.tempRectF, drawResources.redactFillPaint)
                    }
                }
                native.restore()

                // 5. 拉框草稿矩形
                interaction.draftRectInSrc?.let { draft ->
                    liveViewport.mapSrcRectToScreen(draft, drawResources.tempRectF)
                    native.drawRect(drawResources.tempRectF, drawResources.draftFillPaint)
                    native.drawRect(drawResources.tempRectF, drawResources.draftStrokePaint)
                    drawCornerCircles(native, drawResources.tempRectF, drawResources)
                }

                // 6. 裁剪叠加层（跟随图像整体旋转，平滑淡入淡出）
                if (alphaP > 0.001f) {
                    drawCropFrameOverlay(
                        canvas = native,
                        fullRect = liveViewport.fullScreenRectF,
                        cropRect = liveViewport.cropScreenRectF,
                        alphaFraction = alphaP,
                        res = drawResources,
                    )
                }

                native.restoreToCount(contentSave)

                // 7. 选中矩形遮挡控制框
                if (tool == EditorTool.RedactRect && alphaP < 0.05f && interaction.selectedRedactId != null) {
                    val selectedOp = spec.ops.firstOrNull { it.id == interaction.selectedRedactId } as? EditOp.RedactRect
                    if (selectedOp != null) {
                        val activeNorm = interaction.draggingRedactOverride ?: selectedOp.rect
                        liveViewport.mapSrcRectToScreen(activeNorm, drawResources.tempRectF)
                        native.drawRect(drawResources.tempRectF, drawResources.selectionStrokePaint)
                        drawCornerCircles(native, drawResources.tempRectF, drawResources)
                    }
                }

                // 8. 裁剪框底部实时像素尺寸胶囊
                if (alphaP > 0.05f) {
                    val spinFade = (1f - abs(rotDeg) / 42f).coerceIn(0f, 1f)
                    val badgeAlpha = alphaP * spinFade
                    if (badgeAlpha > 0.02f) {
                        val liveCropRot = RotationMath.srcRectToRotRect(activeCropInSrc, transform.turns)
                        val pixelW = max(1, (liveCropRot.width * transform.rotWidth).roundToInt())
                        val pixelH = max(1, (liveCropRot.height * transform.rotHeight).roundToInt())
                        drawCropSizeBadge(
                            canvas = native,
                            cropRect = liveViewport.cropScreenRectF,
                            pixelW = pixelW,
                            pixelH = pixelH,
                            alphaFraction = badgeAlpha,
                            res = drawResources,
                        )
                    }
                }
            }
        }

        // 选中矩形遮挡右上角悬浮删除按钮
        if (gesturesEnabled && tool == EditorTool.RedactRect && !interaction.isInteracting && interaction.selectedRedactId != null) {
            val selectedOp = spec.ops.firstOrNull { it.id == interaction.selectedRedactId } as? EditOp.RedactRect
            if (selectedOp != null && canvasSize.width > 0) {
                val sr = transform.srcRectToScreenRect(selectedOp.rect)
                val btnSizePx = with(density) { 36.dp.toPx() }
                val gapPx = with(density) { 10.dp.toPx() }
                val maxX = (canvasSize.width - btnSizePx - gapPx).coerceAtLeast(gapPx)
                val maxY = (canvasSize.height - bottomInsetPx - btnSizePx).coerceAtLeast(topInsetPx)
                val x = (sr.right - btnSizePx * 0.5f).coerceIn(gapPx, maxX)
                val y = (sr.top - btnSizePx - gapPx).coerceIn(topInsetPx, maxY)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF3E1C22))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDeleteSelectedRedact,
                        ),
                ) {
                    EditorVectorIcon(
                        icon = EditorIconType.Trash,
                        tint = Color(0xFFFF7A85),
                        size = 18.dp,
                    )
                }
            }
        }
    }
}

private class LiveDrawViewport {
    private var srcWidth = 1f
    private var srcHeight = 1f
    private var rotWidth = 1f
    private var rotHeight = 1f
    private var turns = 0

    private var fitCx = 0f
    private var fitCy = 0f
    private var scale = 1f
    private var vpCx = 0f
    private var vpCy = 0f
    private var panX = 0f
    private var panY = 0f

    var pivotX = 0f
        private set
    var pivotY = 0f
        private set

    val fullScreenRectF = RectF()
    val cropScreenRectF = RectF()

    private val tempRotMatrix = Matrix()

    fun evaluate(
        base: ViewportTransform,
        fullViewport: Rect,
        cropSideInsetPx: Float,
        cropProgress: Float,
        liveCropInSrc: NormalizedRect,
    ) {
        srcWidth = base.srcWidth
        srcHeight = base.srcHeight
        rotWidth = base.rotWidth
        rotHeight = base.rotHeight
        turns = base.turns

        val sideInset = (cropSideInsetPx * cropProgress).coerceAtLeast(0f)
        val vpL = fullViewport.left + sideInset
        val vpR = (fullViewport.right - sideInset).coerceAtLeast(vpL + 1f)
        val vpW = (vpR - vpL).coerceAtLeast(1f)
        val vpH = fullViewport.height.coerceAtLeast(1f)
        vpCx = (vpL + vpR) * 0.5f
        vpCy = (fullViewport.top + fullViewport.bottom) * 0.5f

        val cropRot = base.cropRectInRot
        val fitL = lerpFloat(cropRot.left * rotWidth, 0f, cropProgress)
        val fitT = lerpFloat(cropRot.top * rotHeight, 0f, cropProgress)
        val fitR = lerpFloat(cropRot.right * rotWidth, rotWidth, cropProgress)
        val fitB = lerpFloat(cropRot.bottom * rotHeight, rotHeight, cropProgress)
        val fitW = (fitR - fitL).coerceAtLeast(1f)
        val fitH = (fitB - fitT).coerceAtLeast(1f)
        fitCx = (fitL + fitR) * 0.5f
        fitCy = (fitT + fitB) * 0.5f

        val baseScale = min(vpW / fitW, vpH / fitH)
        val clampedP = cropProgress.coerceIn(0f, 1f)
        val interpUserScale = lerpFloat(base.userScale, 1f, clampedP)
        scale = baseScale * interpUserScale
        panX = lerpFloat(base.effectivePan.x, 0f, clampedP)
        panY = lerpFloat(base.effectivePan.y, 0f, clampedP)

        pivotX = vpCx + panX
        pivotY = vpCy + panY

        fullScreenRectF.set(
            rotPxToScreenX(0f),
            rotPxToScreenY(0f),
            rotPxToScreenX(rotWidth),
            rotPxToScreenY(rotHeight),
        )
        mapSrcRectToScreen(liveCropInSrc, cropScreenRectF)
    }

    fun buildBitmapMatrix(bitmapW: Float, bitmapH: Float, out: Matrix) {
        out.reset()
        if (bitmapW != srcWidth || bitmapH != srcHeight) {
            out.postScale(srcWidth / bitmapW, srcHeight / bitmapH)
        }
        RotationMath.buildSrcPxToRotPxMatrix(srcWidth, srcHeight, turns, tempRotMatrix)
        out.postConcat(tempRotMatrix)
        out.postTranslate(-fitCx, -fitCy)
        out.postScale(scale, scale)
        out.postTranslate(pivotX, pivotY)
    }

    fun mapSrcRectToScreen(rectInSrc: NormalizedRect, out: RectF) {
        val rotRect = RotationMath.srcRectToRotRect(rectInSrc, turns)
        out.set(
            rotPxToScreenX(rotRect.left * rotWidth),
            rotPxToScreenY(rotRect.top * rotHeight),
            rotPxToScreenX(rotRect.right * rotWidth),
            rotPxToScreenY(rotRect.bottom * rotHeight),
        )
    }

    private fun rotPxToScreenX(rxPx: Float): Float = (rxPx - fitCx) * scale + pivotX
    private fun rotPxToScreenY(ryPx: Float): Float = (ryPx - fitCy) * scale + pivotY
}

private fun drawCornerCircles(
    canvas: android.graphics.Canvas,
    rect: RectF,
    res: EditorDrawResources,
) {
    val r = res.handleRadiusPx
    canvas.drawCircle(rect.left, rect.top, r, res.handleFillPaint)
    canvas.drawCircle(rect.left, rect.top, r, res.handleStrokePaint)
    canvas.drawCircle(rect.right, rect.top, r, res.handleFillPaint)
    canvas.drawCircle(rect.right, rect.top, r, res.handleStrokePaint)
    canvas.drawCircle(rect.left, rect.bottom, r, res.handleFillPaint)
    canvas.drawCircle(rect.left, rect.bottom, r, res.handleStrokePaint)
    canvas.drawCircle(rect.right, rect.bottom, r, res.handleFillPaint)
    canvas.drawCircle(rect.right, rect.bottom, r, res.handleStrokePaint)
}

private fun drawCropFrameOverlay(
    canvas: android.graphics.Canvas,
    fullRect: RectF,
    cropRect: RectF,
    alphaFraction: Float,
    res: EditorDrawResources,
) {
    res.cropScrimPaint.color = lerpArgb(EDITOR_BG_ARGB, CROP_SCRIM_ARGB, alphaFraction)
    val scrim = res.cropScrimPaint
    canvas.drawRect(fullRect.left, fullRect.top, fullRect.right, cropRect.top, scrim)
    canvas.drawRect(fullRect.left, cropRect.bottom, fullRect.right, fullRect.bottom, scrim)
    canvas.drawRect(fullRect.left, cropRect.top, cropRect.left, cropRect.bottom, scrim)
    canvas.drawRect(cropRect.right, cropRect.top, fullRect.right, cropRect.bottom, scrim)

    res.cropGridPaint.alpha = (0x55 * alphaFraction).roundToInt()
    val thirdW = cropRect.width() / 3f
    val thirdH = cropRect.height() / 3f
    for (i in 1..2) {
        val x = cropRect.left + thirdW * i
        val y = cropRect.top + thirdH * i
        canvas.drawLine(x, cropRect.top, x, cropRect.bottom, res.cropGridPaint)
        canvas.drawLine(cropRect.left, y, cropRect.right, y, res.cropGridPaint)
    }

    res.cropBorderPaint.alpha = (0xCC * alphaFraction).roundToInt()
    canvas.drawRect(cropRect, res.cropBorderPaint)

    res.cropBracketPaint.alpha = (0xFF * alphaFraction).roundToInt()
    val arm = min(res.cropBracketLenPx, min(cropRect.width(), cropRect.height()) * 0.35f)
    val p = res.cropBracketPaint
    canvas.drawLine(cropRect.left, cropRect.top, cropRect.left + arm, cropRect.top, p)
    canvas.drawLine(cropRect.left, cropRect.top, cropRect.left, cropRect.top + arm, p)
    canvas.drawLine(cropRect.right - arm, cropRect.top, cropRect.right, cropRect.top, p)
    canvas.drawLine(cropRect.right, cropRect.top, cropRect.right, cropRect.top + arm, p)
    canvas.drawLine(cropRect.left, cropRect.bottom, cropRect.left + arm, cropRect.bottom, p)
    canvas.drawLine(cropRect.left, cropRect.bottom - arm, cropRect.left, cropRect.bottom, p)
    canvas.drawLine(cropRect.right - arm, cropRect.bottom, cropRect.right, cropRect.bottom, p)
    canvas.drawLine(cropRect.right, cropRect.bottom - arm, cropRect.right, cropRect.bottom, p)
}

private fun drawCropSizeBadge(
    canvas: android.graphics.Canvas,
    cropRect: RectF,
    pixelW: Int,
    pixelH: Int,
    alphaFraction: Float,
    res: EditorDrawResources,
) {
    val label = "$pixelW × $pixelH"
    val textW = res.sizeBadgeTextPaint.measureText(label)
    val pillW = textW + res.sizeBadgePadH * 2f
    val pillH = res.sizeBadgeHeight
    val cx = cropRect.centerX()
    val top = cropRect.bottom + res.sizeBadgeMarginTop
    res.tempRectF.set(cx - pillW * 0.5f, top, cx + pillW * 0.5f, top + pillH)

    res.sizeBadgeBgPaint.alpha = (0xCC * alphaFraction).roundToInt()
    res.sizeBadgeTextPaint.alpha = (0xFF * alphaFraction).roundToInt()
    canvas.drawRoundRect(res.tempRectF, pillH * 0.5f, pillH * 0.5f, res.sizeBadgeBgPaint)
    val baseline = res.tempRectF.centerY() - (res.sizeBadgeTextPaint.descent() + res.sizeBadgeTextPaint.ascent()) * 0.5f
    canvas.drawText(label, cx, baseline, res.sizeBadgeTextPaint)
}

private fun NormalizedRect.toComposeRect(): Rect = Rect(left, top, right, bottom)
private fun Rect.toNormalizedRect(): NormalizedRect = NormalizedRect(left, top, right, bottom)
private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float = start + (stop - start) * fraction

private fun lerpArgb(startArgb: Int, endArgb: Int, fraction: Float): Int {
    val t = fraction.coerceIn(0f, 1f)
    val sa = (startArgb ushr 24) and 0xFF
    val sr = (startArgb ushr 16) and 0xFF
    val sg = (startArgb ushr 8) and 0xFF
    val sb = startArgb and 0xFF

    val ea = (endArgb ushr 24) and 0xFF
    val er = (endArgb ushr 16) and 0xFF
    val eg = (endArgb ushr 8) and 0xFF
    val eb = endArgb and 0xFF

    val a = (sa + (ea - sa) * t).roundToInt()
    val r = (sr + (er - sr) * t).roundToInt()
    val g = (sg + (eg - sg) * t).roundToInt()
    val b = (sb + (eb - sb) * t).roundToInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

private class EditorDrawResources(density: Float) {
    val displayMatrix = Matrix()
    val workMatrix = Matrix()
    val mosaicMatrix = Matrix()
    val tempRectF = RectF()

    val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    val activeBrushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    val redactFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    val draftFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x331F75DB
    }

    val draftStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = BRAND_BLUE_ARGB
        strokeWidth = 2.2f * density
        pathEffect = DashPathEffect(floatArrayOf(7f * density, 5f * density), 0f)
    }

    val selectionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = BRAND_BLUE_ARGB
        strokeWidth = 2.4f * density
    }

    val handleRadiusPx = 7.5f * density
    val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = BRAND_BLUE_ARGB
        strokeWidth = 2.4f * density
    }

    val cropScrimPaint = Paint().apply { style = Paint.Style.FILL }
    val cropGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55FFFFFF
        strokeWidth = 1f * density
    }
    val cropBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCCFFFFFF.toInt()
        strokeWidth = 1.2f * density
    }
    val cropBracketLenPx = 20f * density
    val cropBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 3.5f * density
    }

    val sizeBadgeHeight = 24f * density
    val sizeBadgePadH = 10f * density
    val sizeBadgeMarginTop = 10f * density
    val sizeBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xCC1E1E22.toInt()
    }
    val sizeBadgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
}
