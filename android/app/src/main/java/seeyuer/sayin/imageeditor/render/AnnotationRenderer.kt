package seeyuer.sayin.imageeditor.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.roundToInt
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.NormalizedRect
import kotlin.math.hypot
import kotlin.math.min

internal object AnnotationRenderer {
    fun textBounds(op: EditOp.Text, width: Float, height: Float): NormalizedRect {
        val layout = textLayout(op, width, height)
        return NormalizedRect(op.x, op.y, op.x + layout.width / width, op.y + maxOf(op.boxHeightRatio, layout.height / height))
    }

    private fun textLayout(op: EditOp.Text, width: Float, height: Float): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = op.colorArgb
            textSize = op.sizeRatio * min(width, height)
            typeface = Typeface.DEFAULT_BOLD
        }
        return StaticLayout.Builder.obtain(
            op.text, 0, op.text.length, paint, (op.boxWidthRatio * width).roundToInt().coerceAtLeast(1),
        )
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .build()
    }

    fun draw(canvas: Canvas, ops: List<EditOp>, width: Float, height: Float) {
        val shortEdge = min(width, height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        for (op in ops) {
            when (op) {
                is EditOp.Arrow -> {
                    val x1 = op.startX * width
                    val y1 = op.startY * height
                    val x2 = op.endX * width
                    val y2 = op.endY * height
                    val length = hypot(x2 - x1, y2 - y1)
                    if (length <= 0f) continue
                    val ux = (x2 - x1) / length
                    val uy = (y2 - y1) / length
                    val strokeWidth = op.widthRatio * shortEdge
                    val head = min(length * .45f, strokeWidth * 4f)
                    paint.color = op.colorArgb
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = strokeWidth
                    paint.strokeCap = Paint.Cap.ROUND
                    paint.strokeJoin = Paint.Join.ROUND
                    canvas.drawLine(x1, y1, x2, y2, paint)
                    val path = Path().apply {
                        moveTo(x2 - ux * head - uy * head * .55f, y2 - uy * head + ux * head * .55f)
                        lineTo(x2, y2)
                        lineTo(x2 - ux * head + uy * head * .55f, y2 - uy * head - ux * head * .55f)
                    }
                    canvas.drawPath(path, paint)
                }
                is EditOp.Text -> {
                    canvas.save()
                    canvas.translate(op.x * width, op.y * height)
                    canvas.rotate(op.rotationDegrees)
                    textLayout(op, width, height).draw(canvas)
                    canvas.restore()
                }
                else -> Unit
            }
        }
    }
}
