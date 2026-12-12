package seeyuer.sayin.imageeditor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.imageeditor.model.*
import seeyuer.sayin.imageeditor.render.ImageBakePipeline

@RunWith(AndroidJUnit4::class)
class AnnotationInstrumentedTest {
    @Test fun annotationsAndHistory() {
        val source = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val arrow = EditOp.Arrow(1, .1f, .2f, .9f, .2f, Color.RED, .03f)
        val text = EditOp.Text(2, .1f, .4f, "Test", Color.BLUE, .1f)
        val history = EditHistory()
        val spec = history.commit(ImageEditSpec(ops = listOf(arrow, text)))
        assertEquals(0, history.undo()!!.ops.size)
        assertEquals(spec, history.redo())
        val result = ImageBakePipeline.bakeToBitmap(source, spec, 200)
        try {
            assertEquals(Color.RED, result.getPixel(60, 40))
            assertTrue((80 until 110).any { y -> (20 until 90).any { x -> result.getPixel(x, y) != Color.WHITE } })
        } finally { result.recycle(); source.recycle() }
    }

    @Test fun narrowTextBoxWrapsExportedText() {
        val source = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val text = EditOp.Text(1, .1f, .1f, "One two three", Color.BLACK, .1f, .23f)
        val narrow = ImageBakePipeline.bakeToBitmap(source, ImageEditSpec(ops = listOf(text)), 200)
        val wide = ImageBakePipeline.bakeToBitmap(source, ImageEditSpec(ops = listOf(text.copy(boxWidthRatio = .85f))), 200)
        try {
            assertTrue((47 until 100).any { y -> (20 until 85).any { x -> narrow.getPixel(x, y) != Color.WHITE } })
            assertTrue((47 until 100).all { y -> (20 until 85).all { x -> wide.getPixel(x, y) == Color.WHITE } })
        } finally {
            narrow.recycle()
            wide.recycle()
            source.recycle()
        }
    }

    @Test fun rotatedEffectsExportAtTheirNewPositions() {
        val source = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                source.setPixel(x, y, Color.rgb(100 + x % 100, 100 + y % 100, 255))
            }
        }
        val text = EditOp.Text(1, .20f, .12f, "Rotate", Color.BLACK, .09f, .38f, rotationDegrees = 90f)
        val redact = EditOp.RedactRect(2, Color.BLACK, NormalizedRect(.10f, .56f, .40f, .66f), rotationDegrees = 90f)
        val mosaic = EditOp.MosaicOp.Rect(3, NormalizedRect(.52f, .54f, .92f, .64f), rotationDegrees = 90f)
        val equivalentMosaic = mosaic.copy(rect = NormalizedRect(.67f, .39f, .77f, .79f), rotationDegrees = 0f)
        val rotated = ImageBakePipeline.bakeToBitmap(source, ImageEditSpec(ops = listOf(text, redact, mosaic)), 200)
        val reference = ImageBakePipeline.bakeToBitmap(source, ImageEditSpec(ops = listOf(equivalentMosaic)), 200)
        try {
            assertTrue((48 until 75).any { y -> (24 until 40).any { x -> rotated.getPixel(x, y) != source.getPixel(x, y) } })
            assertEquals(source.getPixel(67, 32), rotated.getPixel(67, 32))
            assertEquals(Color.BLACK, rotated.getPixel(50, 100))
            assertEquals(source.getPixel(26, 122), rotated.getPixel(26, 122))
            assertEquals(source.getPixel(110, 118), rotated.getPixel(110, 118))

            val mosaicSamples = (86 until 110).map { y -> rotated.getPixel(140, y) }
            assertEquals((86 until 110).map { y -> reference.getPixel(140, y) }, mosaicSamples)
            assertNotEquals((86 until 110).map { y -> source.getPixel(140, y) }, mosaicSamples)
        } finally {
            rotated.recycle()
            reference.recycle()
            source.recycle()
        }
    }
}
