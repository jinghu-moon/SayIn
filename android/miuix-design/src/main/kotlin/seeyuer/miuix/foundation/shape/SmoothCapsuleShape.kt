package seeyuer.miuix.foundation.shape

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** A horizontal capsule with cubic approximations of Bloss transitions and circular ends. */
@Immutable
data class SmoothCapsuleShape(
    val maxShoulderDeg: Float = 30f,
    val minHeight: Dp = 24.dp,
) : Shape {
    init {
        require(maxShoulderDeg in 0f..42f) { "Shoulder angle must be between 0 and 42 degrees" }
        require(minHeight.value.isFinite() && minHeight.value >= 0f) { "Minimum height must be finite and nonnegative" }
    }
    private val maximumAngle = maxShoulderDeg * RadiansPerDegree
    private val fullShoulder by lazy(LazyThreadSafetyMode.PUBLICATION) { BlossShoulder(maximumAngle) }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        capsuleOutline(size, resolveShoulder(size, density), inset = 0f)

    internal fun resolveShoulder(size: Size, density: Density, inset: Float = 0f): BlossShoulder? {
        val height = size.height
        if (maximumAngle <= NumericalZero || !size.isDrawable() || !(inset.isFinite() && inset >= 0f) ||
            size.width <= height ||
            height < with(density) { minHeight.toPx() }
        ) return null
        val outerHeight = height.toDouble() + 2.0 * inset
        val allowedExtent = 1.0 + StraightUsage * (size.width - height) / outerHeight
        val full = fullShoulder
        val shoulder = if (full.extentRatio <= allowedExtent) {
            full
        } else {
            val angle = resolveBlossAngle(maximumAngle, allowedExtent)
            if (angle <= NumericalZero) return null
            BlossShoulder(angle)
        }
        // The production inset range has been checked up to half the outer arc radius.
        return shoulder.takeIf { inset <= outerHeight / (4.0 * it.halfHeight) }
    }
}

object CapsuleShapes {
    val Compact = SmoothCapsuleShape(maxShoulderDeg = 26f)
    val Standard = SmoothCapsuleShape(maxShoulderDeg = 30f)
    val Long = SmoothCapsuleShape(maxShoulderDeg = 38f)
}

internal fun capsuleOutline(size: Size, shoulder: BlossShoulder?, inset: Float): Outline {
    if (!size.isDrawable()) return Outline.Rectangle(Rect.Zero)
    val path = if (inset.isFinite() && inset >= 0f) shoulder?.let { capsulePath(size, it, inset) } else null
    return if (path != null) Outline.Generic(path)
    else Outline.Rounded(RoundRect(Rect(Offset.Zero, size), CornerRadius(size.minDimension / 2f)))
}

private fun capsulePath(size: Size, shoulder: BlossShoulder, inset: Float): Path? {
    val w = size.width.toDouble()
    val h = size.height.toDouble()
    val outerHeight = h + 2.0 * inset
    val outerRadius = outerHeight / (2.0 * shoulder.halfHeight)
    // An outer shoulder this shallow can flatten on the lower edge after Float rounding.
    // Use the same outer height for the two paths of a docked pair.
    if (shoulder.segments.last().end.y * outerRadius <= Math.ulp(outerHeight.toFloat())) return null
    val radius = outerRadius - inset
    val cubics = (if (inset == 0f) shoulder.outerCubics
        else fitBlossShoulder(shoulder.angle, inset / outerRadius, shoulder.segments)) ?: return null
    val end = cubics.last().end
    val left = radius * (1.0 - shoulder.sinAngle) + end.x * outerRadius
    val right = w - left
    val leftArc = Rect(0f, (h / 2.0 - radius).toFloat(), (2 * radius).toFloat(), (h / 2.0 + radius).toFloat())
    val rightArc = leftArc.translate((w - 2 * radius).toFloat(), 0f)
    val degrees = (shoulder.angle / RadiansPerDegree).toFloat()
    val sweep = 180f - 2f * degrees

    return Path().apply {
        fun forwardShoulder(x: Double, y: Double, scale: Double) {
            for (index in cubics.indices) {
                val (_, first, second, end) = cubics[index]
                cubicTo(
                    (x + first.x * scale).toFloat(), (y + first.y * scale).toFloat(),
                    (x + second.x * scale).toFloat(), (y + second.y * scale).toFloat(),
                    (x + end.x * scale).toFloat(), (y + end.y * scale).toFloat(),
                )
            }
        }
        fun reverseShoulder(x: Double, y: Double, scale: Double) {
            for (index in cubics.lastIndex downTo 0) {
                val (start, first, second) = cubics[index]
                cubicTo(
                    (x + second.x * scale).toFloat(), (y - second.y * scale).toFloat(),
                    (x + first.x * scale).toFloat(), (y - first.y * scale).toFloat(),
                    (x + start.x * scale).toFloat(), (y - start.y * scale).toFloat(),
                )
            }
        }

        moveTo(left.toFloat(), 0f)
        lineTo(right.toFloat(), 0f)
        forwardShoulder(right, 0.0, outerRadius)
        arcTo(rightArc, -90f + degrees, sweep, forceMoveTo = false)
        reverseShoulder(right, h, outerRadius)
        lineTo(left.toFloat(), h.toFloat())
        forwardShoulder(left, h, -outerRadius)
        arcTo(leftArc, 90f + degrees, sweep, forceMoveTo = false)
        reverseShoulder(left, 0.0, -outerRadius)
        close()
    }
}
