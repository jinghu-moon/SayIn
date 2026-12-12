package seeyuer.miuix.foundation.shape

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothCapsuleShapeTest {
    @Test
    fun invalidBoundsAndInsetsStopBeforeSolvingOrDrawing() {
        val shape = CapsuleShapes.Standard
        val density = Density(1f)
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)) {
            for (size in listOf(Size(value, 100f), Size(200f, value))) {
                assertNull(shape.resolveShoulder(size, density))
                val empty = shape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Rectangle
                assertEquals(Rect.Zero, empty.rect)
            }
        }
        for (inset in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -1f)) {
            assertNull(shape.resolveShoulder(Size(200f, 100f), density, inset))
        }
    }

    @Test
    fun kernelRejectsInvalidGeometryAndTinyBudgetsRemainBracketed() {
        for (angle in listOf(Double.NaN, Double.POSITIVE_INFINITY, -0.5, 0.0)) {
            assertNull(fitBlossShoulder(angle, 0.0))
        }
        for (inset in listOf(Double.NaN, Double.POSITIVE_INFINITY, -0.1, 1.0, 2.0)) {
            assertNull(fitBlossShoulder(.4, inset))
        }
        val upper = radians(42.0)
        for (budget in listOf(0.0, Double.MIN_VALUE, 1e-16, 1e-15, 1e-14)) {
            val angle = resolveBlossCornerAngle(upper, budget)
            assertTrue(angle in 0.0..upper)
            assertEquals(budget, angle, 2e-15)
        }
    }

    @Test
    fun shoulderPolynomialsMatchDirectSimpsonSums() {
        val steps = 48
        val angles = listOf(1.001e-5) + (1..450).map { radians(it / 10.0) }
        for (angle in angles) {
            var x = 0.0
            var y = 0.0
            integrateBlossShoulder(angle).forEachIndexed { index, segment ->
                val first = (blossKnot(index) * steps).toInt()
                val last = (blossKnot(index + 1) * steps).toInt()
                val start = heading(first.toDouble() / steps, angle)
                val end = heading(last.toDouble() / steps, angle)
                var dx = 0.0
                var dy = 0.0
                var crossStart = 0.0
                var crossEnd = 0.0
                for (sample in first..last) {
                    val theta = heading(sample.toDouble() / steps, angle)
                    val weight = when {
                        sample == first || sample == last -> 1.0
                        (sample - first) % 2 == 0 -> 2.0
                        else -> 4.0
                    }
                    dx += weight * cos(theta)
                    dy += weight * sin(theta)
                    crossStart += weight * sin(theta - start)
                    crossEnd += weight * sin(end - theta)
                }
                val scale = 2.0 * angle / (3.0 * steps)
                x += scale * dx
                y += scale * dy
                assertEquals("angle=$angle segment=$index x", x, segment.end.x, 2e-14 * x)
                assertEquals("angle=$angle segment=$index y", y, segment.end.y, 2e-14 * y)
                assertEquals("angle=$angle segment=$index d0", scale * crossStart, segment.crossStart, 2e-14 * scale * crossStart)
                assertEquals("angle=$angle segment=$index d1", scale * crossEnd, segment.crossEnd, 2e-14 * scale * crossEnd)
            }
        }
    }

    @Test
    fun angleRespectsHeightAndStraightEdgeBudget() {
        for (density in listOf(Density(2.75f), Density(3f), Density(4f))) {
            val height = 48f * density.density
            val shape = CapsuleShapes.Standard
            assertEquals(null, shape.resolveShoulder(Size(height, height), density))
            val short = Size(90f * density.density, 23f * density.density)
            assertEquals(null, shape.resolveShoulder(short, density))
            assertTrue(shape.copy(minHeight = 0.dp).resolveShoulder(short, density) != null)

            var previous = 0.0
            for (step in 1..80) {
                val ratio = 1.0 + step / 100.0
                val shoulder = requireNotNull(shape.resolveShoulder(Size((height * ratio).toFloat(), height), density))
                assertTrue(shoulder.angle >= previous)
                assertTrue(shoulder.extentRatio <= 1.0 + .75 * (ratio - 1) + 1e-7)
                previous = shoulder.angle
            }
            assertEquals(30.0, previous * 180 / PI, 1e-8)
        }
    }

    @Test
    fun fastExtentMatchesDirectIntegrationAndReusesFullShoulder() {
        val density = Density(2.75f)
        val height = 132f
        for (maximum in listOf(.001f, 5f, 26f, 30f, 38f, 42f)) {
            val shape = SmoothCapsuleShape(maxShoulderDeg = maximum)
            val upper = radians(maximum.toDouble())
            for (step in 0..400) {
                val width = height * (1f + step / 400f)
                for (inset in listOf(0f, 11f, 44f, 84f)) {
                    val allowedExtent = 1.0 + .75 * (width - height) / (height + 2.0 * inset)
                    val angle = if (referenceExtent(upper).first <= allowedExtent) upper else
                        bisect(0.0, upper) { referenceExtent(it).first <= allowedExtent }
                    val allowedInset = (height + 2.0 * inset) / (4.0 * referenceExtent(angle).second)
                    val expected = if (angle > 1e-5 && inset <= allowedInset) angle else 0.0
                    val actual = shape.resolveShoulder(Size(width, height), density, inset)
                    assertEquals("maximum=$maximum width=$width inset=$inset", expected, actual?.angle ?: 0.0, 5e-14)
                    if (actual != null) assertTrue(actual.extentRatio <= allowedExtent + 5e-15)
                }
            }
            val full = requireNotNull(shape.resolveShoulder(Size(264f, height), density))
            assertSame(full, shape.resolveShoulder(Size(792f, height * 2), density))
            assertSame(full, shape.resolveShoulder(Size(528f, height), density, inset = 11f))
        }
    }

    @Test
    fun followsContinuousPositiveHandleBranchThroughSupportedAnglesAndFormerBifurcation() {
        for (inset in listOf(0.0, 0.1, 0.2, 0.35, 0.5)) {
            var previous: List<Pair<Double, Double>>? = null
            val limit = if (inset == 0.0) 450 else 420
            for (step in 0..limit) {
                val angle = radians(minOf(0.05 + step / 10.0, limit / 10.0))
                val fit = requireNotNull(fitBlossShoulder(angle, inset)) { "angle=$angle inset=$inset" }
                val handles = fit.mapIndexed { index, cubic ->
                    val t0 = blossKnot(index)
                    val t1 = blossKnot(index + 1)
                    val length = 2 * angle * (t1 - t0) - inset * (heading(t1, angle) - heading(t0, angle))
                    assertTrue(cubic.startHandle > 0.0 && cubic.endHandle > 0.0)
                    cubic.startHandle / length to cubic.endHandle / length
                }
                previous?.zip(handles)?.forEach { (before, after) ->
                    assertTrue("angle=$angle inset=$inset handle changed from $before to $after",
                        abs(before.first - after.first) < .005 && abs(before.second - after.second) < .005)
                }
                previous = handles
            }
        }
    }

    @Test
    fun matchesTheoreticalCurvatureAtKnotsAndHasNoOvershootInSupportedRangeSamples() {
        for (degrees in listOf(.001, .05, .5, 5.0, 15.0, 26.0, 30.0, 38.0, 42.0, 44.2, 45.0)) {
            for (inset in listOf(0.0, 0.18, 0.5)) {
                if (inset > 0 && degrees > 42) continue
                val fit = requireNotNull(fitBlossShoulder(radians(degrees), inset))
                var previous = 0.0
                fit.forEachIndexed { index, cubic ->
                    for (j in 0..200) {
                        val k = cubicCurvature(cubic, j / 200.0) * (1.0 - inset)
                        assertTrue("deg=$degrees q=$inset segment=$index sample=$j: $previous -> $k",
                            k >= previous - 1e-6 && k <= 1.0 + 1e-6)
                        previous = k
                    }
                    for (endpoint in 0..1) {
                        val t = blossKnot(index + endpoint)
                        val k = t * t * (3.0 - 2.0 * t)
                        assertEquals(k / (1.0 - inset * k), cubicCurvature(cubic, endpoint.toDouble()), 1e-7)
                    }
                }
            }
        }
    }

    @Test
    fun hasSubpixelErrorAfterFloatConversionAndAtBothDockingEnds() {
        for ((height, inset) in listOf(132.0 to 11.0, 144.0 to 12.0, 224.0 to 16.0)) {
            for (degrees in listOf(.001, .5, 26.0, 30.0, 38.0, 42.0)) {
                val angle = radians(degrees)
                val geometry = integrateBlossShoulder(angle)
                val outer = requireNotNull(fitBlossShoulder(angle, 0.0, geometry))
                val radius = height / 2 / (geometry.last().end.y + cos(angle))
                val inner = requireNotNull(fitBlossShoulder(angle, inset / radius, geometry))
                val reference = referenceShoulder(angle)
                for (side in listOf(-1.0, 1.0)) {
                    fun pixels(point: BlossPoint) = BlossPoint(650.0 + side * point.x * radius, point.y * radius)
                    val outerReference = reference.map(::pixels)
                    var fitError = 0.0
                    var gapError = 0.0
                    for ((fit, gap) in listOf(outer to 0.0, inner to inset)) {
                        for (cubic in fit) {
                            val p = listOf(cubic.start, cubic.first, cubic.second, cubic.end).map {
                                pixels(it) + BlossPoint(0.0, gap)
                            }
                            val rendered = p.map { BlossPoint(it.x.toFloat().toDouble(), it.y.toFloat().toDouble()) }
                            for (controls in listOf(p, rendered)) {
                                for (i in 0..24) {
                                    val distance = distanceToPolyline(pointOnCubic(controls, i / 24.0), outerReference)
                                    if (gap == 0.0) fitError = maxOf(fitError, distance)
                                    else gapError = maxOf(gapError, abs(distance - gap))
                                }
                            }
                        }
                    }
                    assertTrue("height=$height angle=$degrees fit=$fitError", fitError < .002)
                    assertTrue("height=$height angle=$degrees gap error=$gapError", gapError < .002)
                    if (side > 0) println("${height.toInt()}px ${degrees}deg fit=$fitError gap=$gapError")
                }
            }
        }
    }

    @Test
    fun fittedInnerAndOuterShouldersPreserveDockingGapAfterFloatConversion() {
        for (degrees in listOf(26.0, 30.0, 38.0, 42.0)) {
            val angle = radians(degrees)
            val geometry = integrateBlossShoulder(angle)
            val outer = requireNotNull(fitBlossShoulder(angle, 0.0, geometry))
            val radius = 112.0 / (geometry.last().end.y + cos(angle))
            for (ratio in listOf(0.1, 0.35, 0.5)) {
                val inner = requireNotNull(fitBlossShoulder(angle, ratio, geometry))
                val inset = ratio * radius
                for (side in listOf(-1.0, 1.0)) {
                    fun samples(cubics: List<BlossCubic>, top: Double) = cubics.flatMap { cubic ->
                        val controls = listOf(cubic.start, cubic.first, cubic.second, cubic.end).map {
                            BlossPoint((650.0 + side * it.x * radius).toFloat().toDouble(),
                                (top + it.y * radius).toFloat().toDouble())
                        }
                        (0..128).map { pointOnCubic(controls, it / 128.0) }
                    }
                    val outside = samples(outer, 0.0).distinct()
                    val gapError = samples(inner, inset).maxOf { abs(distanceToPolyline(it, outside) - inset) }
                    assertTrue("deg=$degrees q=$ratio side=$side gap=$gapError px", gapError < .002)
                }
            }
        }
    }
}

