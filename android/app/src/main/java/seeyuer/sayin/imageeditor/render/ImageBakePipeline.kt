package seeyuer.sayin.imageeditor.render

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ImageFormat(val mimeType: String) {
    PNG("image/png"),
    JPEG("image/jpeg"),
}

data class BakedImageResult(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val format: ImageFormat,
)

object ImageBakePipeline {
    const val MAX_UPLOAD_BYTES = 10 * 1024 * 1024 // 10 MiB
    const val WORK_MAX_EDGE = 2048
    const val MAX_BAKE_EDGE = 4096

    suspend fun decodeOrientedBitmap(
        resolver: ContentResolver,
        uri: Uri,
        maxEdge: Int = WORK_MAX_EDGE,
    ): Bitmap = withContext(Dispatchers.IO) {
        val orientation = resolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val rawLongEdge = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)

        var sampleSize = 1
        while (rawLongEdge / (sampleSize * 2) >= maxEdge) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: error("Failed to decode image: $uri")

        val matrix = exifMatrix(orientation)
        val longEdge = max(decoded.width, decoded.height)
        if (longEdge > maxEdge) {
            val scale = maxEdge.toFloat() / longEdge.toFloat()
            matrix.postScale(scale, scale)
        }
        if (matrix.isIdentity) return@withContext decoded

        val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (transformed !== decoded) decoded.recycle()
        transformed
    }

    suspend fun renderPreviewThumbnail(
        workBitmap: Bitmap,
        spec: ImageEditSpec,
        maxEdge: Int = 720,
    ): Bitmap = withContext(Dispatchers.Default) {
        bakeToBitmap(workBitmap, spec, maxEdge)
    }

    suspend fun bakeForSend(
        resolver: ContentResolver,
        uri: Uri,
        originalFormat: ImageFormat,
        spec: ImageEditSpec,
    ): BakedImageResult = withContext(Dispatchers.Default) {
        val fullBitmap = decodeOrientedBitmap(resolver, uri, maxEdge = MAX_BAKE_EDGE)
        val baked = try {
            bakeToBitmap(fullBitmap, spec, maxEdge = MAX_BAKE_EDGE)
        } finally {
            fullBitmap.recycle()
        }
        try {
            encodeWithinLimit(baked, preferPng = originalFormat == ImageFormat.PNG)
        } finally {
            baked.recycle()
        }
    }

    suspend fun bakeForSend(
        source: ByteArray,
        originalFormat: ImageFormat,
        spec: ImageEditSpec,
        quarterTurns: Int = 0,
    ): BakedImageResult = withContext(Dispatchers.Default) {
        require(source.isNotEmpty() && source.size <= MAX_UPLOAD_BYTES)
        require(quarterTurns in 0..3)
        val decoded = android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(source)),
        ) { decoder, info, _ ->
            require(info.size.width > 0 && info.size.height > 0)
            require(info.size.width <= 8192 && info.size.height <= 8192)
            require(info.size.width.toLong() * info.size.height <= 16L * 1024 * 1024)
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
        }
        val oriented = if (quarterTurns == 0) decoded else Bitmap.createBitmap(
            decoded, 0, 0, decoded.width, decoded.height,
            Matrix().apply { setRotate(90f * quarterTurns) }, false,
        )
        val baked = try {
            bakeToBitmap(oriented, spec, maxEdge = 8192)
        } finally {
            if (oriented !== decoded) oriented.recycle()
            decoded.recycle()
        }
        try {
            encodeWithinLimit(baked, preferPng = originalFormat == ImageFormat.PNG)
        } finally {
            baked.recycle()
        }
    }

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
            val mosaicTex = MosaicTextureGenerator.generate(source, source.width, source.height)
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
                    shader = BitmapShader(mosaicTex, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                }
                canvas.drawRect(0f, 0f, srcW, srcH, srcInPaint)
                canvas.restoreToCount(saveCount)
            } finally {
                mosaicTex.recycle()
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
                redactPaint.color = op.colorArgb
                val r = RectF(op.rect.left * srcW, op.rect.top * srcH, op.rect.right * srcW, op.rect.bottom * srcH)
                val rad = op.cornerRadiusRatio * shortEdge
                drawRotatedRect(canvas, r, rad, op.rotationDegrees, redactPaint, reusablePath, redactMatrix)
            }
        }

        AnnotationRenderer.draw(canvas, spec.ops, srcW, srcH)
        canvas.restore()
        return output
    }

    private fun encodeWithinLimit(bitmap: Bitmap, preferPng: Boolean): BakedImageResult {
        val stream = ByteArrayOutputStream()
        if (preferPng) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            require(stream.size() <= MAX_UPLOAD_BYTES)
            return BakedImageResult(stream.toByteArray(), bitmap.width, bitmap.height, ImageFormat.PNG)
        }

        val qualities = intArrayOf(92, 85, 78, 70, 60)
        for (q in qualities) {
            stream.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, q, stream)
            if (stream.size() <= MAX_UPLOAD_BYTES) {
                return BakedImageResult(stream.toByteArray(), bitmap.width, bitmap.height, ImageFormat.JPEG)
            }
        }

        val longEdge = max(bitmap.width, bitmap.height)
        val fallbackScale = min(1f, 2560f / longEdge.toFloat())
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            max(1, (bitmap.width * fallbackScale).roundToInt()),
            max(1, (bitmap.height * fallbackScale).roundToInt()),
            true,
        )
        try {
            stream.reset()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            require(stream.size() <= MAX_UPLOAD_BYTES)
            return BakedImageResult(stream.toByteArray(), scaled.width, scaled.height, ImageFormat.JPEG)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun exifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
        }
    }
}
