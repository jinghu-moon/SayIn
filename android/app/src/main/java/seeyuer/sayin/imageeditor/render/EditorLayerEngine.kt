package seeyuer.sayin.imageeditor.render

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.model.NormalizedRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 保证预览与全尺寸原图烘焙具有完全一致马赛克颗粒感的纹理生成器。
 */
object MosaicTextureGenerator {
    /** 短边固定划分为 36 个马赛克方块，与具体分辨率解耦 */
    const val BLOCKS_ON_SHORT_EDGE = 36

    fun smallTexture(source: Bitmap): Bitmap {
        val shortEdge = min(source.width, source.height).coerceAtLeast(1)
        val scale = (BLOCKS_ON_SHORT_EDGE.toFloat() / shortEdge).coerceAtMost(1f)
        val width = max(1, (source.width * scale).roundToInt())
        val height = max(1, (source.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    fun generate(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val tiny = smallTexture(source)
        val pixelated = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pixelated)
        val paint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
            isDither = false
        }
        canvas.drawBitmap(tiny, null, RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat()), paint)
        if (tiny !== source) tiny.recycle()
        return pixelated
    }
}

/**
 * 高频手势期临时状态：仅在 Compose Canvas 的 draw 阶段读取 drawTick，拖动过程 0 重组。
 */
class ActiveInteractionState {
    val activeBrushPath = Path()
    var activeBrushColorArgb: Int = 0xFF1F75DB.toInt()
    var activeBrushWidthRatio: Float = 0.018f
    var isDrawingBrush: Boolean = false

    var draftArrow: EditOp.Arrow? = null
    var draftRectInSrc: NormalizedRect? = null
    var draftRectIsMosaic: Boolean = false
    var draftRectColorArgb: Int = 0xFF121212.toInt()

    var selectedEffectId by mutableStateOf<Long?>(null)
    var effectOverride by mutableStateOf<EditOp?>(null)
    var draggingCropOverride: NormalizedRect? = null

    var isInteracting by mutableStateOf(false)

    var drawTick by mutableIntStateOf(0)
        private set

    private var pointBuffer = FloatArray(256)
    private var pointFloatCount = 0
    private var lastU = 0f
    private var lastV = 0f

    val pointCount: Int get() = pointFloatCount / 2

    fun beginStroke(u: Float, v: Float, canvasW: Float, canvasH: Float) {
        pointFloatCount = 0
        appendPointRaw(u, v)
        lastU = u
        lastV = v
        activeBrushPath.rewind()
        activeBrushPath.moveTo(u * canvasW, v * canvasH)
        invalidateDraw()
    }

    fun appendStrokePoint(u: Float, v: Float, canvasW: Float, canvasH: Float) {
        appendPointRaw(u, v)
        val midX = ((lastU + u) * 0.5f) * canvasW
        val midY = ((lastV + v) * 0.5f) * canvasH
        activeBrushPath.quadTo(lastU * canvasW, lastV * canvasH, midX, midY)
        lastU = u
        lastV = v
        invalidateDraw()
    }

    fun finishAndExtractPoints(): FloatArray {
        val result = pointBuffer.copyOf(pointFloatCount)
        pointFloatCount = 0
        activeBrushPath.rewind()
        isDrawingBrush = false
        invalidateDraw()
        return result
    }

    fun cancelActiveStroke() {
        pointFloatCount = 0
        activeBrushPath.rewind()
        isDrawingBrush = false
        draftRectInSrc = null
        draftArrow = null
        effectOverride = null
        draggingCropOverride = null
        invalidateDraw()
    }

    fun invalidateDraw() {
        drawTick++
    }

    private fun appendPointRaw(u: Float, v: Float) {
        if (pointFloatCount + 2 > pointBuffer.size) {
            pointBuffer = pointBuffer.copyOf(pointBuffer.size * 2)
        }
        pointBuffer[pointFloatCount++] = u
        pointBuffer[pointFloatCount++] = v
    }
}

/**
 * 120fps 离屏图层缓存：
 * - 马赛克层采用半分辨率 Bitmap + BitmapShader，增量绘制/擦除，屏幕每帧 1 次 blit，零 saveLayer。
 * - 已提交画笔层采用静态离屏缓存，仅在 Undo/Redo 时重建。
 */
