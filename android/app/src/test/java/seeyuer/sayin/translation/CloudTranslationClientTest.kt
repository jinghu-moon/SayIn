package seeyuer.sayin.translation

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.polish.PolishProvider

class CloudTranslationClientTest {
    private val config = PolishConfig.preset(PolishProvider.Qwen, "test-key")
    private val qwen = CloudTranslationProvider.Qwen
    private val tencent = CloudTranslationProvider.Tencent

    @Test
    fun translatesWithOnlySourceTextAndDedicatedLanguageParameters() = runBlocking {
        val source = "保留 endpoint 和 https://example.com/test\n端口 8080"
        val translated = "Keep endpoint and https://example.com/test\nPort 8080"
        lateinit var capturedRequest: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            capturedRequest = chain.request()
            response(capturedRequest, 200, completion("stop", translated))
        }.build()

        val result = CloudTranslationClient(http).translate(qwen, config, source, TranslationDirection.Default)
        assertEquals(TranslationEnd.Complete, result.end)
        assertEquals(translated, result.text)
        assertEquals("Bearer test-key", capturedRequest.header("Authorization"))
        assertEquals("/compatible-mode/v1/chat/completions", capturedRequest.url.encodedPath)
        val buffer = Buffer().also { capturedRequest.body!!.writeTo(it) }
        val body = JSONObject(buffer.readUtf8())
        assertEquals("qwen-mt-flash", body.getString("model"))
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals(source, messages.getJSONObject(0).getString("content"))
        val options = body.getJSONObject("translation_options")
        assertEquals("auto", options.getString("source_lang"))
        assertEquals("en", options.getString("target_lang"))
    }

    @Test
    fun acceptsOfficialEndpointsAndRejectsCustomHosts() {
        val endpoint = "https://llm-example.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
        assertEquals("$endpoint/chat/completions", qwen.endpoint(config.copy(baseUrl = endpoint)).toString())
        assertNull(qwen.endpoint(config.copy(baseUrl = endpoint.replace("aliyuncs.com", "aliyuncs.com.example"))))
        assertNull(qwen.endpoint(config.copy(baseUrl = "$endpoint?token=other")))
        assertNull(qwen.endpoint(config.copy(provider = PolishProvider.Custom)))
        assertNull(tencent.endpoint(config))
        val tokenHub = PolishConfig.preset(PolishProvider.Hunyuan, "test-key")
        assertEquals("https://tokenhub.tencentmaas.com/v1/chat/completions", tencent.endpoint(tokenHub).toString())
        assertNull(tencent.endpoint(tokenHub.copy(baseUrl = "https://tokenhub.tencentmaas.com.example/v1")))
    }

    @Test
    fun supportedLanguagesUseDashScopeCodes() {
        val direction = TranslationDirection("zh-Hans", "zh-Hant")
        val options = qwen.requestBody("草稿", direction).getJSONObject("translation_options")
        assertEquals("zh", options.getString("source_lang"))
        assertEquals("zh_tw", options.getString("target_lang"))
        assertFalse(TranslationLanguageProfile.QwenMt.supports(TranslationDirection("bo", "en")))
        TranslationLanguageProfile.QwenMt.languages.forEach { language ->
            assertEquals(language.tag, TranslationDirection.decode("auto:${language.tag}")?.target)
        }
    }

    @Test
    fun failedResponsesNeverPublishTranslationText() = runBlocking {
        listOf(
            Triple(200, completion("length", "partial"), TranslationEnd.Truncated),
            Triple(200, completion("stop", ""), TranslationEnd.Error),
            Triple(200, "not JSON", TranslationEnd.Error),
            Triple(401, "provider error", TranslationEnd.CloudAuthentication),
            Triple(429, "provider error", TranslationEnd.CloudRateLimited),
        ).forEach { (code, body, end) ->
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                response(chain.request(), code, body)
            }.build()
            val result = CloudTranslationClient(http).translate(qwen, config, "draft", TranslationDirection.Default)
            assertEquals(end, result.end)
            assertEquals("", result.text)
        }
    }

    @Test
    fun tokenHubUsesHyMt3LiteAndTheSelectedLanguageDirection() = runBlocking {
        val tokenHub = PolishConfig.preset(PolishProvider.Hunyuan, "translation-key")
        val source = "Keep `renderCard()` and https://example.com."
        val translated = "保留 `renderCard()` 和 https://example.com。"
        lateinit var capturedRequest: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            capturedRequest = chain.request()
            response(capturedRequest, 200, completion("stop", translated))
        }.build()
        val direction = TranslationDirection("en", "zh-Hans")
        val result = CloudTranslationClient(http).translate(tencent, tokenHub, source, direction)

        assertEquals(TranslationEnd.Complete, result.end)
        assertEquals(translated, result.text)
        assertEquals("Bearer translation-key", capturedRequest.header("Authorization"))
        assertEquals("https://tokenhub.tencentmaas.com/v1/chat/completions", capturedRequest.url.toString())
        val buffer = Buffer().also { capturedRequest.body!!.writeTo(it) }
        val body = JSONObject(buffer.readUtf8())
        assertEquals("hy-mt3-lite", body.getString("model"))
        assertFalse(body.has("translation_options"))
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        val message = messages.getJSONObject(0)
        assertEquals("user", message.getString("role"))
        assertEquals("将以下文本从英语翻译为简体中文，只输出译文，不要解释。保留格式、代码标识符、网址和数字。\n\n$source",
            message.getString("content"))
    }

    @Test
    fun bilibiliUsesThePublicEndpointAndTranslationOnly() = runBlocking {
        val provider = CloudTranslationProvider.Bilibili
        val tokenHub = PolishConfig.preset(PolishProvider.Hunyuan, "unrelated-key")
        val qwen = PolishConfig.preset(PolishProvider.Qwen, "unrelated-key")
        assertNull(provider.endpoint(tokenHub))
        assertNull(provider.endpoint(qwen))
        assertNull(CloudTranslationProvider.Qwen.endpoint(null))
        assertNull(CloudTranslationProvider.Tencent.endpoint(null))

        val source = "Please keep the draft open."
        val translated = "请保持草稿处于打开状态。"
        lateinit var capturedRequest: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            capturedRequest = chain.request()
            response(capturedRequest, 200, completion("stop", translated))
        }.build()
        val direction = TranslationDirection("en", "zh-Hans")
        val result = CloudTranslationClient(http).translate(provider, null, source, direction)

        assertEquals(TranslationEnd.Complete, result.end)
        assertEquals(translated, result.text)
        assertEquals("https://index-translate.bilibili.com/v1/chat/completions", capturedRequest.url.toString())
        assertNull(capturedRequest.header("Authorization"))
        assertEquals("Index-Translate-Client/1.0", capturedRequest.header("User-Agent"))
        val buffer = Buffer().also { capturedRequest.body!!.writeTo(it) }
        val body = JSONObject(buffer.readUtf8())
        assertEquals("Index-Translate-35B-A3B", body.getString("model"))
        assertFalse(body.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
        assertEquals(
            "将以下文本从英语翻译为简体中文，只输出译文，不要解释。保留格式、代码标识符、网址和数字。\n\n$source",
            body.getJSONArray("messages").getJSONObject(0).getString("content"),
        )
    }

    @Test
    fun azureGlobalSendsTextWithAutomaticSourceAndSubscriptionKey() = runBlocking {
        lateinit var request: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            request = chain.request()
            response(request, 200, """[{"translations":[{"text":"Keep the draft.","to":"en"}]}]""")
        }.build()
        val credentials = requireNotNull(TranslationApiCredentials.create(CloudTranslationProvider.Azure, "  test-key  "))
        val result = CloudTranslationClient(http).translate(
            CloudTranslationProvider.Azure, null, "保留草稿。", TranslationDirection.Default, credentials,
        )
        assertEquals(TranslationResult(TranslationEnd.Complete, "Keep the draft."), result)
        assertEquals("https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=en", request.url.toString())
        assertEquals("test-key", request.header("Ocp-Apim-Subscription-Key"))
        assertNull(request.header("Ocp-Apim-Subscription-Region"))
        assertNull(request.header("Authorization"))
        val body = JSONArray(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals(1, body.length())
        assertEquals("保留草稿。", body.getJSONObject(0).getString("text"))
        assertEquals(1, body.getJSONObject(0).length())
    }

    @Test
    fun azureRegionalSendsRegionAndMappedLanguageCodes() = runBlocking {
        lateinit var request: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            request = chain.request()
            response(request, 200, """[{"translations":[{"text":"Kamusta","to":"fil"}]}]""")
        }.build()
        val credentials = requireNotNull(TranslationApiCredentials.create(CloudTranslationProvider.Azure, "test-key", " EastUS "))
        val result = CloudTranslationClient(http).translate(
            CloudTranslationProvider.Azure, null, "Здраво", TranslationDirection("sr", "tl"), credentials,
        )
        assertEquals(TranslationResult(TranslationEnd.Complete, "Kamusta"), result)
        assertEquals("eastus", request.header("Ocp-Apim-Subscription-Region"))
        assertEquals("sr-Cyrl", request.url.queryParameter("from"))
        assertEquals("fil", request.url.queryParameter("to"))
    }

    @Test
    fun azureRejectsMissingCredentialsAndNeverPublishesErrorResponses() = runBlocking {
        val azure = CloudTranslationProvider.Azure
        val http = OkHttpClient.Builder().addInterceptor { chain -> response(chain.request(), 500, "") }.build()
        val client = CloudTranslationClient(http)
        val credentials = requireNotNull(TranslationApiCredentials.create(azure, "test-key"))
        assertNull(TranslationApiCredentials.create(azure, "test-key", "East US"))
        assertEquals(TranslationEnd.CloudNotConfigured, client.translate(azure, config, "draft", TranslationDirection.Default).end)
        assertEquals(TranslationEnd.CloudInputTooLong,
            client.translate(azure, null, "a".repeat(50_001), TranslationDirection.Default, credentials).end)

        listOf(
            Triple(403, """{"error":{"code":403001}}""", TranslationEnd.CloudQuotaExceeded),
            Triple(403, "non-JSON error", TranslationEnd.CloudAuthentication),
            Triple(400, """{"error":{"code":400077}}""", TranslationEnd.CloudInputTooLong),
            Triple(429, "", TranslationEnd.CloudRateLimited),
            Triple(200, """[{"translations":[{"text":"wrong target","to":"fr"}]}]""", TranslationEnd.Error),
        ).forEach { (code, body, end) ->
            val mock = OkHttpClient.Builder().addInterceptor { chain ->
                response(chain.request(), code, body)
            }.build()
            assertEquals(TranslationResult(end), CloudTranslationClient(mock).translate(
                azure, null, "draft", TranslationDirection.Default, credentials,
            ))
        }
    }

    @Test
    fun googleUsesPlainTextAndKeepsTheKeyOutOfTheUrl() = runBlocking {
        val google = CloudTranslationProvider.Google
        val credentials = requireNotNull(TranslationApiCredentials.create(google, "test-key"))
        val source = "Keep <Tag> and A & B\non two lines."
        val translated = "保留 <Tag> 和 A & B\n分成两行。"
        lateinit var request: Request
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            request = chain.request()
            response(request, 200, """{"data":{"translations":[{"translatedText":${JSONObject.quote(translated)}}]}}""")
        }.build()
        val client = CloudTranslationClient(http)

        val result = client.translate(google, null, source, TranslationDirection("en", "zh-Hans"), credentials)
        assertEquals(TranslationResult(TranslationEnd.Complete, translated), result)
        assertEquals("https://translation.googleapis.com/language/translate/v2", request.url.toString())
        assertEquals("test-key", request.header("X-Goog-Api-Key"))
        assertNull(request.header("Authorization"))
        assertNull(request.header("Ocp-Apim-Subscription-Key"))
        val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("text", body.getString("format"))
        assertEquals("en", body.getString("source"))
        assertEquals("zh-CN", body.getString("target"))
        assertEquals(source, body.getJSONArray("q").getString(0))

        client.translate(google, null, source, TranslationDirection("auto", "zh-Hant"), credentials)
        val automatic = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertFalse(automatic.has("source"))
        assertEquals("zh-TW", automatic.getString("target"))
    }

    @Test
    fun googleRejectsOtherProvidersKeysAndOversizedUtf8Requests() = runBlocking {
        val google = CloudTranslationProvider.Google
        val googleKey = requireNotNull(TranslationApiCredentials.create(google, "google-key"))
        val azureKey = requireNotNull(TranslationApiCredentials.create(CloudTranslationProvider.Azure, "azure-key"))
        val http = OkHttpClient.Builder().addInterceptor { chain -> response(chain.request(), 500, "") }.build()
        val client = CloudTranslationClient(http)
        assertNull(google.identity(null, azureKey))
        assertEquals(TranslationEnd.CloudNotConfigured,
            client.translate(google, null, "draft", TranslationDirection.Default, azureKey).end)
        assertEquals(TranslationEnd.CloudInputTooLong,
            client.translate(google, null, "汉".repeat(34_000), TranslationDirection.Default, googleKey).end)
    }

    @Test
    fun googleDistinguishesConfigurationAndQuotaFailures() = runBlocking {
        val google = CloudTranslationProvider.Google
        val key = requireNotNull(TranslationApiCredentials.create(google, "test-key"))
        listOf(
            Triple(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}""", TranslationEnd.CloudGoogleConfiguration),
            Triple(403, """{"error":{"details":[{"reason":"SERVICE_DISABLED"}]}}""", TranslationEnd.CloudGoogleConfiguration),
            Triple(403, """{"error":{"errors":[{"reason":"dailyLimitExceeded"}]}}""", TranslationEnd.CloudRateLimited),
            Triple(429, "", TranslationEnd.CloudRateLimited),
            Triple(200, """{"data":{"translations":[{"translatedText":""}]}}""", TranslationEnd.Error),
        ).forEach { (code, body, end) ->
            val http = OkHttpClient.Builder().addInterceptor { chain -> response(chain.request(), code, body) }.build()
            assertEquals(TranslationResult(end),
                CloudTranslationClient(http).translate(google, null, "draft", TranslationDirection.Default, key))
        }
    }

    private fun completion(finish: String, text: String): String =
        """{"choices":[{"finish_reason":"$finish","message":{"content":${JSONObject.quote(text)}}}]}"""

    private fun response(request: Request, code: Int, body: String) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Test response")
        .body(body.toResponseBody())
        .build()
}
