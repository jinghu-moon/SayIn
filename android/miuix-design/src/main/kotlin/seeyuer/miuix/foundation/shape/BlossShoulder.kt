package seeyuer.miuix.foundation.shape

import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal const val RadiansPerDegree = PI / 180.0
internal const val NumericalZero = 1e-5
internal const val StraightUsage = 0.75

internal fun Size.isDrawable() = width.isFinite() && height.isFinite() && width > 0f && height > 0f

private const val IntegrationSteps = 48
private const val ExtentTerms = 9
// Keep short start/end segments to constrain the transitions to the line and the circle.
private val SegmentNodes = intArrayOf(0, 8, 24, 40, 48)
private val SegmentCount = SegmentNodes.lastIndex

internal fun blossKnot(index: Int) = SegmentNodes[index].toDouble() / IntegrationSteps

private fun curvature(t: Double) = t * t * (3.0 - 2.0 * t)

private fun heading(t: Double, angle: Double) = angle * t * t * t * (2.0 - t)

internal class BlossSegment(
    val end: BlossPoint,
    val crossStart: Double,
    val crossEnd: Double,
)

internal data class BlossPoint(val x: Double, val y: Double) {
    operator fun plus(other: BlossPoint) = BlossPoint(x + other.x, y + other.y)
    operator fun minus(other: BlossPoint) = BlossPoint(x - other.x, y - other.y)
    operator fun times(scale: Double) = BlossPoint(x * scale, y * scale)
}

internal data class BlossCubic(
    val start: BlossPoint,
    val first: BlossPoint,
    val second: BlossPoint,
    val end: BlossPoint,
    val startHandle: Double,
    val endHandle: Double,
)

internal class BlossShoulder(val angle: Double) {
    val segments = integrateBlossShoulder(angle)
    val cosAngle = cos(angle)
    val sinAngle = sin(angle)
    val halfHeight = segments.last().end.y + cosAngle
    val extentRatio = (1.0 - sinAngle + segments.last().end.x) / halfHeight
    val cornerExtentRatio get() = 1.0 + (segments.last().end.x - sinAngle) / halfHeight
    val outerCubics by lazy(LazyThreadSafetyMode.PUBLICATION) { fitBlossShoulder(angle, 0.0, segments) }
}

internal fun resolveBlossAngle(maxAngle: Double, extentLimit: Double): Double =
    solveIncreasing(maxAngle, (extentLimit - 1.0).coerceIn(0.0, maxAngle), residual = { angle ->
        val squared = angle * angle
        angle * evaluate(CapWidthCoefficients, squared) -
            extentLimit * squared * evaluate(CapHeightCoefficients, squared) - (extentLimit - 1.0)
    }, derivative = { angle ->
        val squared = angle * angle
        evaluate(CapWidthDerivative, squared) - extentLimit * angle * evaluate(CapHeightDerivative, squared)
    })

internal fun resolveBlossCornerAngle(maxAngle: Double, extraExtent: Double): Double =
    solveIncreasing(maxAngle, extraExtent.coerceIn(0.0, maxAngle), residual = { angle ->
        val squared = angle * angle
        angle * evaluate(CapWidthCoefficients, squared) -
            extraExtent * (1.0 + squared * evaluate(CapHeightCoefficients, squared))
    }, derivative = { angle ->
        val squared = angle * angle
        evaluate(CapWidthDerivative, squared) - extraExtent * angle * evaluate(CapHeightDerivative, squared)
    })

private fun evaluate(coefficients: DoubleArray, x: Double): Double {
    var value = coefficients.last()
    for (i in coefficients.lastIndex - 1 downTo 0) {
        value = value * x + coefficients[i]
    }
    return value
}

