package seeyuer.miuix.foundation.shape

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothRoundedCornerShapeTest {
    private val density = Density(1f)
    private val ltr = LayoutDirection.Ltr

    @Test
    fun cornerExtentMatchesDirectSimpsonIntegrationAndInvertsMonotonically() {
        val upper = 42.0 * PI / 180.0
        var previous = 0.0
        for (step in 0..420) {
            val expectedAngle = upper * step / 420
            var x = 0.0
            var y = 0.0
            for (sample in 0..48) {
                val t = sample / 48.0
                val theta = expectedAngle * t * t * t * (2 - t)
                val weight = if (sample == 0 || sample == 48) 1 else if (sample % 2 == 0) 2 else 4
                x += weight * cos(theta)
                y += weight * sin(theta)
            }
            val scale = 2 * expectedAngle / 144
            val extra = (x * scale - sin(expectedAngle)) / (y * scale + cos(expectedAngle))
            val angle = resolveBlossCornerAngle(upper, extra)
            assertEquals(expectedAngle, angle, 8e-15)
            assertEquals(1 + extra, BlossShoulder(angle).cornerExtentRatio, 4e-15)
            assertTrue(angle >= previous)
            previous = angle
        }
    }

    @Test
    fun mapsLogicalRadiiAndUsesOneGlobalScale() {
        val shape = SmoothRoundedCornerShape(60.dp, 60.dp, 24.dp, 0.dp)
        val size = Size(100f, 120f)
        val normal = shape.resolveGeometry(size, ltr, density)
        val rtl = shape.resolveGeometry(size, LayoutDirection.Rtl, density)
        assertEquals(RoundedCornerRadii(50.0, 50.0, 20.0, 0.0), normal.outer)
        assertEquals(RoundedCornerRadii(50.0, 50.0, 0.0, 20.0), rtl.outer)
        assertNull(normal.shoulder)
    }

    @Test
    fun thresholdsUseLargestNormalizedOuterRadiusForThePair() {
        val shape = SmoothRoundedCornerShape(16.dp, 16.dp, 4.dp, 0.dp, minRadius = 16.dp)
        val size = Size(240f, 144f)
        val full = requireNotNull(shape.resolveGeometry(size, ltr, density).shoulder)
        val nested = shape.resolveGeometry(size, ltr, density, insetPx = 15.5f)
        assertSame(full, nested.shoulder)
        assertEquals(RoundedCornerRadii(0.5, 0.5, 0.0, 0.0), nested.inner)
        assertSame(full, shape.resolveGeometry(Size(300f, 160f), ltr, density).shoulder)
        assertNull(shape.copy(minRadius = 16.1.dp).resolveGeometry(size, ltr, density).shoulder)
        val twoCorners = SmoothRoundedCornerShape(16.dp, 16.dp, 0.dp, 0.dp, minRadius = 8.dp)
        assertNotNull(twoCorners.resolveGeometry(size, ltr, density).shoulder)
        assertNull(twoCorners.resolveGeometry(Size(14f, 20f), ltr, density).shoulder)
    }

    @Test
    fun nestedBudgetUsesTheInnerEdgeWhenANeighborIsSquare() {
        val shape = SmoothRoundedCornerShape(0.dp, 60.dp, 0.dp, 0.dp)
        val size = Size(80f, 120f)
        val result = shape.resolveGeometry(size, ltr, density, insetPx = 6f)
        assertEquals(60.0, result.outer.topRight, 0.0)
        assertEquals(54.0, requireNotNull(result.inner).topRight, 0.0)
        assertEquals(Size(68f, 108f), result.innerSize)
        assertEquals(1 + .75 * (68 - 54) / 54, requireNotNull(result.shoulder).cornerExtentRatio, 5e-15)
    }

    @Test
    fun nestedNormalizationKeepsCentersWhenAnInnerCornerVanishes() {
        val shape = SmoothRoundedCornerShape(4.dp, 90.dp, 0.dp, 2.dp)
        val size = Size(80f, 120f)
        val result = shape.resolveGeometry(size, ltr, density, insetPx = 6f)
        assertEquals(74.0, result.outer.topRight, 1e-13)
        assertEquals(68.0, requireNotNull(result.inner).topRight, 1e-13)
        assertEquals(74.0 / 90 * 4, result.outer.topLeft, 1e-13)
        assertEquals(0.0, result.inner.topLeft, 0.0)
        assertNull(result.shoulder)
    }

    @Test
    fun randomizedPairsRespectBothEdgeBudgetsAndKeepPositiveCornersConcentric() {
        val random = Random(8602)
        fun checkEdges(r: RoundedCornerRadii, size: Size, extent: Double) {
            val horizontal = listOf(r.topLeft + r.topRight, r.bottomLeft + r.bottomRight)
            val vertical = listOf(r.topRight + r.bottomRight, r.topLeft + r.bottomLeft)
            for ((length, sums) in listOf(size.width to horizontal, size.height to vertical)) {
                for (sum in sums) {
                    assertTrue(sum <= length + 1e-8)
                    assertTrue(length - sum * extent >= .25 * (length - sum) - 1e-8)
                }
            }
        }
        repeat(2_000) {
            val scale = Density(if (it % 2 == 0) 2.75f else 1f)
            val shape = SmoothRoundedCornerShape(
                random.nextInt(0, 120).dp, random.nextInt(0, 120).dp,
                random.nextInt(0, 120).dp, random.nextInt(0, 120).dp,
                maxShoulderDeg = 42f,
            )
            val size = Size(random.nextInt(8, 360).toFloat(), random.nextInt(8, 360).toFloat())
            val inset = random.nextInt(0, (size.minDimension / 2).toInt()).toFloat()
            val result = shape.resolveGeometry(size, ltr, scale, inset)
            val extent = result.shoulder?.cornerExtentRatio ?: 1.0
            val inner = requireNotNull(result.inner)
            checkEdges(result.outer, size, extent)
            checkEdges(inner, result.innerSize, extent)
            val outerRadii = listOf(result.outer.topLeft, result.outer.topRight, result.outer.bottomRight, result.outer.bottomLeft)
            val innerRadii = listOf(inner.topLeft, inner.topRight, inner.bottomRight, inner.bottomLeft)
            for (corner in outerRadii.indices) {
                val outerRadius = outerRadii[corner]
                val innerRadius = innerRadii[corner]
                if (outerRadius <= inset) {
                    assertEquals(0.0, innerRadius, 0.0)
                    continue
                }
                assertTrue(innerRadius > 0.0)
                val right = corner == 1 || corner == 2
                val bottom = corner >= 2
                val outerX = if (right) size.width - outerRadius else outerRadius
                val outerY = if (bottom) size.height - outerRadius else outerRadius
                val innerX = if (right) result.innerSize.width - innerRadius else innerRadius
                val innerY = if (bottom) result.innerSize.height - innerRadius else innerRadius
                assertEquals(outerX, innerX + inset, 1e-8)
                assertEquals(outerY, innerY + inset, 1e-8)
            }
        }
    }

    @Test
    fun collapsedPairRetainsTheLimitingOuterRadiiAndAngle() {
        val size = Size(100f, 100f)
        val shape = SmoothRoundedCornerShape(80.dp, 0.dp, 0.dp, 0.dp)
        val before = shape.resolveGeometry(size, ltr, density, 49.99f)
        val collapsed = shape.resolveGeometry(size, ltr, density, 50f)
        val past = shape.resolveGeometry(size, ltr, density, 75f)
        assertEquals(50.0, collapsed.outer.topLeft, 1e-12)
        assertEquals(collapsed.outer, past.outer)
        assertEquals(50.0, before.outer.topLeft, 0.02)
        assertNull(collapsed.inner)
        assertNull(collapsed.shoulder)
        assertNull(past.shoulder)

        // A disappearing interior with no active corner budget can still have a full outer angle.
        val rounder = SmoothRoundedCornerShape(20.dp)
        val subpixel = rounder.resolveGeometry(size, ltr, density, 49.75f)
        assertEquals(12.0 * RadiansPerDegree, requireNotNull(subpixel.shoulder).angle, 1e-14)
        assertNull(rounder.resolveGeometry(size, ltr, density, 50f).shoulder)

        val tiny = SmoothRoundedCornerShape(.1.dp)
        val tinySize = Size(.5f, .75f)
        val standalone = requireNotNull(tiny.resolveGeometry(tinySize, ltr, density).shoulder)
        assertSame(standalone, tiny.resolveGeometry(tinySize, ltr, density, 0f).shoulder)
        assertSame(standalone, tiny.resolveGeometry(tinySize, ltr, density, .001f).shoulder)
    }

    @Test
    fun roundedFallbackFitsTheRepresentableInnerBounds() {
        val size = Size(1f, 2f)
        val shape = SmoothRoundedCornerShape(1.dp, 0.dp, 0.dp, 0.dp)
        val inset = Math.scalb(3f, -27)
        val geometry = shape.resolveGeometry(size, ltr, density, inset)
        val inner = requireNotNull(geometry.inner)
        val emitted = inner.forRoundedOutline(geometry.innerSize)
        assertEquals(1.0 - 2.0 * inset, inner.topLeft, 1e-16)
        assertEquals(geometry.innerSize.width, emitted.topLeft.toFloat(), 0f)

        val split = RoundedCornerRadii(0.50000002, 0.49999996, 0.0, 0.0)
        val width = Math.nextDown(1f)
        val rounded = split.forRoundedOutline(Size(width, 2f))
        assertTrue(rounded.topLeft.toFloat().toDouble() + rounded.topRight.toFloat().toDouble() <= width)
    }

    @Test
    fun emptyAndInvalidInputsHaveExplicitBehavior() {
        val square = SmoothRoundedCornerShape(0.dp)
        val size = Size(80f, 40f)
        val rectangle = square.createOutline(size, ltr, density) as Outline.Rectangle
        assertEquals(Rect(0f, 0f, 80f, 40f), rectangle.rect)
        assertTrue(square.createOutline(Size.Zero, ltr, density).bounds.isEmpty)
        val shape = SmoothRoundedCornerShape(16.dp, maxShoulderDeg = 0f)
        val emptyInner = shape.createNestedOutlines(size, 20f, ltr, density)
        assertTrue(emptyInner.outer is Outline.Rounded)
        assertTrue(emptyInner.inner.bounds.isEmpty)
        assertThrows(IllegalArgumentException::class.java) { SmoothRoundedCornerShape((-1).dp) }
        assertThrows(IllegalArgumentException::class.java) { SmoothRoundedCornerShape(16.dp, maxShoulderDeg = 43f) }
        assertThrows(IllegalArgumentException::class.java) { shape.createNestedOutlines(size, Float.NaN, ltr, density) }
    }
}
