package seeyuer.sayin.imageeditor.math

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ViewportTransformTest {

    private val eps = 1e-5f

    @Test
    fun `RotationMath point and rect round-trip across all quarter turns`() {
        val samples = listOf(
            Offset(0f, 0f),
            Offset(1f, 1f),
            Offset(0.18f, 0.73f),
            Offset(0.84f, 0.27f),
        )
        val rect = NormalizedRect(0.12f, 0.24f, 0.68f, 0.85f)

        for (turns in -4..7) {
            for (p in samples) {
                val rot = RotationMath.srcNormToRotNorm(p.x, p.y, turns)
                val back = RotationMath.rotNormToSrcNorm(rot.x, rot.y, turns)
                assertEquals("turns=$turns x", p.x, back.x, eps)
                assertEquals("turns=$turns y", p.y, back.y, eps)
            }
            val rotRect = RotationMath.srcRectToRotRect(rect, turns)
            val backRect = RotationMath.rotRectToSrcRect(rotRect, turns)
            assertEquals(rect.left, backRect.left, eps)
            assertEquals(rect.top, backRect.top, eps)
            assertEquals(rect.right, backRect.right, eps)
            assertEquals(rect.bottom, backRect.bottom, eps)
        }
    }

    @Test
    fun `ViewportTransform screen and srcNorm round-trip under rotation crop and zoom`() {
        val cases = listOf(
            ViewportTransform(
                srcWidth = 1080f,
                srcHeight = 2400f,
                rotationTurns = 1,
                cropRectInSrc = NormalizedRect(0.1f, 0.15f, 0.85f, 0.8f),
                viewportRect = Rect(0f, 160f, 1080f, 1980f),
                isCropMode = false,
                userScale = 2.4f,
                userPan = Offset(120f, -85f),
            ),
            ViewportTransform(
                srcWidth = 2400f,
                srcHeight = 1080f,
                rotationTurns = 3,
                cropRectInSrc = NormalizedRect(0.05f, 0.1f, 0.9f, 0.92f),
                viewportRect = Rect(48f, 180f, 1032f, 1900f),
                isCropMode = true,
            ),
        )

        for (vt in cases) {
            val u = 0.42f
            val v = 0.61f
            val screen = vt.srcNormToScreen(u, v)
            val back = vt.screenToSrcNorm(screen, clampToCrop = false)
            assertEquals(u, back.x, 1e-4f)
            assertEquals(v, back.y, 1e-4f)
        }
    }

    @Test
    fun `applyZoomAndPan keeps pinch centroid anchored to same image point`() {
        val vt = ViewportTransform(
            srcWidth = 1080f,
            srcHeight = 2400f,
            rotationTurns = 0,
            cropRectInSrc = NormalizedRect.Full,
            viewportRect = Rect(0f, 120f, 1080f, 1920f),
            isCropMode = false,
            userScale = 1.8f,
            userPan = Offset(30f, -40f),
        )
        val centroid = Offset(620f, 940f)
        val beforeSrc = vt.screenToSrcNorm(centroid)

        val (nextScale, nextPan) = vt.applyZoomAndPan(
            centroid = centroid,
            zoomChange = 1.5f,
            panChange = Offset.Zero,
        )
        val zoomed = vt.copy(userScale = nextScale, userPan = nextPan)
        val afterSrc = zoomed.screenToSrcNorm(centroid)

        assertEquals(beforeSrc.x, afterSrc.x, 1e-4f)
        assertEquals(beforeSrc.y, afterSrc.y, 1e-4f)
    }

    @Test
    fun `clampPan prevents drifting past viewport boundaries at 1x scale`() {
        val vt = ViewportTransform(
            srcWidth = 1080f,
            srcHeight = 1920f,
            rotationTurns = 0,
            cropRectInSrc = NormalizedRect.Full,
            viewportRect = Rect(0f, 0f, 1080f, 1920f),
            isCropMode = false,
            userScale = 1f,
            userPan = Offset(500f, -500f),
        )
        assertEquals(Offset.Zero, vt.effectivePan)
    }

    @Test
    fun `fitCropToAspectRatio preserves exact pixel ratios within 1px across portrait and landscape`() {
        val resolutions = listOf(
            1080f to 2400f,
            2400f to 1080f,
            1200f to 1200f,
        )
        val ratios = listOf(CropAspectRatio.Square, CropAspectRatio.FourThree, CropAspectRatio.SixteenNine)

        for ((w, h) in resolutions) {
            for (turns in 0..3) {
                val base = ViewportTransform(
                    srcWidth = w,
                    srcHeight = h,
                    rotationTurns = turns,
                    cropRectInSrc = NormalizedRect.Full,
                    viewportRect = Rect(40f, 160f, 1040f, 1860f),
                    isCropMode = true,
                )
                for (aspect in ratios) {
                    val fitted = base.fitCropToAspectRatio(aspect)
                    assertTrue(fitted.left >= -eps && fitted.top >= -eps)
                    assertTrue(fitted.right <= 1f + eps && fitted.bottom <= 1f + eps)
                    assertTrue(fitted.width > 0f && fitted.height > 0f)

                    val updated = base.copy(cropRectInSrc = fitted)
                    val (outW, outH) = updated.outputPixelSize
                    val target = aspect.ratio!!
                    val expectedWFromH = outH * target
                    assertTrue(
                        "src=${w}x$h turns=$turns ratio=$aspect got=${outW}x$outH",
                        abs(outW - expectedWFromH) <= 1.5f,
                    )
                }
            }
        }
    }
}
