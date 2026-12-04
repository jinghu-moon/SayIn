package seeyuer.sayin.polish

import kotlinx.serialization.Serializable

import java.security.MessageDigest
import java.util.UUID
import seeyuer.sayin.config.canonicalPolishUrl

@Serializable
internal enum class PolishProtocol { Chat, Messages }
@Serializable
internal enum class PolishAuth { Bearer, XApiKey }
@Serializable
internal enum class PolishMaxTokensField { MaxTokens, MaxCompletionTokens }
@Serializable
internal enum class PolishThinking { None, DisabledLow }
@Serializable
internal enum class PolishProvider(
    val id: String,
    val catalogEndpoints: Map<String, String> = emptyMap(),
    val domesticCatalogs: Set<String> = emptySet(),
    val requestStreamUsage: Boolean = false,
) {
    DeepSeek("deepseek", mapOf("https://api.deepseek.com" to "deepseek",
        "https://api.deepseek.com/v1" to "deepseek"), setOf("deepseek"), true),
    Qwen("qwen", mapOf("https://dashscope.aliyuncs.com/compatible-mode/v1" to "alibaba-cn",
        "https://dashscope-intl.aliyuncs.com/compatible-mode/v1" to "alibaba"), setOf("alibaba-cn"), true),
    OpenAi("openai", mapOf("https://api.openai.com/v1" to "openai"), requestStreamUsage = true),
    Anthropic("anthropic", mapOf("https://api.anthropic.com/v1" to "anthropic")),
    Meta("meta", mapOf("https://api.meta.ai/v1" to "meta"), requestStreamUsage = true),
    Sub2Api("sub2api"),
    NewApi("newapi"),
    Mistral("mistral", mapOf("https://api.mistral.ai/v1" to "mistral",
        "https://api.mistral.ai/openai/v1" to "mistral")),
    Gemini("gemini", mapOf("https://generativelanguage.googleapis.com/v1beta/openai" to "google")),
    Kimi("kimi", mapOf("https://api.moonshot.cn/v1" to "moonshotai-cn",
        "https://api.moonshot.ai/v1" to "moonshotai"), setOf("moonshotai-cn"), true),
    Hunyuan("hunyuan", mapOf("https://tokenhub.tencentmaas.com/v1" to "tencent-tokenhub",
        "https://tokenhub.tencentmaas.cn/v1" to "tencent-tokenhub"), setOf("tencent-tokenhub"), true),
    Doubao("doubao", mapOf("https://ark.cn-beijing.volces.com/api/v3" to "volcengine"),
        setOf("volcengine"), true),
    Zai("zai", mapOf("https://open.bigmodel.cn/api/paas/v4" to "zhipuai",
        "https://api.z.ai/api/paas/v4" to "zai"), setOf("zhipuai")),
    Custom("custom");

    val usesGateway: Boolean get() = this == Sub2Api || this == NewApi || this == Custom

    companion object {
        fun from(value: String) = entries.firstOrNull { it.id == value } ?: Custom
    }
}

