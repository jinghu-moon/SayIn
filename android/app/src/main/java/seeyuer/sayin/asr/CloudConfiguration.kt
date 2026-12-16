package seeyuer.sayin.asr

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

@Serializable
internal enum class DoubaoAuth { AppKey, AppIdToken }

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal enum class CloudProvider {
    Doubao,
    Qwen,
    // An existing selection used the same Tencent account. Persist only the Hunyuan option.
    @JsonNames("TencentGeneral") Tencent,
    DeepSeek,
}

internal sealed interface CloudCredentials {
    val provider: CloudProvider
}

/** Deliberately not a data class: credentials must never appear in generated diagnostics. */
internal class DoubaoCredentials(
    val auth: DoubaoAuth,
    val appKey: String,
    val appId: String,
    val accessToken: String,
) : CloudCredentials {
    override val provider = CloudProvider.Doubao
    init {
        require(when (auth) {
            DoubaoAuth.AppKey -> credential(appKey) && appId.isEmpty() && accessToken.isEmpty()
            DoubaoAuth.AppIdToken -> credential(appId) && credential(accessToken) && appKey.isEmpty()
        })
    }
}

internal class QwenCredentials(val apiKey: String, val workspaceId: String) : CloudCredentials {
    override val provider = CloudProvider.Qwen
    init {
        require(credential(apiKey))
        require(Regex("ws-[a-z0-9]{1,60}").matches(workspaceId))
    }
}

internal class DeepSeekCredentials(val apiKey: String) : CloudCredentials {
    override val provider = CloudProvider.DeepSeek
    init { require(credential(apiKey)) }

    companion object {
        fun fromSharedKey(apiKey: String) = if (credential(apiKey)) DeepSeekCredentials(apiKey) else null
    }
}

private fun credential(value: String) = value.isNotEmpty() && value.length <= 4096 && value.all { it.code in 33..126 }

internal class TencentCredentials(val appId: String, val secretId: String, val secretKey: String) : CloudCredentials {
    override val provider = CloudProvider.Tencent
    init {
        require(appId.length in 1..20 && appId.all { it in '0'..'9' } && appId.any { it != '0' })
        require(secretId.length <= 128 && secretId.isNotEmpty() && secretId.all {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9'
        })
        require(secretKey.length <= 128 && credential(secretKey))
    }
}

internal class CloudConfiguration(
    val credentials: CloudCredentials,
    hotwords: List<String>,
) {
    val provider: CloudProvider get() = credentials.provider
    val hotwords = hotwords.toList()
    init { validateHotwords(this.hotwords) }
}

internal data class CloudProfiles(
    val selected: CloudProvider = CloudProvider.Doubao,
    val doubao: DoubaoCredentials? = null,
    val qwen: QwenCredentials? = null,
    val tencent: TencentCredentials? = null,
    val hotwords: List<String> = emptyList(),
    val deepSeek: DeepSeekCredentials? = null,
    val deepSeekUsesPolishKey: Boolean = false,
) {
    init { validateHotwords(hotwords) }
    val credentials: CloudCredentials? get() = credentialsFor(selected)

    fun credentialsFor(provider: CloudProvider): CloudCredentials? = when (provider) {
        CloudProvider.Doubao -> doubao
        CloudProvider.Qwen -> qwen
        CloudProvider.Tencent -> tencent
        CloudProvider.DeepSeek -> deepSeek
    }
}

private fun validateHotwords(words: List<String>) {
    require(words.size <= 20 && words.sumOf(String::length) <= 80)
    require(words.all { it.isNotBlank() && it.length <= 40 && it.none(Char::isISOControl) })
    require(words.distinct().size == words.size)
}

internal fun parseHotwords(text: String): List<String> {
    require(text.length <= 4096)
    return text.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList().also(::validateHotwords)
}

internal enum class CloudIssue { Configuration, Storage, Network, Authentication, AccessDenied, Quota, Timeout, Protocol, Service }
/** Detail is a code-generated structural diagnostic, never provider payloads or credentials. */
internal class CloudRecognitionException(val issue: CloudIssue, val detail: String? = null) :
    Exception("Cloud ASR: $issue${detail?.let { " ($it)" }.orEmpty()}")
