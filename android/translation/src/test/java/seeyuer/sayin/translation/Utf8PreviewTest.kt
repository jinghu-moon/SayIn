package seeyuer.sayin.translation
import org.junit.Assert.*
import org.junit.Test

class Utf8PreviewTest {
    @Test fun controlMarkersStayHiddenAcrossPieces() {
        val output = RefinementOutput()
        for (marker in listOf("<think>", "</think>", "<tool_call>", "<|assistant|>", "<｜end▁of▁sentence｜>")) {
            for (size in 1 until marker.length) {
                val prefix = output.preview("正文" + marker.take(size))
                assertTrue(prefix == null || prefix == "正文")
            }
            assertNull(output.preview("正文${marker}隐藏内容"))
        }
        assertEquals("公式 a < b", output.preview("公式 a < b"))
    }

    @Test fun onlyOriginalLiteralsRoundTripAcrossPieces() {
        val source = "原样保留 <think>、&lt;think&gt;、<|user|> 和 [SAYIN_LITERAL:1]"
        val (encoded, literals) = RefinementOutput.protect("用正文回答", source)
        val output = RefinementOutput(literals)
        assertEquals(3, literals.size)
        val marker = literals.keys.first()
        assertFalse(encoded.contains("<think>"))
        assertFalse(encoded.contains("&lt;think&gt;"))
        assertFalse(encoded.contains("<|user|>"))
        for (end in 1..encoded.length) {
            val preview = output.preview(encoded.take(end)).orEmpty()
            assertTrue("partial placeholder leaked at $end", source.startsWith(preview))
        }
        assertEquals(source, output.preview(encoded))
        assertEquals(source, output.finish(encoded))
        assertNull(output.finish(encoded.replace(marker, "")))
        assertNull(output.finish(encoded + marker))
        assertNull(output.finish(encoded + "<think>隐藏内容</think>"))
        assertNull(output.finish(encoded + marker.replace(":1]", ":9]")))
    }

    @Test fun everyTokenBoundaryPreservesChineseEmojiAndNewlines() {
        val text = "中文😊🚀❤️\nSayIn\u0000末尾"
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (end in 0..bytes.size) {
            val prefix = Utf8Preview.completePrefix(bytes.copyOf(end))
            assertTrue(text.startsWith(prefix))
            assertFalse(prefix.contains('\uFFFD'))
        }
        assertEquals(text, Utf8Preview.completePrefix(bytes))
    }
}
