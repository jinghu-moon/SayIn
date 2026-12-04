package seeyuer.sayin.translation

import kotlinx.serialization.Serializable

import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import seeyuer.sayin.data.SPEAKING_DRAFT_MAX_LENGTH
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishClient
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.sha256

internal class CloudTranslationClient(private val http: OkHttpClient = PolishClient.defaultClient()) {
    suspend fun translate(
        provider: CloudTranslationProvider,
        config: PolishConfig?,
        text: String,
        direction: TranslationDirection,
        credentials: TranslationApiCredentials? = null,
    ): TranslationResult {
        if (!provider.languages.supports(direction)) return TranslationResult(TranslationEnd.Error)
        val limit = if (provider == CloudTranslationProvider.Azure) azureMaxCharacters else SPEAKING_DRAFT_MAX_LENGTH
        if (text.length > limit) return TranslationResult(TranslationEnd.CloudInputTooLong)
        val request = if (provider.usesDedicatedKey) {
            if (credentials?.provider != provider) return TranslationResult(TranslationEnd.CloudNotConfigured)
            when (provider) {
                CloudTranslationProvider.Azure -> azureRequest(credentials, text, direction)
                CloudTranslationProvider.Google -> googleRequest(credentials, text, direction)
                else -> error("Provider does not use a dedicated translation API")
            }
        } else {
            val endpoint = provider.endpoint(config) ?: return TranslationResult(TranslationEnd.CloudNotConfigured)
            Request.Builder()
                .url(endpoint)
                .post(provider.requestBody(text, direction).toString().toRequestBody(jsonMediaType))
                .apply {
                    if (config != null) header("Authorization", "Bearer ${config.key}")
                    if (provider == CloudTranslationProvider.Bilibili) header("User-Agent", "Index-Translate-Client/1.0")
                }
                .build()
        }
        if (provider == CloudTranslationProvider.Google && checkNotNull(request.body).contentLength() > googleMaxRequestBytes) {
            return TranslationResult(TranslationEnd.CloudInputTooLong)
        }
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(TranslationResult(networkEnd(e)))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { parseResponse(it, provider, direction) }
                    } catch (e: IOException) {
                        TranslationResult(networkEnd(e))
                    } catch (_: JSONException) {
                        TranslationResult(TranslationEnd.Error)
                    }
                    continuation.resume(result)
                }
            })
        }
    }

    private fun azureRequest(
        credentials: TranslationApiCredentials,
        text: String,
        direction: TranslationDirection,
    ): Request {
        val endpoint = azureEndpoint.newBuilder()
            .addQueryParameter("to", azureLanguageCode(direction.target))
            .apply {
                if (direction.source != TranslationDirection.AUTOMATIC_SOURCE) {
                    addQueryParameter("from", azureLanguageCode(direction.source))
                }
            }
            .build()
        val body = JSONArray().put(JSONObject().put("text", text))
        return Request.Builder()
            .url(endpoint)
            .header("Ocp-Apim-Subscription-Key", credentials.key)
            .apply {
                if (credentials.region.isNotEmpty()) header("Ocp-Apim-Subscription-Region", credentials.region)
            }
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()
    }

    private fun googleRequest(
        credentials: TranslationApiCredentials,
        text: String,
        direction: TranslationDirection,
    ): Request {
        val body = JSONObject()
            .put("q", JSONArray().put(text))
            .put("target", googleLanguageCode(direction.target))
            .put("format", "text")
            .apply {
                if (direction.source != TranslationDirection.AUTOMATIC_SOURCE) {
                    put("source", googleLanguageCode(direction.source))
                }
            }
        return Request.Builder()
            .url(googleEndpoint)
            .header("X-Goog-Api-Key", credentials.key)
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()
    }

    private fun parseResponse(
        response: Response,
        provider: CloudTranslationProvider,
        direction: TranslationDirection,
    ): TranslationResult {
        val azure = provider == CloudTranslationProvider.Azure
        if (!response.isSuccessful) {
            if (provider == CloudTranslationProvider.Google && (response.code == 400 || response.code == 403)) {
                googleFailure(errorDetails(response), response.code)?.let { return TranslationResult(it) }
            }
            return TranslationResult(when (response.code) {
                401 -> if (provider.requiresCredentials) TranslationEnd.CloudAuthentication else TranslationEnd.CloudService
                403 -> when {
                    azure && errorDetails(response)?.optInt("code") == 403001 -> TranslationEnd.CloudQuotaExceeded
                    provider.requiresCredentials -> TranslationEnd.CloudAuthentication
                    else -> TranslationEnd.CloudService
                }
                400 -> if (azure && errorDetails(response)?.optInt("code") == 400077) {
                    TranslationEnd.CloudInputTooLong
                } else TranslationEnd.CloudService
                408, 504 -> TranslationEnd.Timeout
                413 -> TranslationEnd.CloudInputTooLong
                429 -> TranslationEnd.CloudRateLimited
                else -> TranslationEnd.CloudService
            })
        }
        val source = response.body.source()
        if (source.request(maxResponseBytes + 1)) return TranslationResult(TranslationEnd.Truncated)
        val body = source.readUtf8()
        if (azure) {
            val translations = JSONArray(body).getJSONObject(0).getJSONArray("translations")
            val translation = translations.getJSONObject(0)
            if (!translation.getString("to").equals(azureLanguageCode(direction.target), ignoreCase = true)) {
                return TranslationResult(TranslationEnd.Error)
            }
            return completed(translation.opt("text") as? String)
        }
        val json = JSONObject(body)
        if (provider == CloudTranslationProvider.Google) {
            val translation = json.getJSONObject("data").getJSONArray("translations").getJSONObject(0)
            return completed(translation.opt("translatedText") as? String)
        }
        val choice = json.getJSONArray("choices").getJSONObject(0)
        return when (choice.getString("finish_reason")) {
            "length" -> TranslationResult(TranslationEnd.Truncated)
            "stop" -> completed(choice.getJSONObject("message").opt("content") as? String)
            else -> TranslationResult(TranslationEnd.Error)
        }
    }

    private fun errorDetails(response: Response): JSONObject? {
        val source = response.body.source()
        if (source.request(maxErrorBytes + 1)) return null
        return try {
            JSONObject(source.readUtf8()).optJSONObject("error")
        } catch (_: JSONException) {
            null
        }
    }

    private fun googleFailure(error: JSONObject?, status: Int): TranslationEnd? {
        if (error == null) return null
        for (field in listOf("details", "errors")) {
            val entries = error.optJSONArray(field) ?: continue
            for (index in 0 until entries.length()) {
                when (entries.optJSONObject(index)?.optString("reason")) {
                    "API_KEY_INVALID", "API_KEY_SERVICE_BLOCKED", "API_KEY_ANDROID_APP_BLOCKED",
                    "API_KEY_HTTP_REFERRER_BLOCKED", "API_KEY_IP_ADDRESS_BLOCKED",
                    "SERVICE_DISABLED", "BILLING_DISABLED", "accessNotConfigured", "billingNotEnabled" ->
                        return TranslationEnd.CloudGoogleConfiguration
                    "RATE_LIMIT_EXCEEDED", "rateLimitExceeded", "userRateLimitExceeded",
                    "dailyLimitExceeded", "quotaExceeded", "QUOTA_EXCEEDED" ->
                        return TranslationEnd.CloudRateLimited
                }
            }
        }
        return if (status == 403 && error.optString("message") in setOf("Daily Limit Exceeded", "User Rate Limit Exceeded")) {
            TranslationEnd.CloudRateLimited
        } else null
    }

    private fun completed(text: String?) = when {
        text.isNullOrBlank() -> TranslationResult(TranslationEnd.Error)
        text.length > SPEAKING_DRAFT_MAX_LENGTH -> TranslationResult(TranslationEnd.Truncated)
        else -> TranslationResult(TranslationEnd.Complete, text)
    }

    private fun azureLanguageCode(tag: String) = when (tag) {
        "ckb" -> "ku"
        "kk-Cyrl" -> "kk"
        "sr" -> "sr-Cyrl"
        "tl" -> "fil"
        else -> tag
    }

    private fun googleLanguageCode(tag: String) = when (tag) {
        "kk-Cyrl" -> "kk"
        "mn-Cyrl" -> "mn"
        "nb" -> "no"
        "zh-Hans" -> "zh-CN"
        "zh-Hant" -> "zh-TW"
        else -> tag
    }

    private fun networkEnd(e: IOException) =
        if (e is InterruptedIOException) TranslationEnd.Timeout else TranslationEnd.CloudNetwork

    private companion object {
        private const val maxResponseBytes = 512L * 1024
        private const val maxErrorBytes = 16L * 1024
        private const val azureMaxCharacters = 50_000
        private const val googleMaxRequestBytes = 100_000L
        private val azureEndpoint = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0".toHttpUrl()
        private val googleEndpoint = "https://translation.googleapis.com/language/translate/v2".toHttpUrl()
        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable
internal enum class CloudTranslationProvider(
    val credentialProvider: PolishProvider?,
    val model: String,
    val languages: TranslationLanguageProfile,
    private val basePath: String,
    private val officialHosts: Set<String>,
) {
    Qwen(PolishProvider.Qwen, "qwen-mt-flash", TranslationLanguageProfile.QwenMt, "/compatible-mode/v1",
        setOf("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com")),
    Tencent(PolishProvider.Hunyuan, "hy-mt3-lite", TranslationLanguageProfile.HyMt3, "/v1",
        setOf("tokenhub.tencentmaas.com", "tokenhub.tencentmaas.cn",
            "tokenhub-intl.tencentmaas.com", "tokenhub-intl.tencentcloudmaas.com")),
    Bilibili(null, "Index-Translate-35B-A3B", TranslationLanguageProfile.Index, "/v1",
        setOf("index-translate.bilibili.com")),
    Azure(null, "Microsoft Translator", TranslationLanguageProfile.Azure, "", emptySet()),
    Google(null, "Google Cloud Translation", TranslationLanguageProfile.Google, "", emptySet());

    val requiresCredentials get() = this != Bilibili
    val usesDedicatedKey get() = requiresCredentials && credentialProvider == null

    fun endpoint(config: PolishConfig?): HttpUrl? {
        if (config == null) {
            return if (this == Bilibili) "https://${officialHosts.single()}$basePath/chat/completions".toHttpUrl() else null
        }
        if (credentialProvider == null) return null
        if (config.provider != credentialProvider || config.protocol != PolishProtocol.Chat ||
            config.auth != PolishAuth.Bearer || config.key.isBlank() || config.key.any { it !in '!'..'~' }) return null
        val url = config.normalizedBaseUrl.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null) return null
        if (url.host !in officialHosts && !(this == Qwen && qwenWorkspaceHost.matches(url.host))) return null
        return when (url.encodedPath) {
            basePath -> url.newBuilder().addPathSegments("chat/completions").build()
            "$basePath/chat/completions" -> url
            else -> null
        }
    }

    fun identity(config: PolishConfig?, credentials: TranslationApiCredentials?): String? {
        if (usesDedicatedKey) return credentials?.takeIf { it.provider == this }?.let { sha256("$name:${it.revision}") }
        return endpoint(config)?.let { url ->
            sha256(if (config == null) "$model:$url" else "$model:$url:${config.id}:${config.revision}")
        }
    }

    internal fun requestBody(text: String, direction: TranslationDirection): JSONObject {
        val content = when (this) {
            Qwen -> text
            Tencent, Bilibili -> {
                val target = requireNotNull(languages.language(direction.target)).chinese
                val source = languages.language(direction.source)?.chinese
                val route = if (source == null) "翻译为${target}" else "从${source}翻译为${target}"
                "将以下文本${route}，只输出译文，不要解释。保留格式、代码标识符、网址和数字。\n\n$text"
            }
            Azure, Google -> error("Provider does not use chat completions")
        }
        return JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .apply {
                when (this@CloudTranslationProvider) {
                    Qwen -> put("translation_options", JSONObject()
                        .put("source_lang", dashScopeCode(direction.source))
                        .put("target_lang", dashScopeCode(direction.target)))
                    Bilibili -> {
                        put("temperature", 0)
                        put("max_tokens", 4096)
                        put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
                    }
                    Tencent -> Unit
                    Azure, Google -> error("Provider does not use chat completions")
                }
            }
    }

    private fun dashScopeCode(tag: String) = when (tag) {
        "zh-Hans" -> "zh"
        "zh-Hant" -> "zh_tw"
        else -> tag
    }

    companion object {
        private val qwenWorkspaceHost = Regex("""[a-z0-9][a-z0-9-]*\.(cn-beijing|ap-southeast-1)\.maas\.aliyuncs\.com""")
    }
}