// For theta = angle * heading(t, 1), integrate the sine and cosine series with
// the same Simpson samples as the shoulder. Precompute the weighted powers of
// heading(t, 1), and fold the circular arc terms into the same polynomials.
// At the largest supported angle (42 degrees), the first omitted terms are
// smaller than Double rounding at the scale of the unit cap.
private inline fun headingMoments(first: Int, last: Int, relativeHeading: (Double) -> Double): DoubleArray {
    val moments = DoubleArray(2 * ExtentTerms)
    for (sample in first..last) {
        val direction = relativeHeading(heading(sample.toDouble() / IntegrationSteps, 1.0))
        var weightedPower = simpsonWeight(sample - first, last - first) / (3.0 * IntegrationSteps)
        for (n in moments.indices) {
            moments[n] += weightedPower
            weightedPower *= direction
        }
    }
    return moments
}
private val ExtentMoments = headingMoments(0, IntegrationSteps) { it }
private val InverseFactorial = DoubleArray(2 * ExtentTerms + 1).also { inverse ->
    inverse[0] = 1.0
    for (n in 1..inverse.lastIndex) inverse[n] = inverse[n - 1] / n
}
private val CapWidthCoefficients = DoubleArray(ExtentTerms) { j ->
    val n = 2 * j
    val sign = if (j % 2 == 0) 1.0 else -1.0
    sign * (2.0 * ExtentMoments[n] * InverseFactorial[n] - InverseFactorial[n + 1])
}
private val CapHeightCoefficients = DoubleArray(ExtentTerms) { j ->
    val n = 2 * (j + 1)
    val sign = if (j % 2 == 0) -1.0 else 1.0
    sign * (InverseFactorial[n] - 2.0 * ExtentMoments[n - 1] * InverseFactorial[n - 1])
}
private val CapWidthDerivative = DoubleArray(ExtentTerms) { j -> (2 * j + 1) * CapWidthCoefficients[j] }
private val CapHeightDerivative = DoubleArray(ExtentTerms) { j -> (2 * j + 2) * CapHeightCoefficients[j] }

private fun integratedSeries(moments: DoubleArray, parity: Int) = DoubleArray(ExtentTerms) { term ->
    val exponent = 2 * term + parity
    val sign = if (term % 2 == 0) 1.0 else -1.0
    sign * moments[exponent] * InverseFactorial[exponent]
}

private class SegmentCoefficients(first: Int, last: Int) {
    val horizontal: DoubleArray
    val vertical: DoubleArray
    val crossStart: DoubleArray
    val crossEnd: DoubleArray

    init {
        val start = heading(first.toDouble() / IntegrationSteps, 1.0)
        val end = heading(last.toDouble() / IntegrationSteps, 1.0)
        val global = headingMoments(first, last) { it }
        horizontal = integratedSeries(global, parity = 0)
        vertical = integratedSeries(global, parity = 1)
        crossStart = integratedSeries(headingMoments(first, last) { it - start }, parity = 1)
        crossEnd = integratedSeries(headingMoments(first, last) { end - it }, parity = 1)
    }
}

private val ShoulderCoefficients = Array(SegmentCount) { segment ->
    SegmentCoefficients(SegmentNodes[segment], SegmentNodes[segment + 1])
}

private fun simpsonWeight(index: Int, steps: Int) = when {
    index == 0 || index == steps -> 1.0
    index % 2 == 0 -> 2.0
    else -> 4.0
}

/** Integrates the outer shoulder in units of the outer arc radius. */
internal fun integrateBlossShoulder(angle: Double): List<BlossSegment> {
    val squared = angle * angle
    val horizontalScale = 2.0 * angle
    val sineScale = 2.0 * squared
    var outerX = 0.0
    var outerY = 0.0
    return List(SegmentCount) { segment ->
        // The weighted sample sums are already in the coefficients. Factoring out angle²
        // also keeps both local cross products accurate as the angle goes to zero.
        val coefficients = ShoulderCoefficients[segment]
        outerX += horizontalScale * evaluate(coefficients.horizontal, squared)
        outerY += sineScale * evaluate(coefficients.vertical, squared)
        BlossSegment(
            BlossPoint(outerX, outerY),
            sineScale * evaluate(coefficients.crossStart, squared),
            sineScale * evaluate(coefficients.crossEnd, squared),
        )
    }
}

