package seeyuer.sayin.polish

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.CoreConfig
import seeyuer.sayin.config.LexiconConfig
import seeyuer.sayin.config.PolishPreferences

class RefinementRequestTest {
    @Test fun unusableStoredPreferencesStayEditableAndBlockTheRequest() {
        val terms = "a=b\ntruncated"
        val config = AppConfig(lexicon = LexiconConfig(polishHotwords = terms)).validatedSnapshot()
        assertEquals(terms, config.lexicon.polishHotwords)
        assertNull(RefinementRequest.prepare("不要上线", PolishMode.Text, PolishSource.Ime,
            null, null, null, config.core.polish, terms))
    }

    @Test fun acceptedTermsAndSupplementaryCodePointsReachTheModel() {
        val style = "😀".repeat(200)
        val terms = "one,two=三，四=五"
        val config = AppConfig(core = CoreConfig(polish = PolishPreferences(customRewrite = style)),
            lexicon = LexiconConfig(polishHotwords = terms)).validatedSnapshot()
        val request = checkNotNull(RefinementRequest.prepare(
            "校对 one,two", PolishMode.Text, PolishSource.Ime, null, null, null,
            config.core.polish, config.lexicon.polishHotwords,
        ))
        assertTrue(style in request.messages.system)
        assertTrue(terms in request.messages.system)
    }

    @Test fun explicitSceneAndTranslationStyleOverrideApplicationGuess() {
        val preferences = PolishPreferences(appRules = mapOf("vs code" to PolishScene.Chat))
        fun request(mode: PolishMode, style: PolishTranslateStyle? = null) = checkNotNull(RefinementRequest.prepare(
            "帮我看一下", mode, PolishSource.Ime, "en", style, "VS Code", preferences, "",
        )).messages.system
        val text = request(PolishMode.Text)
        assertTrue(text.contains(PolishScene.Chat.prompt))
        assertFalse(text.contains(PolishScene.Code.prompt))
        assertFalse(text.contains("目标应用：VS Code"))
        assertTrue(request(PolishMode.Translate).contains(PolishTranslateStyle.Chat.line))
        val formal = request(PolishMode.Translate, PolishTranslateStyle.Formal)
        assertTrue(formal.contains(PolishTranslateStyle.Formal.line))
        assertFalse(formal.contains(PolishTranslateStyle.Chat.line))
    }

    @Test fun previewHidesPartialEntitiesSurrogatesAndControlText() {
        val request = prepared("请保留 a & b。")
        assertEquals("请保留 a ", request.preview("请保留 a &am"))
        assertEquals("请保留 a & b", request.preview("请保留 a &amp; b"))
        assertEquals("正文", request.preview("正文\uD83D"))
        assertEquals("正文", request.preview("正文&l"))
        assertEquals("", request.preview("正文&lt;think&gt;隐藏内容"))
        assertEquals("", request.preview("正文<tool_call>{}"))
    }

    @Test fun validationChecksTheValueThatWouldBeCommitted() {
        val source = "\n    我想让它输出 <think> 标签看看\n"
        val request = prepared(source)
        assertEquals(RefinementResult.Completed(source, 5), request.validate("我想让它输出 &lt;think&gt; 标签看看", 5))
        assertEquals(RefinementResult.Failed(PolishFailure.InvalidResponse),
            request.validate("我想让它输出标签看看", 5))
        assertEquals(RefinementResult.Failed(PolishFailure.InvalidResponse),
            request.validate("&lt;think&gt;说明&lt;/think&gt;", 5))
        assertEquals(RefinementResult.Failed(PolishFailure.TooLarge), request.validate("😀".repeat(4_001), 5))
    }

    private fun prepared(text: String) = checkNotNull(RefinementRequest.prepare(
        text, PolishMode.Voice, PolishSource.Speech, null, null, null, PolishPreferences(), "",
    ))
}
