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
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Reject edits whose working bitmaps would exceed the receiving app's pixel budget. */
internal fun bakeImageEdit(source: Bitmap, spec: ImageEditSpec, pixelBudget: Long): Bitmap {
    val turns = spec.normalizedTurns
    val width = if (turns % 2 == 0) source.width else source.height
    val height = if (turns % 2 == 0) source.height else source.width
    val crop = RotationMath.srcRectToRotRect(spec.cropRect, turns)
    val outputWidth = (crop.width * width).roundToInt().coerceAtLeast(1)
    val outputHeight = (crop.height * height).roundToInt().coerceAtLeast(1)
    val outputPixels = outputWidth.toLong() * outputHeight
    val sourcePixels = source.width.toLong() * source.height
    val workingPixels = if (spec.ops.any { it is EditOp.MosaicOp }) outputPixels else 0
    require(sourcePixels + outputPixels + workingPixels <= pixelBudget)
    return ImageBakePipeline.bakeToBitmap(source, spec, maxOf(width, height))
}

object ImageBakePipeline {
    const val WORK_MAX_EDGE = 2048

    fun bakeToBitmap(
        source: Bitmap,
        spec: ImageEditSpec,
        maxEdge: Int,
    ): Bitmap {
        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val turns = spec.normalizedTurns
        val rotW = if (turns % 2 == 0) srcW else srcH
        val rotH = if (turns % 2 == 0) srcH else srcW
        val cropInRot = RotationMath.srcRectToRotRect(spec.cropRect, turns)

        val rawOutW = max(1f, cropInRot.width * rotW)
        val rawOutH = max(1f, cropInRot.height * rotH)
        val outScale = min(1f, maxEdge.toFloat() / max(rawOutW, rawOutH))

        val outW = max(1, (rawOutW * outScale).roundToInt())
        val outH = max(1, (rawOutH * outScale).roundToInt())

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        val srcToOut = RotationMath.buildSrcPxToRotPxMatrix(srcW, srcH, turns).apply {
            postTranslate(-cropInRot.left * rotW, -cropInRot.top * rotH)
            if (outScale != 1f) postScale(outScale, outScale)
        }

        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.concat(srcToOut)

        // 1. 底层原图
        canvas.drawBitmap(source, 0f, 0f, bitmapPaint)

        // 2. 马赛克层
        val mosaicOps = spec.ops.filterIsInstance<EditOp.MosaicOp>()
        if (mosaicOps.isNotEmpty()) {
            val mosaicTex = MosaicTextureGenerator.smallTexture(source)
            try {
                val saveCount = canvas.saveLayer(0f, 0f, srcW, srcH, null)
                val maskStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    color = 0xFF000000.toInt()
                }
                val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                }
                val maskRectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = 0xFF000000.toInt()
                }
                val path = Path()
                val rectMatrix = Matrix()
                val shortEdge = min(srcW, srcH)

                for (op in mosaicOps) {
                    when (op) {
                        is EditOp.MosaicOp.Stroke -> {
                            val p = (if (op.isEraser) clearPaint else maskStrokePaint).apply {
                                strokeWidth = op.widthRatio * shortEdge
                            }
                            EditorLayerCache.drawPolyline(canvas, op.points, srcW, srcH, p, path)
                        }
                        is EditOp.MosaicOp.Rect -> {
                            val r = RectF(op.rect.left * srcW, op.rect.top * srcH, op.rect.right * srcW, op.rect.bottom * srcH)
                            val rad = shortEdge * 0.012f
                            drawRotatedRect(canvas, r, rad, op.rotationDegrees, maskRectPaint, path, rectMatrix)
                        }
                    }
                }

                val srcInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = BitmapShader(mosaicTex, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                        setLocalMatrix(Matrix().apply { setScale(srcW / mosaicTex.width, srcH / mosaicTex.height) })
                    }
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                }
                canvas.drawRect(0f, 0f, srcW, srcH, srcInPaint)
                canvas.restoreToCount(saveCount)
            } finally {
                if (mosaicTex !== source) mosaicTex.recycle()
            }
        }

        // 3. 涂鸦画笔层
        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val reusablePath = Path()
        for (op in spec.ops) {
            if (op is EditOp.BrushStroke) {
                EditorLayerCache.drawBrushOpToCanvas(canvas, op, srcW, srcH, inkPaint, reusablePath)
            }
        }

        // 4. 顶层实心矩形遮挡
        val redactMatrix = Matrix()
        val redactPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val shortEdge = min(srcW, srcH)
        for (op in spec.ops) {
            if (op is EditOp.RedactRect) {
                redactPaint.color = op.colorArgb or 0xFF000000.toInt()
                val r = RectF(op.rect.left * srcW, op.rect.top * srcH, op.rect.right * srcW, op.rect.bottom * srcH)
                val rad = op.cornerRadiusRatio * shortEdge
                drawRotatedRect(canvas, r, rad, op.rotationDegrees, redactPaint, reusablePath, redactMatrix)
            }
        }

        AnnotationRenderer.draw(canvas, spec.ops, srcW, srcH)
        canvas.restore()
        return output
    }
}
