package seeyuer.sayin.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance suite for final-text number normalization. The fixture mirrors
 * refer/voice/itn.tsv from the voice-corpus review materials.
 */
class LocalItnCorpusTest {
    @Test fun matchesEveryCorpusCase() {
        assertCorpus(corpus("itn.tsv"), LocalItn::normalize)
    }

    @Test fun isIdempotent() {
        val failures = mutableListOf<String>()
        for (case in corpus("itn.tsv")) {
            val once = LocalItn.normalize(case.input)
            val twice = LocalItn.normalize(once)
            if (twice != once) failures += "${case.id} '${case.input}' once='$once' twice='$twice'"
        }
        assertTrue("${failures.size} cases are not idempotent:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun keepsExistingProductExamples() {
        assertEquals("会议定在2026年11月24号下午3点半。", LocalItn.normalize("会议定在二零二六年十一月二十四号下午三点半。"))
        assertEquals("可在设置选择2、2.5 或 3 秒。", LocalItn.normalize("可在设置选择二、二点五或三秒。"))
    }
}
