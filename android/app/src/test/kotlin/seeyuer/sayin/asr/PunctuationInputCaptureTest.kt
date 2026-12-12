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

        capture.record("今天天气很好", "今天天气很好")
        assertFalse(log.exists())

        File(dir, PunctuationInputCapture.FLAG).createNewFile()
        capture.record("打开 v 一点二", "打开 v1.2，好的")
        capture.record("第二句", "第二句")
        val rows = log.readLines(Charsets.UTF_8).map(::JSONObject)
        assertEquals(listOf("打开 v1.2，好的", "第二句"), rows.map { it.getString("polished") })
        assertEquals("打开 v 一点二", rows[0].getString("raw"))

        File(dir, PunctuationInputCapture.FLAG).delete()
        capture.record("关闭后", "关闭后")
        assertEquals(2, log.readLines(Charsets.UTF_8).size)
        dir.deleteRecursively()
    }
}
