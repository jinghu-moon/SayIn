package seeyuer.sayin.imageeditor.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditHistoryTest {

    @Test
    fun `normalizedTurns wraps negative and overflow turns into 0 to 3`() {
        assertEquals(0, ImageEditSpec(rotationQuarterTurns = 0).normalizedTurns)
        assertEquals(1, ImageEditSpec(rotationQuarterTurns = 5).normalizedTurns)
        assertEquals(3, ImageEditSpec(rotationQuarterTurns = -1).normalizedTurns)
        assertEquals(2, ImageEditSpec(rotationQuarterTurns = -6).normalizedTurns)
        assertFalse(ImageEditSpec(rotationQuarterTurns = 4).isModified)
    }

    @Test
    fun `edit op value equality compares FloatArray contents`() {
        val strokeA = EditOp.BrushStroke(1L, 0xFF000000.toInt(), 0.02f, floatArrayOf(0.1f, 0.2f, 0.5f, 0.6f))
        val strokeB = EditOp.BrushStroke(1L, 0xFF000000.toInt(), 0.02f, floatArrayOf(0.1f, 0.2f, 0.5f, 0.6f))
        val strokeC = EditOp.BrushStroke(1L, 0xFF000000.toInt(), 0.02f, floatArrayOf(0.1f, 0.2f, 0.5f, 0.7f))

        assertEquals(strokeA, strokeB)
        assertEquals(strokeA.hashCode(), strokeB.hashCode())
        assertNotEquals(strokeA, strokeC)

        val mosaicA = EditOp.MosaicOp.Stroke(2L, 0.05f, floatArrayOf(0.3f, 0.4f), isEraser = false)
        val mosaicB = EditOp.MosaicOp.Stroke(2L, 0.05f, floatArrayOf(0.3f, 0.4f), isEraser = false)
        assertEquals(mosaicA, mosaicB)
        assertEquals(mosaicA.hashCode(), mosaicB.hashCode())
    }

    @Test
    fun `history supports undo redo and clears redo branch on new commit`() {
        val history = EditHistory()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        val step1 = ImageEditSpec(rotationQuarterTurns = 1)
        val step2 = step1.copy(cropRect = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f))
        val step3Branch = step1.copy(
            ops = listOf(EditOp.RedactRect(1L, 0xFF121212.toInt(), NormalizedRect(0.2f, 0.2f, 0.4f, 0.4f))),
        )

        history.commit(step1)
        history.commit(step2)
        history.commit(step2)
        assertEquals(step2, history.current)

        assertEquals(step1, history.undo())
        assertTrue(history.canRedo)
        assertEquals(step2, history.redo())
        assertNull(history.redo())

        history.undo()
        history.commit(step3Branch)
        assertFalse(history.canRedo)
        assertEquals(step3Branch, history.current)
        assertEquals(step1, history.undo())
    }

    @Test
    fun `history evicts oldest entries beyond maxDepth`() {
        val history = EditHistory(maxDepth = 3)
        for (i in 1..5) {
            history.commit(ImageEditSpec(rotationQuarterTurns = i))
        }
        var undoCount = 0
        while (history.undo() != null) undoCount++
        assertEquals(3, undoCount)
        assertEquals(2, history.current.rotationQuarterTurns)
    }
}
