package seeyuer.sayin.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.model.NormalizedRect
import seeyuer.sayin.imageeditor.render.bakeImageEdit

@RunWith(AndroidJUnit4::class)
class ImageEditorPixelsInstrumentedTest {
    @Test fun rotateCropAndOpaqueCoverSurviveTheFrozenPng() {
        val source = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        try {
            source.setPixel(24, 13, Color.GREEN)
            val spec = ImageEditSpec(
                rotationQuarterTurns = 1,
                cropRect = NormalizedRect(.25f, 1f / 6, .75f, 5f / 6),
                ops = listOf(EditOp.RedactRect(1, 0x22010203, NormalizedRect(.4f, .4f, .6f, .6f))),
            )
            val pixels = bakeImageEdit(source, spec, 16_000)
            try {
                encodeImagePixels(pixels, ImageMime.PNG).use { stored ->
                    assertEquals(40, stored.metadata.width)
                    assertEquals(40, stored.metadata.height)
                    assertEquals(ImageMime.PNG, inspectImageContainer(stored.bytes))
                    val decoded = BitmapFactory.decodeByteArray(stored.bytes, 0, stored.bytes.size)
                    try {
                        assertEquals(Color.TRANSPARENT, decoded.getPixel(1, 1))
                        assertEquals(Color.GREEN, decoded.getPixel(36, 4))
                        for (x in 15..24) for (y in 13..26) assertEquals(0xff010203.toInt(), decoded.getPixel(x, y))
                    } finally { decoded.recycle() }
                }
            } finally { pixels.recycle() }
            assertThrows(IllegalArgumentException::class.java) { bakeImageEdit(source, spec, 4_800) }
        } finally { source.recycle() }
    }

    @Test fun exportsMaximumPixelCountWithAnOpaqueCover() {
        val side = 4_000
        val budget = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(32_000_000)
        val spec = ImageEditSpec(ops = listOf(EditOp.RedactRect(1, Color.BLACK, NormalizedRect(.25f, .25f, .75f, .75f))))
        val memory = Debug.MemoryInfo()
        fun pss(): Int { Debug.getMemoryInfo(memory); return memory.totalPss }
        val before = pss()
        val elapsed = mutableListOf<Long>()
        var peak = before
        repeat(3) {
            val start = SystemClock.elapsedRealtime()
            val source = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            try {
                source.eraseColor(Color.WHITE)
                val changed = bakeImageEdit(source, spec, budget)
                try {
                    encodeImagePixels(changed, ImageMime.PNG).use { result ->
                        assertEquals(MAX_IMAGE_PIXELS, result.metadata.width.toLong() * result.metadata.height)
                        assertEquals(Color.BLACK, changed.getPixel(side / 2, side / 2))
                        assertEquals(Color.WHITE, changed.getPixel(0, 0))
                        peak = maxOf(peak, pss())
                    }
                } finally { changed.recycle() }
            } finally { source.recycle() }
            elapsed += SystemClock.elapsedRealtime() - start
        }
        Log.i("SayInImageMotion", "16 MP export ms=$elapsed, PSS KiB before=$before sampledPeak=$peak after=${pss()}")
    }

    @Test fun mosaicEraserLeavesOriginalPixelsAndCoverRemainsAboveTheInk() {
        val source = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        try {
            val color = IntArray(144 * 144) { if (it % 2 == 0) Color.BLACK else Color.WHITE }
            source.setPixels(color, 0, 144, 0, 0, 144, 144)
            val spec = ImageEditSpec(ops = listOf(
                EditOp.MosaicOp.Rect(1, NormalizedRect(.2f, .2f, .8f, .8f)),
                EditOp.MosaicOp.Stroke(2, .06f, floatArrayOf(.1f, .9f, .9f, .9f)),
                EditOp.MosaicOp.Stroke(3, .08f, floatArrayOf(.25f, .5f, .75f, .5f), isEraser = true),
                EditOp.BrushStroke(4, Color.GREEN, .04f, floatArrayOf(.25f, .6f, .75f, .6f)),
                EditOp.RedactRect(5, Color.BLUE, NormalizedRect(.45f, .55f, .55f, .65f)),
            ))
            val output = bakeImageEdit(source, spec, 65_000)
            try {
                assertEquals(source.getPixel(5, 5), output.getPixel(5, 5))
                assertNotEquals(source.getPixel(70, 50), output.getPixel(70, 50))
                assertNotEquals(source.getPixel(70, 129), output.getPixel(70, 129))
                assertEquals(source.getPixel(70, 72), output.getPixel(70, 72))
                assertEquals(Color.GREEN, output.getPixel(48, 86))
                assertEquals(Color.BLUE, output.getPixel(72, 86))
            } finally { output.recycle() }
        } finally { source.recycle() }
    }
}
