package seeyuer.sayin.asr

import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

internal class TencentRecognition {
    companion object {
        const val MODEL = "Hy-ASR-3.0-preview"
        private const val HOST = "asr.cloud.tencent.com"
    }

    fun task(credentials: TencentCredentials, hotwords: List<String>): CloudStreamingTask {
        val voiceId = UUID.randomUUID().toString()
        return Task(
            request(credentials, hotwords, Instant.now().epochSecond, Random.nextInt(1, Int.MAX_VALUE), voiceId),
            voiceId,
        )
    }

    internal fun request(
        credentials: TencentCredentials,
        hotwords: List<String>,
        timestamp: Long,
        nonce: Int,
        voiceId: String,
    ): Request {
        val path = "/asr/v2/${credentials.appId}"
        val params = sortedMapOf(
            "engine_model_type" to MODEL,
            "expired" to (timestamp + 300).toString(),
            "filter_empty_result" to "0",
            "needvad" to "1",
            "nonce" to nonce.toString(),
            "secretid" to credentials.secretId,
            "timestamp" to timestamp.toString(),
            "voice_format" to "1",
            "voice_id" to voiceId,
        )
        val vocabulary = hotwords.filter { word ->
            word.none { it == ',' || it == '|' } && word.codePointCount(0, word.length) <= 30 &&
                word.codePoints().filter { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }.count() <= 10
        }.joinToString(",") { "$it|5" }
        if (vocabulary.isNotEmpty()) params["hotword_list"] = vocabulary
        val signingText = params.entries.joinToString("&", prefix = "$HOST$path?") { (name, value) -> "$name=$value" }
        val algorithm = "HmacSHA1"
        val digest = Mac.getInstance(algorithm).run {
            init(SecretKeySpec(credentials.secretKey.toByteArray(Charsets.UTF_8), algorithm))
            doFinal(signingText.toByteArray(Charsets.UTF_8))
        }
        val url = "https://$HOST$path".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
            addQueryParameter("signature", Base64.getEncoder().encodeToString(digest))
        }.build()
        return Request.Builder().url(url).build()
    }

    private class Task(override val request: Request, private val voiceId: String) : CloudStreamingTask {
        override val start: CloudFrame? = null
        override val needsReadyEvent = true
        override val chunkBytes = 6400

        private val committed = StringBuilder()
        private var lastCommittedIndex = -1
        private var partialIndex: Int? = null
        private var ready = false

        override fun audio(chunk: ByteArray) = CloudFrame.Audio(chunk.toByteString(), chunk.size / 2)

        override fun finish(tail: ByteArray): List<CloudFrame> = buildList {
            if (tail.isNotEmpty()) add(audio(tail))
            add(CloudFrame.Json("""{"type":"end"}"""))
        }

        override fun receive(frame: CloudFrame): CloudEvent {
            if (frame !is CloudFrame.Json || frame.text.length > 1_048_576) invalidTencentResponse()
            val json = JSONObject(frame.text)
            val code = json.opt("code") as? Int ?: invalidTencentResponse()
            if (code != 0) throw CloudRecognitionException(tencentIssue(code))
            if (json.optString("voice_id") != voiceId) invalidTencentResponse("wrong-voice-id")

            val result = if (json.has("result")) json.optJSONObject("result") ?: invalidTencentResponse() else null
            val final = json.opt("final") ?: 0
            if (final != 0 && final != 1) invalidTencentResponse()
            if (!ready) {
                if (result != null || final != 0) invalidTencentResponse("missing-handshake")
                ready = true
                return CloudEvent(ready = true)
            }

            val preview = result?.let(::updateSegment)
            if (final == 1) {
                if (partialIndex != null) invalidTencentResponse("unconfirmed-tail")
                return CloudEvent(transcript = committed.toString(), finished = true)
            }
            return CloudEvent(transcript = preview)
        }

        private fun updateSegment(result: JSONObject): String? {
            val index = result.opt("index") as? Int ?: invalidTencentResponse()
            val type = result.opt("slice_type") as? Int ?: invalidTencentResponse()
            val text = result.opt("voice_text_str") as? String ?: invalidTencentResponse()
            if (index < 0 || type !in 0..2) invalidTencentResponse()
            if (index <= lastCommittedIndex) return null
            if (partialIndex?.let { it != index } == true) invalidTencentResponse("segment-order")

            val addSpace = committed.lastOrNull()?.isAsciiWord() == true && text.firstOrNull()?.isAsciiWord() == true
            val separator = if (addSpace) " " else ""
            if (committed.length + separator.length + text.length > 65_536) invalidTencentResponse("transcript-size")
            if (type != 2) {
                if (text.isEmpty()) return null
                partialIndex = index
                return committed.toString() + separator + text
            }
            committed.append(separator).append(text)
            lastCommittedIndex = index
            partialIndex = null
            return committed.toString()
        }
    }
}

private fun invalidTencentResponse(detail: String = "tencent-event"): Nothing =
    throw CloudRecognitionException(CloudIssue.Protocol, detail)

private fun tencentIssue(code: Int): CloudIssue = when (code) {
    4002 -> CloudIssue.Authentication
    4003, 6001 -> CloudIssue.AccessDenied
    4004, 4005, 4006 -> CloudIssue.Quota
    4007, 4010 -> CloudIssue.Protocol
    4008 -> CloudIssue.Timeout
    4009 -> CloudIssue.Network
    else -> CloudIssue.Service
}
