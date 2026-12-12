package seeyuer.miuix.foundation.shape

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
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

/**
 * A rounded rectangle with Bloss shoulders joining straight edges to circular arcs.
 *
 * The logical corner radii are the distances from the arc centers to the adjoining straight
 * edges. Zero-radius corners remain square. The available edge lengths constrain one shoulder
 * angle for the whole outline.
 */
@Immutable
data class SmoothRoundedCornerShape(
    val topStart: Dp,
    val topEnd: Dp,
    val bottomEnd: Dp,
    val bottomStart: Dp,
    val maxShoulderDeg: Float = 24f,
    val minRadius: Dp = 0.dp,
) : Shape {
    constructor(
        radius: Dp,
        maxShoulderDeg: Float = 24f,
        minRadius: Dp = 0.dp,
    ) : this(radius, radius, radius, radius, maxShoulderDeg, minRadius)

    init {
        require(maxShoulderDeg in 0f..42f) { "Shoulder angle must be between 0 and 42 degrees" }
        require(topStart.isValidRadius() && topEnd.isValidRadius() &&
            bottomEnd.isValidRadius() && bottomStart.isValidRadius() && minRadius.isValidRadius()
        ) { "Corner radii must be finite and nonnegative" }
    }

    private val maximumAngle = maxShoulderDeg * RadiansPerDegree
    private val fullShoulder by lazy(LazyThreadSafetyMode.PUBLICATION) { BlossShoulder(maximumAngle) }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (!size.isDrawable()) return Outline.Rectangle(Rect.Zero)
        val resolved = resolveGeometry(size, layoutDirection, density)
        return roundedCornerOutline(size, resolved.outer, resolved.shoulder)
    }

    /**
     * Solves both outlines against the same budgets, then scales their positive corners about
     * common arc centers. Use the pair at the measured size, for example from drawWithCache.
     * The inner outline is local to its own bounds. Place it at ([insetPx], [insetPx]) relative
     * to the outer outline. If the inset consumes either side, the inner outline is empty and
     * the outer uses the radii from the point of collapse with a zero shoulder angle.
     */
    fun createNestedOutlines(
        outerSize: Size,
        insetPx: Float,
        layoutDirection: LayoutDirection,
        density: Density,
    ): NestedOutlines {
        require(insetPx.isFinite() && insetPx >= 0f) { "Inset must be finite and nonnegative" }
        if (!outerSize.isDrawable()) {
            val empty = Outline.Rectangle(Rect.Zero)
            return NestedOutlines(empty, empty)
        }
        val resolved = resolveGeometry(outerSize, layoutDirection, density, insetPx)
        val outer = roundedCornerOutline(outerSize, resolved.outer, resolved.shoulder)
        val inner = resolved.inner
        return NestedOutlines(
            outer,
            if (inner == null) Outline.Rectangle(Rect.Zero)
            else roundedCornerOutline(resolved.innerSize, inner, resolved.shoulder),
        )
    }

    data class NestedOutlines(val outer: Outline, val inner: Outline)

    internal fun resolveGeometry(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
        insetPx: Float? = null,
    ): RoundedCornerGeometry {
        val scale = density.density.toDouble()
        val rtl = layoutDirection == LayoutDirection.Rtl
        val input = if (rtl) {
            RoundedCornerRadii(topEnd.value * scale, topStart.value * scale, bottomStart.value * scale, bottomEnd.value * scale)
        } else {
            RoundedCornerRadii(topStart.value * scale, topEnd.value * scale, bottomEnd.value * scale, bottomStart.value * scale)
        }
        val inset = minOf(insetPx?.toDouble() ?: 0.0, size.minDimension.toDouble() / 2.0)
        val innerWidth = size.width - 2.0 * inset
        val innerHeight = size.height - 2.0 * inset
        val innerSize = if (insetPx == null) Size.Zero else Size(innerWidth.toFloat(), innerHeight.toFloat())
        val hasInner = innerSize.isDrawable()
        val outer = input.normalized(size, inset)
        val inner = if (hasInner) outer.inset(inset) else null
        // A vanishing edge can have a finite budget right up to 0/0. Bring its shared
        // shoulder to zero over at most one physical pixel so the outer outline stays continuous.
        val angleLimit = if (inset == 0.0) maximumAngle else
            maximumAngle * (minOf(innerWidth, innerHeight) / minOf(inset, 1.0)).coerceIn(0.0, 1.0)
        val shoulder = if (angleLimit <= NumericalZero || outer.largest == 0.0 ||
            outer.largest < minRadius.value * scale
        ) {
            null
        } else {
            val outerLimit = outer.extraExtentLimit(size.width.toDouble(), size.height.toDouble())
            val limit = if (inner == null) outerLimit else minOf(outerLimit, inner.extraExtentLimit(innerWidth, innerHeight))
            if (limit <= 0.0) null else {
                val full = fullShoulder
                val budgetAngle = if (full.cornerExtentRatio - 1.0 <= limit) maximumAngle else
                    resolveBlossCornerAngle(maximumAngle, limit)
                val angle = minOf(budgetAngle, angleLimit)
                if (angle == maximumAngle) full else {
                    if (angle <= NumericalZero) null else BlossShoulder(angle)
                }
            }
        }
        return RoundedCornerGeometry(outer, inner, innerSize, shoulder)
    }
}

