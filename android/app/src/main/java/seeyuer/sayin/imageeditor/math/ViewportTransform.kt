package seeyuer.sayin.imageeditor.math

import android.graphics.Matrix
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.NormalizedRect
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 正交 90° 旋转坐标映射（屏幕坐标系 y 轴向下，顺时针旋转）。
 */
object RotationMath {
    fun srcNormToRotNorm(u: Float, v: Float, turns: Int): Offset = when (((turns % 4) + 4) % 4) {
        0 -> Offset(u, v)
        1 -> Offset(1f - v, u)
        2 -> Offset(1f - u, 1f - v)
        else -> Offset(v, 1f - u)
    }

    fun rotNormToSrcNorm(rx: Float, ry: Float, turns: Int): Offset = when (((turns % 4) + 4) % 4) {
        0 -> Offset(rx, ry)
        1 -> Offset(ry, 1f - rx)
        2 -> Offset(1f - rx, 1f - ry)
        else -> Offset(1f - ry, rx)
    }

    fun srcRectToRotRect(rect: NormalizedRect, turns: Int): NormalizedRect {
        val p1 = srcNormToRotNorm(rect.left, rect.top, turns)
        val p2 = srcNormToRotNorm(rect.right, rect.bottom, turns)
        return NormalizedRect(
            left = min(p1.x, p2.x),
            top = min(p1.y, p2.y),
            right = max(p1.x, p2.x),
            bottom = max(p1.y, p2.y),
        )
    }

    fun rotRectToSrcRect(rect: NormalizedRect, turns: Int): NormalizedRect {
        val p1 = rotNormToSrcNorm(rect.left, rect.top, turns)
        val p2 = rotNormToSrcNorm(rect.right, rect.bottom, turns)
        return NormalizedRect(
            left = min(p1.x, p2.x),
            top = min(p1.y, p2.y),
            right = max(p1.x, p2.x),
            bottom = max(p1.y, p2.y),
        )
    }

    /** 将原图物理像素空间 [0, srcW]×[0, srcH] 映射到旋转后像素空间 [0, rotW]×[0, rotH] */
    fun buildSrcPxToRotPxMatrix(srcW: Float, srcH: Float, turns: Int, out: Matrix = Matrix()): Matrix {
        out.reset()
        when (((turns % 4) + 4) % 4) {
            0 -> Unit
            1 -> {
                out.postRotate(90f)
                out.postTranslate(srcH, 0f)
            }
            2 -> {
                out.postRotate(180f)
                out.postTranslate(srcW, srcH)
            }
            else -> {
                out.postRotate(270f)
                out.postTranslate(0f, srcW)
            }
        }
        return out
    }
}

