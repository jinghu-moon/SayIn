package seeyuer.sayin.config

import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import seeyuer.sayin.asr.CloudCredentials
import seeyuer.sayin.asr.DeepSeekCredentials
import seeyuer.sayin.asr.DeepSeekRecognition
import seeyuer.sayin.asr.DoubaoAuth
import seeyuer.sayin.asr.DoubaoCredentials
import seeyuer.sayin.asr.QwenCredentials
import seeyuer.sayin.asr.TencentCredentials
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.translation.TranslationApiCredentials

@Serializable
internal sealed interface AuthScope {
    val endpoint: String

    @Serializable @SerialName("doubao-asr")
    data class Doubao(val auth: DoubaoAuth, val appId: String) : AuthScope {
        override val endpoint get() = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async"

        init {
            require(when (auth) {
                DoubaoAuth.AppKey -> appId.isEmpty()
                DoubaoAuth.AppIdToken -> appId.validKey(4096)
            })
        }
    }

    @Serializable @SerialName("qwen-asr")
    data class QwenAsr(val workspace: String) : AuthScope {
        override val endpoint get() = "wss://$workspace.cn-beijing.maas.aliyuncs.com/api-ws/v1/inference"
        init { require(Regex("ws-[a-z0-9]{1,60}").matches(workspace)) }
    }

    @Serializable @SerialName("tencent-asr")
    data class TencentAsr(val appId: String) : AuthScope {
        override val endpoint get() = "wss://asr.cloud.tencent.com/asr/v2/$appId"
        init { require(appId.length in 1..20 && appId.all { it in '0'..'9' } && appId.any { it != '0' }) }
    }

    @Serializable @SerialName("deepseek-asr")
    data object DeepSeekAsr : AuthScope {
        override val endpoint get() = DeepSeekRecognition.ENDPOINT
    }

    @Serializable @SerialName("azure-translate")
    data class Azure(val region: String) : AuthScope {
        override val endpoint get() = "https://api.cognitive.microsofttranslator.com/translate"
        init { require(region.isEmpty() || Regex("[a-z][a-z0-9]{0,63}").matches(region)) }
    }

    @Serializable @SerialName("google-translate")
    data object Google : AuthScope {
        override val endpoint get() = "https://translation.googleapis.com/language/translate/v2"
    }

    @Serializable @SerialName("polish")
    data class Polish(
        val provider: PolishProvider,
        val protocol: PolishProtocol,
        val auth: PolishAuth,
        val baseUrl: String,
    ) : AuthScope {
        override val endpoint get() = polishRequestUrl(baseUrl, protocol)
        init { require(baseUrl == canonicalPolishUrl(baseUrl)) }
    }
}

internal val AuthScope.allowsDeepSeekAsr: Boolean get() = this == AuthScope.DeepSeekAsr ||
    (this is AuthScope.Polish && provider == PolishProvider.DeepSeek && protocol == PolishProtocol.Chat &&
        auth == PolishAuth.Bearer && endpoint in setOf(
            "https://api.deepseek.com/chat/completions", "https://api.deepseek.com/v1/chat/completions",
        ))

@Serializable
internal sealed interface ServiceSecret {
    @Serializable @SerialName("key")
    data class Key(val value: String) : ServiceSecret {
        override fun toString() = "ServiceSecret.Key"
    }

    @Serializable @SerialName("tencent-signature")
    data class Tencent(val id: String, val secret: String) : ServiceSecret {
        override fun toString() = "ServiceSecret.Tencent"
    }
}

