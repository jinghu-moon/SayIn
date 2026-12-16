package seeyuer.sayin.asr

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PunctuationInputCaptureTest {
    @Test fun writesOnlyWhileFlagExists() {
        val dir = Files.createTempDirectory("punc-capture").toFile()
        val capture = PunctuationInputCapture(dir) { it.run() }
        val log = File(dir, PunctuationInputCapture.LOG)

        capture.record(1, "x-asr", "今天天气很好", "今天天气很好")
        assertFalse(log.exists())

        File(dir, PunctuationInputCapture.FLAG).createNewFile()
        capture.record(2, "x-asr", "打开 v 一点二", "打开 v1.2，好的")
        capture.record(3, "r2t2", "第二句", "第二句")
        val rows = log.readLines(Charsets.UTF_8).map(::JSONObject)
        assertEquals(listOf("打开 v1.2，好的", "第二句"), rows.map { it.getString("polished") })
        assertEquals("打开 v 一点二", rows[0].getString("raw"))
        assertEquals(listOf("x-asr", "r2t2"), rows.map { it.getString("engine") })
        assertEquals(2, rows.map { it.getString("id") }.toSet().size)
        assertFalse(rows.any { it.has("sent") })

        File(dir, PunctuationInputCapture.FLAG).delete()
        capture.recordSent(3, "关闭后不再写入")
        capture.record(4, "x-asr", "关闭后", "关闭后")
        assertFalse(File(dir, PunctuationInputCapture.SENT).exists())
        assertEquals(2, log.readLines(Charsets.UTF_8).size)
        dir.deleteRecursively()
    }

    @Test fun onlyLinkOneReceiptToItsOwnLoggedSession() {
        val dir = Files.createTempDirectory("punc-pair").toFile()
        try {
            val capture = PunctuationInputCapture(dir) { it.run() }
            val sent = File(dir, PunctuationInputCapture.SENT)
            capture.record(1, "x-asr", "一", "一")
            File(dir, PunctuationInputCapture.FLAG).createNewFile()
            capture.recordSent(1, "未采集")
            capture.record(2, "x-asr", "二", "二")
            capture.record(3, "qwen-06", "今天几点开会", "今天几点开会")
            capture.recordSent(2, "迟到的旧回执")
            assertFalse(sent.exists())
            capture.recordSent(3, "今天\n几点开会？")
            capture.recordSent(3, "重复回执")
            val row = JSONObject(sent.readLines().single())
            val log = File(dir, PunctuationInputCapture.LOG)
            assertEquals(JSONObject(log.readLines().last()).getString("id"), row.getString("id"))
            assertEquals("今天 几点开会？", row.getString("sent"))
            capture.record(4, "x-asr", "", " ")
            capture.recordSent(4, "空定稿")
            assertEquals(2, log.readLines().size)
            assertEquals(1, sent.readLines().size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