@Immutable
data class ViewportTransform(
    val srcWidth: Float,
    val srcHeight: Float,
    val rotationTurns: Int,
    val cropRectInSrc: NormalizedRect,
    val viewportRect: Rect,
    val isCropMode: Boolean,
    val userScale: Float = 1f,
    val userPan: Offset = Offset.Zero,
    val safeViewportRect: Rect = viewportRect,
    val fillViewport: Boolean = false,
) {
    val turns: Int = ((rotationTurns % 4) + 4) % 4
    val rotWidth: Float = if (turns % 2 == 0) srcWidth else srcHeight
    val rotHeight: Float = if (turns % 2 == 0) srcHeight else srcWidth

    val cropRectInRot: NormalizedRect = RotationMath.srcRectToRotRect(cropRectInSrc, turns)

    /** 旋转后像素空间中，当前应该适配到安全视口的内容框 */
    private val fitBoxRotPx: Rect = if (isCropMode) {
        Rect(0f, 0f, rotWidth, rotHeight)
    } else {
        Rect(
            left = cropRectInRot.left * rotWidth,
            top = cropRectInRot.top * rotHeight,
            right = cropRectInRot.right * rotWidth,
            bottom = cropRectInRot.bottom * rotHeight,
        )
    }

    val baseScale: Float = run {
        if (viewportRect.width <= 0f || viewportRect.height <= 0f || fitBoxRotPx.width <= 0f || fitBoxRotPx.height <= 0f) {
            1f
        } else {
            val widthScale = viewportRect.width / fitBoxRotPx.width
            val heightScale = viewportRect.height / fitBoxRotPx.height
            if (fillViewport && !isCropMode) max(widthScale, heightScale) else min(widthScale, heightScale)
        }
    }

    val effectiveScale: Float = if (isCropMode) baseScale else baseScale * userScale.coerceIn(MIN_SCALE, MAX_SCALE)
    val effectivePan: Offset = if (isCropMode) Offset.Zero else clampPan(userPan, effectiveScale)

    /** 当前旋转后完整图像在屏幕上的矩形 */
    val fullImageScreenRect: Rect
        get() {
            val tl = rotPxToScreen(0f, 0f)
            val br = rotPxToScreen(rotWidth, rotHeight)
            return Rect(tl.x, tl.y, br.x, br.y)
        }

    /** 当前裁剪框在屏幕上的矩形 */
    val cropScreenRect: Rect
        get() {
            val tl = rotPxToScreen(cropRectInRot.left * rotWidth, cropRectInRot.top * rotHeight)
            val br = rotPxToScreen(cropRectInRot.right * rotWidth, cropRectInRot.bottom * rotHeight)
            return Rect(tl.x, tl.y, br.x, br.y)
        }

    /** 裁剪后的最终输出像素宽高（用于底部实时尺寸胶囊） */
    val outputPixelSize: Pair<Int, Int>
        get() = Pair(
            max(1, (cropRectInRot.width * rotWidth).roundToInt()),
            max(1, (cropRectInRot.height * rotHeight).roundToInt()),
        )

    fun rotPxToScreen(rxPx: Float, ryPx: Float): Offset = Offset(
        x = (rxPx - fitBoxRotPx.center.x) * effectiveScale + viewportRect.center.x + effectivePan.x,
        y = (ryPx - fitBoxRotPx.center.y) * effectiveScale + viewportRect.center.y + effectivePan.y,
    )

    fun screenToRotPx(screen: Offset): Offset = Offset(
        x = (screen.x - viewportRect.center.x - effectivePan.x) / effectiveScale + fitBoxRotPx.center.x,
        y = (screen.y - viewportRect.center.y - effectivePan.y) / effectiveScale + fitBoxRotPx.center.y,
    )

    fun srcNormToScreen(u: Float, v: Float): Offset {
        val rotNorm = RotationMath.srcNormToRotNorm(u, v, turns)
        return rotPxToScreen(rotNorm.x * rotWidth, rotNorm.y * rotHeight)
    }

    fun screenToSrcNorm(screen: Offset, clampToCrop: Boolean = false): Offset {
        val rotPx = screenToRotPx(screen)
        val rx = (rotPx.x / rotWidth).let {
            if (clampToCrop) it.coerceIn(cropRectInRot.left, cropRectInRot.right) else it.coerceIn(0f, 1f)
        }
        val ry = (rotPx.y / rotHeight).let {
            if (clampToCrop) it.coerceIn(cropRectInRot.top, cropRectInRot.bottom) else it.coerceIn(0f, 1f)
        }
        return RotationMath.rotNormToSrcNorm(rx, ry, turns)
    }

    fun srcRectToScreenRect(rectInSrc: NormalizedRect): Rect {
        val p1 = srcNormToScreen(rectInSrc.left, rectInSrc.top)
        val p2 = srcNormToScreen(rectInSrc.right, rectInSrc.bottom)
        return Rect(min(p1.x, p2.x), min(p1.y, p2.y), max(p1.x, p2.x), max(p1.y, p2.y))
    }

    fun screenRectToSrcRect(screenRect: Rect): NormalizedRect {
        val p1 = screenToSrcNorm(Offset(screenRect.left, screenRect.top), clampToCrop = true)
        val p2 = screenToSrcNorm(Offset(screenRect.right, screenRect.bottom), clampToCrop = true)
        return NormalizedRect(
            left = min(p1.x, p2.x),
            top = min(p1.y, p2.y),
            right = max(p1.x, p2.x),
            bottom = max(p1.y, p2.y),
        )
    }

    /**
     * 屏幕像素长度 -> 原图短边归一化长度（用于精确将 44.dp 热区或笔触换算到原图空间）。
     */
    fun screenPxToShortEdgeRatio(screenPx: Float): Float {
        val shortEdge = min(srcWidth, srcHeight).coerceAtLeast(1f)
        return screenPx / (effectiveScale * shortEdge)
    }

    /**
     * 生成将「指定工作图尺寸 [bitmapW, bitmapH]」直接映射到「屏幕像素空间」的 Matrix。
     */
    fun buildBitmapToScreenMatrix(bitmapW: Float, bitmapH: Float, out: Matrix = Matrix()): Matrix {
        out.reset()
        if (bitmapW != srcWidth || bitmapH != srcHeight) {
            out.postScale(srcWidth / bitmapW, srcHeight / bitmapH)
        }
        val rotM = RotationMath.buildSrcPxToRotPxMatrix(srcWidth, srcHeight, turns)
        out.postConcat(rotM)
        out.postTranslate(-fitBoxRotPx.center.x, -fitBoxRotPx.center.y)
        out.postScale(effectiveScale, effectiveScale)
        out.postTranslate(viewportRect.center.x + effectivePan.x, viewportRect.center.y + effectivePan.y)
        return out
    }

    /**
     * 以双指中心 centroid 为锚点计算新的 (userScale, userPan)，并严格夹紧在视口边界内。
     */
    fun applyZoomAndPan(
        centroid: Offset,
        zoomChange: Float,
        panChange: Offset,
    ): Pair<Float, Offset> {
        val nextUserScale = (userScale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
        val nextEffectiveScale = baseScale * nextUserScale
        val factor = nextEffectiveScale / effectiveScale

        val dx = centroid.x - viewportRect.center.x - effectivePan.x
        val dy = centroid.y - viewportRect.center.y - effectivePan.y

        val rawPan = Offset(
            x = centroid.x - viewportRect.center.x - dx * factor + panChange.x,
            y = centroid.y - viewportRect.center.y - dy * factor + panChange.y,
        )
        return nextUserScale to clampPan(rawPan, nextEffectiveScale)
    }

    fun clampPan(pan: Offset, scale: Float = effectiveScale): Offset {
        val halfContentW = fitBoxRotPx.width * scale * 0.5f
        val halfContentH = fitBoxRotPx.height * scale * 0.5f
        // 允许把悬浮工具栏下的图片边缘移入无遮挡区域。
        val center = viewportRect.center
        val minPanX = min(0f, safeViewportRect.right - center.x - halfContentW)
        val maxPanX = max(0f, safeViewportRect.left - center.x + halfContentW)
        val minPanY = min(0f, safeViewportRect.bottom - center.y - halfContentH)
        val maxPanY = max(0f, safeViewportRect.top - center.y + halfContentH)
        return Offset(
            x = pan.x.coerceIn(minPanX, maxPanX),
            y = pan.y.coerceIn(minPanY, maxPanY),
        )
    }

    /**
     * 在当前旋转方向下，将裁剪框围绕中心收敛为目标真实像素宽高比（如 1:1 / 4:3 / 16:9）。
     */
    fun fitCropToAspectRatio(aspectRatio: CropAspectRatio): NormalizedRect {
        val targetRatio = aspectRatio.ratio ?: return cropRectInSrc
        val curW = cropRectInRot.width * rotWidth
        val curH = cropRectInRot.height * rotHeight
        val cx = cropRectInRot.centerX * rotWidth
        val cy = cropRectInRot.centerY * rotHeight

        var newW: Float
        var newH: Float
        if (curW / curH > targetRatio) {
            newH = curH
            newW = newH * targetRatio
        } else {
            newW = curW
            newH = newW / targetRatio
        }
        if (newW > rotWidth) {
            newW = rotWidth
            newH = newW / targetRatio
        }
        if (newH > rotHeight) {
            newH = rotHeight
            newW = newH * targetRatio
        }

        val left = (cx - newW * 0.5f).coerceIn(0f, rotWidth - newW)
        val top = (cy - newH * 0.5f).coerceIn(0f, rotHeight - newH)
        val fittedRot = NormalizedRect(
            left = left / rotWidth,
            top = top / rotHeight,
            right = (left + newW) / rotWidth,
            bottom = (top + newH) / rotHeight,
        )
        return RotationMath.rotRectToSrcRect(fittedRot, turns)
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 5f
    }
}

internal fun Offset.rotateBy(degrees: Float): Offset {
    if (degrees == 0f) return this
    val radians = Math.toRadians(degrees.toDouble())
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    return Offset(x * cosine - y * sine, x * sine + y * cosine)
}

internal fun normalizeAngle(degrees: Float): Float =
    ((degrees % 360f + 540f) % 360f) - 180f

internal fun rotationSnapTarget(degrees: Float): Float? {
    val nearest = kotlin.math.round(degrees / 90f) * 90f
    return nearest.takeIf { kotlin.math.abs(degrees - it) <= 5f }
}
