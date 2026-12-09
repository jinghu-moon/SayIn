package seeyuer.sayin.imageeditor.render

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import kotlin.math.roundToInt

internal const val EDITOR_WORK_EDGE = 2048

/** Uses the same source coordinates and layer order as the editor canvas. */
internal fun bakeImageEdit(source: Bitmap, spec: ImageEditSpec, pixelBudget: Long): Bitmap {
    val width = source.width
    val height = source.height
    val turns = spec.normalizedTurns
    val rotatedWidth = if (turns % 2 == 0) width else height
    val rotatedHeight = if (turns % 2 == 0) height else width
    val crop = RotationMath.srcRectToRotRect(spec.cropRect, turns)
    val outWidth = (crop.width * rotatedWidth).roundToInt().coerceAtLeast(1)
    val outHeight = (crop.height * rotatedHeight).roundToInt().coerceAtLeast(1)
    val mosaic = spec.ops.filterIsInstance<EditOp.MosaicOp>()
    val outputPixels = outWidth.toLong() * outHeight
    require(width.toLong() * height + outputPixels * (if (mosaic.isEmpty()) 1 else 2) <= pixelBudget)

    val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(output)
        val matrix = RotationMath.buildSrcPxToRotPxMatrix(width.toFloat(), height.toFloat(), turns).apply {
            postTranslate(-crop.left * rotatedWidth, -crop.top * rotatedHeight)
        }
        canvas.concat(matrix)
        canvas.drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        if (mosaic.isNotEmpty()) drawMosaic(canvas, source, mosaic)

        val ink = strokePaint()
        val path = Path()
        val redact = Paint()
        for (op in spec.ops) if (op is EditOp.BrushStroke) {
            EditorLayerCache.drawBrushOpToCanvas(canvas, op, width.toFloat(), height.toFloat(), ink, path)
        }
        for (op in spec.ops) if (op is EditOp.RedactRect) {
            redact.color = op.colorArgb or 0xFF000000.toInt()
            val rect = op.rect
            canvas.drawRect(rect.left * width, rect.top * height, rect.right * width, rect.bottom * height, redact)
        }
        return output
    } catch (failure: Throwable) {
        output.recycle()
        throw failure
    }
}

private fun drawMosaic(canvas: Canvas, source: Bitmap, ops: List<EditOp.MosaicOp>) {
    val width = source.width.toFloat()
    val height = source.height.toFloat()
    val shortEdge = minOf(width, height)
    val texture = MosaicTextureGenerator.smallTexture(source)
    try {
        val layer = canvas.saveLayer(0f, 0f, width, height, null)
        val stroke = strokePaint()
        val erase = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        val mask = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
        for (op in ops) when (op) {
            is EditOp.MosaicOp.Stroke -> {
                stroke.strokeWidth = op.widthRatio * shortEdge
                stroke.xfermode = if (op.isEraser) erase else null
                EditorLayerCache.drawPolyline(canvas, op.points, width, height, stroke, path)
            }
            is EditOp.MosaicOp.Rect -> {
                val rect = op.rect
                val radius = shortEdge * 0.012f
                canvas.drawRoundRect(rect.left * width, rect.top * height, rect.right * width, rect.bottom * height, radius, radius, mask)
            }
        }
        val texturePaint = Paint().apply {
            shader = BitmapShader(texture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(width / texture.width, height / texture.height) })
            }
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        canvas.drawRect(0f, 0f, width, height, texturePaint)
        canvas.restoreToCount(layer)
    } finally {
        if (texture !== source) texture.recycle()
    }
}

private fun strokePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}