/** Fits the outer shoulder or its inward normal offset using the integrated outer geometry. */
internal fun fitBlossShoulder(
    angle: Double,
    insetRatio: Double,
    outer: List<BlossSegment>? = null,
): List<BlossCubic>? {
    if (!angle.isFinite() || angle <= 0.0 || !(insetRatio >= 0.0 && insetRatio < 1.0)) return null
    val segments = outer ?: integrateBlossShoulder(angle)
    var inner = BlossPoint(0.0, 0.0)
    var startAngle = 0.0
    var startCos = 1.0
    var startSin = 0.0
    var k0 = 0.0
    val cubics = ArrayList<BlossCubic>(SegmentCount)
    for (segment in segments.indices) {
        val geometry = segments[segment]
        val t1 = blossKnot(segment + 1)
        val length = 2.0 * angle * (SegmentNodes[segment + 1] - SegmentNodes[segment]) / IntegrationSteps
        val endAngle = heading(t1, angle)
        val turn = endAngle - startAngle
        val endCos = cos(endAngle)
        val endSin = sin(endAngle)
        val k1 = curvature(t1)
        val next: BlossPoint
        val crossShift: Double
        if (insetRatio == 0.0) {
            next = geometry.end
            crossShift = 0.0
        } else {
            val halfEnd = sin(endAngle / 2.0)
            next = BlossPoint(geometry.end.x - insetRatio * endSin, geometry.end.y - 2.0 * insetRatio * halfEnd * halfEnd)
            val halfTurn = sin(turn / 2.0)
            crossShift = 2.0 * insetRatio * halfTurn * halfTurn
        }
        val cubic = solveHandles(
            length - insetRatio * turn, sin(turn),
            geometry.crossStart - crossShift, geometry.crossEnd - crossShift,
            k0 / (1.0 - insetRatio * k0), k1 / (1.0 - insetRatio * k1),
        ) { startHandle, endHandle ->
            BlossCubic(
                inner,
                BlossPoint(inner.x + startCos * startHandle, inner.y + startSin * startHandle),
                BlossPoint(next.x - endCos * endHandle, if (segment == 0) 0.0 else next.y - endSin * endHandle),
                next, startHandle, endHandle,
            )
        } ?: return null
        cubics += cubic
        inner = next
        startAngle = endAngle
        startCos = endCos
        startSin = endSin
        k0 = k1
    }
    return cubics
}

private inline fun <T : Any> solveHandles(
    length: Double,
    sine: Double,
    crossStart: Double,
    crossEnd: Double,
    curvatureStart: Double,
    curvatureEnd: Double,
    result: (Double, Double) -> T,
): T? {
    val scale = sine * length
    val d0 = crossStart / scale
    val d1 = crossEnd / scale
    val p1 = 1.5 * curvatureEnd * length / sine
    if (curvatureStart == 0.0) {
        val start = d1 - p1 * d0 * d0
        return if (start > 0.0 && d0 > 0.0) result(start * length, d0 * length) else null
    }
    val p0 = 1.5 * curvatureStart * length / sine
    val upper = sqrt(d0 / p0)

    // Follow the left decreasing root from small angles, including when a pair of roots
    // appears to its right. The supported angle and inset ranges retain this branch.
    val peak = upper / sqrt(3.0)
    val turningProduct = 1.0 / (4.0 * p0 * p1)
    val branchEnd = if (peak * (d0 - p0 * peak * peak) > turningProduct) {
        bisect(0.0, peak) { it * (d0 - p0 * it * it) < turningProduct }
    } else {
        upper
    }
    if (!(handleResidual(0.0, d0, d1, p0, p1) < 0.0 && handleResidual(branchEnd, d0, d1, p0, p1) >= 0.0)) return null
    val start = solveIncreasing(branchEnd, 0.0, residual = { handleResidual(it, d0, d1, p0, p1) }, derivative = {
        1.0 - 4.0 * p0 * p1 * it * (d0 - p0 * it * it)
    })
    val end = d0 - p0 * start * start
    return if (start > 0.0 && end > 0.0) result(start * length, end * length) else null
}

private fun handleResidual(start: Double, d0: Double, d1: Double, p0: Double, p1: Double): Double {
    val end = d0 - p0 * start * start
    return -(d1 - p1 * end * end - start)
}

/** A Newton step may only replace bisection while it stays inside the selected root bracket. */
private inline fun solveIncreasing(
    upper: Double,
    initial: Double,
    residual: (Double) -> Double,
    derivative: (Double) -> Double,
): Double {
    var lo = 0.0
    var hi = upper
    var current = initial
    repeat(48) {
        val error = residual(current)
        if (error == 0.0) return current
        if (error < 0.0) lo = current else hi = current
        if (hi - lo <= 2e-15) return lo
        val slope = derivative(current)
        val next = current - error / slope
        if (slope > 0.0 && abs(next - current) <= 2e-15) return minOf(current, next).coerceIn(lo, hi)
        current = if (slope > 0.0 && next > lo && next < hi) next else (lo + hi) * 0.5
    }
    return lo
}

internal inline fun bisect(lower: Double, upper: Double, moveLower: (Double) -> Boolean): Double {
    var lo = lower
    var hi = upper
    repeat(48) {
        val mid = (lo + hi) * 0.5
        if (moveLower(mid)) lo = mid else hi = mid
    }
    return lo
}
