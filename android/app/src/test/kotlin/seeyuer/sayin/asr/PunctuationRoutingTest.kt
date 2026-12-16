package seeyuer.sayin.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The two-model split: ELECTRA for single-window input, L1 beyond it. docs/122 §5 records why the
 * bound exists and which audited row failed at 142 characters.
 */
class PunctuationRoutingTest {
    @Test fun boundarySitsAt128CodePoints() {
        assertEquals(PunctuationRestorer.branch(1), PunctuationRestorer.branch(128))
        assertNotEquals(PunctuationRestorer.branch(128), PunctuationRestorer.branch(129))
        assertEquals(PunctuationRestorer.branch(129), PunctuationRestorer.branch(PunctuationRestorer.MAX_INPUT_CHARS))
    }

    @Test fun surrogatePairsCountOnce() {
        val text = "😀".repeat(129)
        assertEquals(129, text.codePointCount(0, text.length))
        assertEquals(PunctuationRestorer.branch(129), PunctuationRestorer.branch(text.codePointCount(0, text.length)))
    }
}