internal data class PolishConfig(
    val provider: PolishProvider,
    val protocol: PolishProtocol,
    val baseUrl: String,
    val model: String,
    val key: String,
    val auth: PolishAuth,
    val apiVersion: String,
    val maxTokensField: PolishMaxTokensField,
    val thinking: PolishThinking,
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val revision: Long = 1L,
) {
    override fun toString() = "PolishConfig(id=$id, provider=$provider)"
    val normalizedBaseUrl: String get() = baseUrl.trim().trimEnd('/')
    val officialCatalogProvider: String? get() {
        val expected = if (provider == PolishProvider.Anthropic) PolishProtocol.Messages else PolishProtocol.Chat
        if (protocol != expected) return null
        val path = if (protocol == PolishProtocol.Messages) "/messages" else "/chat/completions"
        return provider.catalogEndpoints[normalizedBaseUrl.removeSuffix(path)]
    }
    val preferredCurrency: String get() = if (officialCatalogProvider in provider.domesticCatalogs) "CNY" else "USD"

    val fingerprint: String get() = sha256(
        listOf(id, provider.id, protocol.name, normalizedBaseUrl, model.trim(), auth.name,
            apiVersion, maxTokensField.name, thinking.name).joinToString("\u0000")
    )
    fun withKey(value: String) = copy(key = value.trim())
    fun validate(allowLoopbackHttp: Boolean = false): String? = when {
        canonicalPolishUrl(baseUrl, allowLoopbackHttp) == null -> "Base URL 必须是有效的 HTTPS 地址"
        model.isBlank() || model.length > 120 -> "模型名无效"
        key.isBlank() || key.length > 8192 -> "API Key 为空或过长"
        protocol == PolishProtocol.Messages && apiVersion.isBlank() -> "Messages 需要 API 版本"
        else -> null
    }

    companion object {
        private fun chatPreset(provider: PolishProvider, model: String): PolishConfig =
            PolishConfig(provider, PolishProtocol.Chat, provider.catalogEndpoints.keys.firstOrNull().orEmpty(),
                model, "", PolishAuth.Bearer, "", PolishMaxTokensField.MaxTokens, PolishThinking.None)

        val presets: List<PolishConfig> = listOf(
            PolishConfig(PolishProvider.DeepSeek, PolishProtocol.Chat, "https://api.deepseek.com",
                "deepseek-flash", "", PolishAuth.Bearer, "", PolishMaxTokensField.MaxTokens, PolishThinking.None),
            PolishConfig(PolishProvider.Qwen, PolishProtocol.Chat,
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen3.8-flash", "",
                PolishAuth.Bearer, "", PolishMaxTokensField.MaxTokens, PolishThinking.None),
            PolishConfig(PolishProvider.OpenAi, PolishProtocol.Chat, "https://api.openai.com/v1",
                "gpt-6-luna", "", PolishAuth.Bearer, "", PolishMaxTokensField.MaxCompletionTokens, PolishThinking.None),
            PolishConfig(PolishProvider.Anthropic, PolishProtocol.Messages, "https://api.anthropic.com/v1",
                "claude-haiku-5-5", "", PolishAuth.XApiKey, "2026-10-21",
                PolishMaxTokensField.MaxTokens, PolishThinking.DisabledLow),
            chatPreset(PolishProvider.Meta, "muse-spark-1.3"),
            chatPreset(PolishProvider.Sub2Api, ""),
            chatPreset(PolishProvider.NewApi, ""),
            chatPreset(PolishProvider.Mistral, "mistral-small-latest"),
            chatPreset(PolishProvider.Gemini, "gemini-3.1-flash-lite"),
            chatPreset(PolishProvider.Kimi, "kimi-k3.1-pro"),
            chatPreset(PolishProvider.Hunyuan, "hy4-flash"),
            chatPreset(PolishProvider.Doubao, "doubao-seed-2-0-lite-260428"),
            chatPreset(PolishProvider.Zai, "glm-5.3-flash"),
        )

        fun preset(provider: PolishProvider, key: String = ""): PolishConfig =
            presets.firstOrNull { it.provider == provider }?.copy(key = key)
                ?: PolishConfig(provider, PolishProtocol.Chat, "", "", key, PolishAuth.Bearer, "",
                    PolishMaxTokensField.MaxTokens, PolishThinking.None)

        fun custom(protocol: PolishProtocol = PolishProtocol.Chat): PolishConfig =
            PolishConfig(PolishProvider.Custom, protocol, "", "", "",
                if (protocol == PolishProtocol.Messages) PolishAuth.XApiKey else PolishAuth.Bearer,
                if (protocol == PolishProtocol.Messages) "2023-06-01" else "",
                PolishMaxTokensField.MaxTokens, PolishThinking.None)


    }
}

internal sealed interface PolishConfigState {
    data object Missing : PolishConfigState
    data object Corrupt : PolishConfigState
    data object Unauthorized : PolishConfigState
    data class Ready(val config: PolishConfig) : PolishConfigState
}

internal fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