@Serializable
internal data class ServiceAccount(
    val id: String,
    val name: String,
    val scope: AuthScope,
    val secret: ServiceSecret?,
) {
    override fun toString() = "ServiceAccount(id=$id)"

    fun forEditedScope(previous: ServiceAccount?): ServiceAccount {
        if (previous == null || previous.scope == scope) return this
        val reused = when (val proposed = secret) {
            is ServiceSecret.Key -> proposed == previous.secret
            is ServiceSecret.Tencent -> proposed.secret == (previous.secret as? ServiceSecret.Tencent)?.secret
            null -> false
        }
        return if (reused) copy(secret = null) else this
    }

    fun validate() {
        val uuid = UUID.fromString(id)
        require(uuid.toString() == id && uuid.version() == 4 && uuid.variant() == 2)
        require(name.length <= 120 && name.none(Char::isISOControl))
        if (secret == null) return
        when (scope) {
            is AuthScope.Doubao, is AuthScope.QwenAsr, is AuthScope.TencentAsr, AuthScope.DeepSeekAsr -> requireNotNull(asrCredentials())
            is AuthScope.Azure, AuthScope.Google -> requireNotNull(translationCredentials())
            is AuthScope.Polish -> require((secret as? ServiceSecret.Key)?.value?.validKey(8192) == true)
        }
    }

    fun asrCredentials(): CloudCredentials? {
        val key = (secret as? ServiceSecret.Key)?.value
        return when (scope) {
            is AuthScope.Doubao -> key?.let {
                if (scope.auth == DoubaoAuth.AppKey) DoubaoCredentials(scope.auth, key, "", "")
                else DoubaoCredentials(scope.auth, "", scope.appId, key)
            }
            is AuthScope.QwenAsr -> key?.let { QwenCredentials(it, scope.workspace) }
            is AuthScope.TencentAsr -> (secret as? ServiceSecret.Tencent)?.let { TencentCredentials(scope.appId, it.id, it.secret) }
            AuthScope.DeepSeekAsr -> key?.let(::DeepSeekCredentials)
            is AuthScope.Polish -> if (scope.allowsDeepSeekAsr) key?.let { DeepSeekCredentials.fromSharedKey(it) } else null
            else -> null
        }
    }

    fun translationCredentials(): TranslationApiCredentials? {
        val key = (secret as? ServiceSecret.Key)?.value ?: return null
        return when (scope) {
            is AuthScope.Azure -> TranslationApiCredentials.create(CloudTranslationProvider.Azure, key, scope.region)
            AuthScope.Google -> TranslationApiCredentials.create(CloudTranslationProvider.Google, key)
            else -> null
        }
    }

    fun polishConfig(profile: PolishProfile, eligibilityOnly: Boolean = false): PolishConfig? {
        val authorization = scope as? AuthScope.Polish ?: return null
        // These projections are consumed by the existing request settings and editors.
        val key = (secret as? ServiceSecret.Key)?.value ?: if (eligibilityOnly) "_" else ""
        return PolishConfig(
            authorization.provider, authorization.protocol, authorization.baseUrl, profile.model,
            key, authorization.auth, profile.apiVersion, profile.maxTokensField, profile.thinking,
            id, name, profile.revision,
        )
    }

    companion object {
        fun from(credentials: CloudCredentials, id: String = UUID.randomUUID().toString()): ServiceAccount =
            when (credentials) {
                is DoubaoCredentials -> ServiceAccount(id, "", AuthScope.Doubao(credentials.auth, credentials.appId),
                    ServiceSecret.Key(if (credentials.auth == DoubaoAuth.AppKey) credentials.appKey else credentials.accessToken))
                is QwenCredentials -> ServiceAccount(id, "", AuthScope.QwenAsr(credentials.workspaceId), ServiceSecret.Key(credentials.apiKey))
                is TencentCredentials -> ServiceAccount(id, "", AuthScope.TencentAsr(credentials.appId),
                    ServiceSecret.Tencent(credentials.secretId, credentials.secretKey))
                is DeepSeekCredentials -> ServiceAccount(id, "", AuthScope.DeepSeekAsr, ServiceSecret.Key(credentials.apiKey))
            }

        fun from(credentials: TranslationApiCredentials, id: String = UUID.randomUUID().toString()): ServiceAccount {
            val scope = if (credentials.provider == CloudTranslationProvider.Azure) AuthScope.Azure(credentials.region) else AuthScope.Google
            return ServiceAccount(id, "", scope, ServiceSecret.Key(credentials.key))
        }
    }
}

internal fun canonicalPolishUrl(raw: String, allowLoopbackHttp: Boolean = false): String? {
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (!url.isHttps && !(allowLoopbackHttp && url.host in setOf("127.0.0.1", "localhost", "::1"))) return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    return url.toString().trimEnd('/').takeIf { it.length <= 300 }
}

internal fun polishRequestUrl(base: String, protocol: PolishProtocol): String {
    val suffix = if (protocol == PolishProtocol.Chat) "/chat/completions" else "/messages"
    return if (base.endsWith(suffix)) base else base + suffix
}

private fun String.validKey(limit: Int) = length in 1..limit && all { it in '!'..'~' }