private fun radians(degrees: Double) = degrees * PI / 180.0

private fun heading(t: Double, angle: Double) = angle * (2.0 * t * t * t - t * t * t * t)

private fun referenceExtent(angle: Double): Pair<Double, Double> {
    val steps = 48
    var x = 0.0
    var y = 0.0
    for (i in 0..steps) {
        val theta = heading(i.toDouble() / steps, angle)
        val weight = when {
            i == 0 || i == steps -> 1.0
            i % 2 == 0 -> 2.0
            else -> 4.0
        }
        x += weight * cos(theta)
        y += weight * sin(theta)
    }
    val scale = 2.0 * angle / (3.0 * steps)
    val halfHeight = y * scale + cos(angle)
    return (1.0 - sin(angle) + x * scale) / halfHeight to halfHeight
}

private fun cubicCurvature(cubic: BlossCubic, t: Double): Double {
    val a = cubic.first - cubic.start
    val b = cubic.second - cubic.first
    val c = cubic.end - cubic.second
    val u = 1 - t
    val velocity = (a * (u * u) + b * (2 * t * u) + c * (t * t)) * 3.0
    val acceleration = ((b - a) * u + (c - b) * t) * 6.0
    val speed = hypot(velocity.x, velocity.y)
    return (velocity.x * acceleration.y - velocity.y * acceleration.x) / (speed * speed * speed)
}