private fun Dp.isValidRadius() = value.isFinite() && value >= 0f

internal data class RoundedCornerGeometry(
    val outer: RoundedCornerRadii,
    val inner: RoundedCornerRadii?,
    val innerSize: Size,
    val shoulder: BlossShoulder?,
)

internal data class RoundedCornerRadii(
    val topLeft: Double,
    val topRight: Double,
    val bottomRight: Double,
    val bottomLeft: Double,
) {
    val largest get() = maxOf(maxOf(topLeft, topRight), maxOf(bottomRight, bottomLeft))

    fun normalized(size: Size, inset: Double): RoundedCornerRadii {
        fun edgeScale(length: Float, a: Double, b: Double): Double {
            val sum = a + b
            if (sum == 0.0) return 1.0
            val bySum = length / sum
            // Each corner must also fit beside the possibly square neighboring inner corner.
            return if (inset == 0.0) bySum else minOf(bySum, (length - inset) / maxOf(a, b))
        }
        val scale = minOf(
            1.0,
            edgeScale(size.width, topLeft, topRight),
            edgeScale(size.height, topRight, bottomRight),
            edgeScale(size.width, bottomRight, bottomLeft),
            edgeScale(size.height, bottomLeft, topLeft),
        )
        return if (scale == 1.0) this else RoundedCornerRadii(
            topLeft * scale, topRight * scale, bottomRight * scale, bottomLeft * scale,
        )
    }

    fun inset(pixels: Double) = RoundedCornerRadii(
        (topLeft - pixels).coerceAtLeast(0.0),
        (topRight - pixels).coerceAtLeast(0.0),
        (bottomRight - pixels).coerceAtLeast(0.0),
        (bottomLeft - pixels).coerceAtLeast(0.0),
    )

    fun extraExtentLimit(width: Double, height: Double): Double {
        fun edgeLimit(length: Double, sum: Double) =
            if (sum == 0.0) Double.POSITIVE_INFINITY else StraightUsage * (length - sum) / sum
        return minOf(
            edgeLimit(width, topLeft + topRight),
            edgeLimit(height, topRight + bottomRight),
            edgeLimit(width, bottomRight + bottomLeft),
            edgeLimit(height, bottomLeft + topLeft),
        )
    }

    fun forRoundedOutline(size: Size): RoundedCornerRadii {
        val a = topLeft.toFloat().toDouble()
        val b = topRight.toFloat().toDouble()
        val c = bottomRight.toFloat().toDouble()
        val d = bottomLeft.toFloat().toDouble()
        if (maxOf(a + b, c + d) <= size.width && maxOf(a + d, b + c) <= size.height) return this
        val fitted = normalized(size, inset = 0.0)
        fun roundDown(radius: Double): Double {
            val value = radius.toFloat()
            return if (value > radius) Math.nextDown(value).toDouble() else value.toDouble()
        }
        return RoundedCornerRadii(
            roundDown(fitted.topLeft), roundDown(fitted.topRight),
            roundDown(fitted.bottomRight), roundDown(fitted.bottomLeft),
        )
    }
}