class EditorLayerCache(
    workBitmap: Bitmap,
) {
    val workWidth: Int = workBitmap.width
    val workHeight: Int = workBitmap.height

    val mosaicWidth: Int
    val mosaicHeight: Int

    private val mosaicTexture: Bitmap
    private val mosaicLayerBitmap: Bitmap
    private val mosaicCanvas: Canvas

    private val inkLayerBitmap: Bitmap
    private val inkCanvas: Canvas

    val mosaicImageBitmap: ImageBitmap
    val inkImageBitmap: ImageBitmap

    private val mosaicBrushPaint: Paint
    private val mosaicRectPaint: Paint
    private val mosaicEraserPaint: Paint
    private val inkPaint: Paint
    private val tempPath = Path()
    private val rectMatrix = Matrix()

    private var lastMosaicU = 0f
    private var lastMosaicV = 0f

    init {
        val longEdge = max(workWidth, workHeight).coerceAtLeast(1)
        val scale = if (longEdge > MAX_MOSAIC_LAYER_EDGE) MAX_MOSAIC_LAYER_EDGE.toFloat() / longEdge else 1f
        mosaicWidth = max(2, (workWidth * scale).roundToInt())
        mosaicHeight = max(2, (workHeight * scale).roundToInt())

        mosaicTexture = MosaicTextureGenerator.generate(workBitmap, mosaicWidth, mosaicHeight)
        mosaicLayerBitmap = Bitmap.createBitmap(mosaicWidth, mosaicHeight, Bitmap.Config.ARGB_8888)
        mosaicCanvas = Canvas(mosaicLayerBitmap)
        mosaicImageBitmap = mosaicLayerBitmap.asImageBitmap()

        inkLayerBitmap = Bitmap.createBitmap(workWidth, workHeight, Bitmap.Config.ARGB_8888)
        inkCanvas = Canvas(inkLayerBitmap)
        inkImageBitmap = inkLayerBitmap.asImageBitmap()

        val shader = BitmapShader(mosaicTexture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        mosaicBrushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = shader
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        mosaicRectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = shader
            style = Paint.Style.FILL
        }
        mosaicEraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    }

    fun beginRealtimeMosaicStroke(u: Float, v: Float, widthRatio: Float, isEraser: Boolean) {
        lastMosaicU = u
        lastMosaicV = v
        val paint = configureMosaicStrokePaint(widthRatio, isEraser)
        mosaicCanvas.drawPoint(u * mosaicWidth, v * mosaicHeight, paint)
    }

    fun appendRealtimeMosaicStroke(u: Float, v: Float, widthRatio: Float, isEraser: Boolean) {
        val paint = configureMosaicStrokePaint(widthRatio, isEraser)
        mosaicCanvas.drawLine(
            lastMosaicU * mosaicWidth,
            lastMosaicV * mosaicHeight,
            u * mosaicWidth,
            v * mosaicHeight,
            paint,
        )
        lastMosaicU = u
        lastMosaicV = v
    }

    fun drawMosaicRect(op: EditOp.MosaicOp.Rect) {
        val rect = op.rect
        val r = RectF(
            rect.left * mosaicWidth,
            rect.top * mosaicHeight,
            rect.right * mosaicWidth,
            rect.bottom * mosaicHeight,
        )
        val radius = min(mosaicWidth, mosaicHeight) * 0.012f
        drawRotatedRect(mosaicCanvas, r, radius, op.rotationDegrees, mosaicRectPaint, tempPath, rectMatrix)
    }

    fun commitBrushStroke(op: EditOp.BrushStroke) {
        drawBrushOpToCanvas(inkCanvas, op, workWidth.toFloat(), workHeight.toFloat(), inkPaint, tempPath)
    }

    fun rebuildAll(spec: ImageEditSpec) {
        rebuildMosaic(spec.ops)
        rebuildInk(spec)
    }

    fun rebuildMosaic(ops: List<EditOp>, rectOverride: EditOp.MosaicOp.Rect? = null) {
        mosaicLayerBitmap.eraseColor(0)
        for (original in ops) {
            val op = rectOverride?.takeIf { it.id == original.id } ?: original
            when (op) {
                is EditOp.MosaicOp.Stroke -> {
                    val paint = configureMosaicStrokePaint(op.widthRatio, op.isEraser)
                    drawPolyline(mosaicCanvas, op.points, mosaicWidth.toFloat(), mosaicHeight.toFloat(), paint, tempPath)
                }
                is EditOp.MosaicOp.Rect -> drawMosaicRect(op)
                else -> Unit
            }
        }
    }

    fun rebuildInk(spec: ImageEditSpec) {
        inkLayerBitmap.eraseColor(0)
        for (op in spec.ops) {
            if (op is EditOp.BrushStroke) {
                commitBrushStroke(op)
            }
        }
    }

    fun release() {
        mosaicTexture.recycle()
        mosaicLayerBitmap.recycle()
        inkLayerBitmap.recycle()
    }

    private fun configureMosaicStrokePaint(widthRatio: Float, isEraser: Boolean): Paint {
        val strokePx = widthRatio * min(mosaicWidth, mosaicHeight)
        return (if (isEraser) mosaicEraserPaint else mosaicBrushPaint).apply {
            strokeWidth = strokePx
        }
    }

    companion object {
        private const val MAX_MOSAIC_LAYER_EDGE = 1024

        fun drawBrushOpToCanvas(
            canvas: Canvas,
            op: EditOp.BrushStroke,
            targetW: Float,
            targetH: Float,
            paint: Paint,
            reusablePath: Path,
        ) {
            paint.color = op.colorArgb
            paint.strokeWidth = op.widthRatio * min(targetW, targetH)
            drawPolyline(canvas, op.points, targetW, targetH, paint, reusablePath)
        }

        fun drawPolyline(
            canvas: Canvas,
            points: FloatArray,
            targetW: Float,
            targetH: Float,
            paint: Paint,
            path: Path,
        ) {
            val count = points.size / 2
            if (count <= 0) return
            if (count == 1) {
                canvas.drawPoint(points[0] * targetW, points[1] * targetH, paint)
                return
            }
            path.rewind()
            var prevX = points[0] * targetW
            var prevY = points[1] * targetH
            path.moveTo(prevX, prevY)
            for (i in 1 until count) {
                val x = points[i * 2] * targetW
                val y = points[i * 2 + 1] * targetH
                path.quadTo(prevX, prevY, (prevX + x) * 0.5f, (prevY + y) * 0.5f)
                prevX = x
                prevY = y
            }
            path.lineTo(prevX, prevY)
            canvas.drawPath(path, paint)
        }
    }
}

internal fun drawRotatedRect(
    canvas: Canvas,
    rect: RectF,
    radius: Float,
    degrees: Float,
    paint: Paint,
    path: Path,
    matrix: Matrix,
) {
    if (degrees == 0f) {
        canvas.drawRoundRect(rect, radius, radius, paint)
    } else {
        // Transform the mask geometry only, preserving the mosaic texture's image coordinates.
        path.rewind()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        matrix.setRotate(degrees, rect.centerX(), rect.centerY())
        path.transform(matrix)
        canvas.drawPath(path, paint)
    }
}