private fun pointOnCubic(p: List<BlossPoint>, t: Double): BlossPoint {
    val u = 1 - t
    return p[0] * (u * u * u) + p[1] * (3 * u * u * t) + p[2] * (3 * u * t * t) + p[3] * (t * t * t)
}

private fun referenceShoulder(angle: Double): List<BlossPoint> {
    val samples = 2400
    val dt = 1.0 / samples
    var position = BlossPoint(0.0, 0.0)
    fun tangent(t: Double): BlossPoint {
        val theta = heading(t, angle)
        return BlossPoint(cos(theta), sin(theta))
    }
    return List(samples + 1) { index ->
        if (index > 0) {
            val t = (index - 1) * dt
            position += (tangent(t) + tangent(t + dt / 2) * 4.0 + tangent(t + dt)) * (2 * angle * dt / 6)
        }
        position
    }
}

private fun distanceToPolyline(p: BlossPoint, reference: List<BlossPoint>): Double {
    var best = Double.POSITIVE_INFINITY
    for (i in 0 until reference.lastIndex) {
        val start = reference[i]
        val delta = reference[i + 1] - start
        val relative = p - start
        val fraction = ((relative.x * delta.x + relative.y * delta.y) / (delta.x * delta.x + delta.y * delta.y)).coerceIn(0.0, 1.0)
        val error = relative - delta * fraction
        best = minOf(best, error.x * error.x + error.y * error.y)
    }
    return kotlin.math.sqrt(best)
}