private fun roundedCornerOutline(size: Size, radii: RoundedCornerRadii, shoulder: BlossShoulder?): Outline {
    if (radii.largest == 0.0) return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
    val cubics = shoulder?.outerCubics
    if (shoulder == null || cubics == null) {
        val fallback = radii.forRoundedOutline(size)
        return Outline.Rounded(RoundRect(
            left = 0f,
            top = 0f,
            right = size.width,
            bottom = size.height,
            topLeftCornerRadius = CornerRadius(fallback.topLeft.toFloat()),
            topRightCornerRadius = CornerRadius(fallback.topRight.toFloat()),
            bottomRightCornerRadius = CornerRadius(fallback.bottomRight.toFloat()),
            bottomLeftCornerRadius = CornerRadius(fallback.bottomLeft.toFloat()),
        ))
    }

    val extent = shoulder.cornerExtentRatio
    val degrees = (shoulder.angle / RadiansPerDegree).toFloat()
    val sweep = 90f - 2f * degrees
    val path = Path()
    fun appendCorner(x: Float, y: Float, nominal: Double, turn: Int) {
        if (nominal == 0.0) {
            path.lineTo(x, y)
            return
        }

        // Use the top-right corner as the template. The offset origin is the square vertex.
        val swap = turn % 2 != 0
        val signX = if (turn == 1 || turn == 2) -1.0 else 1.0
        val signY = if (turn >= 2) -1.0 else 1.0
        fun px(dx: Double, dy: Double) = (x + signX * (if (swap) dy else dx)).toFloat()
        fun py(dx: Double, dy: Double) = (y + signY * (if (swap) dx else dy)).toFloat()

        val radius = nominal / shoulder.halfHeight
        val footprint = nominal * extent
        path.lineTo(px(-footprint, 0.0), py(-footprint, 0.0))
        for ((_, first, second, end) in cubics) {
            val ax = first.x * radius - footprint
            val ay = first.y * radius
            val bx = second.x * radius - footprint
            val by = second.y * radius
            val ex = end.x * radius - footprint
            val ey = end.y * radius
            path.cubicTo(px(ax, ay), py(ax, ay), px(bx, by), py(bx, by), px(ex, ey), py(ex, ey))
        }

        val centerX = x + signX * (if (swap) nominal else -nominal)
        val centerY = y + signY * (if (swap) -nominal else nominal)
        path.arcTo(
            Rect(
                (centerX - radius).toFloat(), (centerY - radius).toFloat(),
                (centerX + radius).toFloat(), (centerY + radius).toFloat(),
            ),
            -90f + degrees + turn * 90f,
            sweep,
            forceMoveTo = false,
        )

        for (i in cubics.lastIndex downTo 0) {
            val (start, first, second) = cubics[i]
            val ax = -second.y * radius
            val ay = footprint - second.x * radius
            val bx = -first.y * radius
            val by = footprint - first.x * radius
            val ex = -start.y * radius
            val ey = footprint - start.x * radius
            path.cubicTo(px(ax, ay), py(ax, ay), px(bx, by), py(bx, by), px(ex, ey), py(ex, ey))
        }
    }

    path.moveTo((extent * radii.topLeft).toFloat(), 0f)
    appendCorner(size.width, 0f, radii.topRight, turn = 0)
    appendCorner(size.width, size.height, radii.bottomRight, turn = 1)
    appendCorner(0f, size.height, radii.bottomLeft, turn = 2)
    appendCorner(0f, 0f, radii.topLeft, turn = 3)
    path.close()
    return Outline.Generic(path)
}
