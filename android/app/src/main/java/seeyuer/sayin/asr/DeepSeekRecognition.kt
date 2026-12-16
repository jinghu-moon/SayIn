package seeyuer.sayin.asr

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import org.json.JSONException
import org.json.JSONObject

internal class DeepSeekRecognition(
    private val endpoint: String = ENDPOINT,
    private val client: OkHttpClient = http,
) {
    suspend fun recognize(
        credentials: DeepSeekCredentials,
        openSource: () -> PcmSource,
        onListening: () -> Unit,
        canUpload: () -> Boolean,
        onBillingProgress: (CloudBillingProgress) -> Unit = {},
    ): CloudRecognitionResult = withContext(Dispatchers.IO) {
        val pcm = Buffer()
        openSource().use { source ->
            onListening()
            while (true) {
                ensureActive()
                val samples = source.read() ?: break
                ensureActive()
                // 120 seconds of mono 16 kHz PCM fits comfortably within the 8 MiB file limit.
                if (pcm.size + samples.size * 2L > MAX_PCM_BYTES) {
                    throw CloudRecognitionException(CloudIssue.Protocol, "audio-length")
                }
                pcm.write(encodePcm16(samples))
            }
        }
        ensureActive()
        if (pcm.size == 0L || !canUpload()) return@withContext CloudRecognitionResult("")
        val pcmBytes = pcm.size.toInt()
        val wave = Buffer()
            .writeUtf8("RIFF").writeIntLe(36 + pcmBytes)
            .writeUtf8("WAVEfmt ").writeIntLe(16)
            .writeShortLe(1).writeShortLe(1)
            .writeIntLe(SAMPLE_RATE).writeIntLe(SAMPLE_RATE * 2)
            .writeShortLe(2).writeShortLe(16)
            .writeUtf8("data").writeIntLe(pcmBytes)
        wave.write(pcm, pcmBytes.toLong())
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "recording.wav", wave.snapshot().toRequestBody(wavType))
            .build()
        val body = object : RequestBody() {
            override fun contentType() = multipart.contentType()
            override fun contentLength() = multipart.contentLength()
            override fun writeTo(sink: BufferedSink) = multipart.writeTo(sink)
            override fun isOneShot() = true // A follow-up could bill the same audio twice.
        }
        val request = Request.Builder().url(endpoint)
            .header("Authorization", "Bearer ${credentials.apiKey}").post(body).build()
        onBillingProgress(CloudBillingProgress(sentSamples = pcmBytes / 2L))
        CloudRecognitionResult(transcribe(request))
    }

    private suspend fun transcribe(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(networkError(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val text = try {
                    response.use(::parse)
                } catch (error: CloudRecognitionException) {
                    continuation.resumeWithException(error)
                    return
                } catch (error: IOException) {
                    continuation.resumeWithException(networkError(error))
                    return
                } catch (_: JSONException) {
                    continuation.resumeWithException(CloudRecognitionException(CloudIssue.Protocol, "response"))
                    return
                }
                continuation.resume(text)
            }
        })
    }

    private fun parse(response: Response): String {
        if (response.code != 200) throw CloudRecognitionException(when (response.code) {
            400, 413 -> CloudIssue.Protocol
            401 -> CloudIssue.Authentication
            402, 429 -> CloudIssue.Quota
            403 -> CloudIssue.AccessDenied
            408, 504 -> CloudIssue.Timeout
            else -> CloudIssue.Service
        })
        val source = response.body.source()
        if (source.request(MAX_RESPONSE_BYTES + 1L)) {
            throw CloudRecognitionException(CloudIssue.Protocol, "response-size")
        }
        val json = JSONObject(source.readUtf8())
        val id = json.opt("request_id") as? String
        val text = json.opt("text") as? String
        val duration = json.opt("duration_ms")
        if (id.isNullOrBlank() || text == null || (duration !is Int && duration !is Long) ||
            (duration as Number).toLong() !in 0L..120_000L
        ) throw CloudRecognitionException(CloudIssue.Protocol, "response-fields")
        return text.trim()
    }

    private fun networkError(error: IOException) = CloudRecognitionException(
        if (error is InterruptedIOException) CloudIssue.Timeout else CloudIssue.Network,
    )

    companion object {
        const val ENDPOINT = "https://api.deepseek.com/v1/tools/asr"
        private const val SAMPLE_RATE = 16_000
        private const val MAX_PCM_BYTES = 120L * SAMPLE_RATE * 2
        private const val MAX_RESPONSE_BYTES = 64 * 1024
        private val wavType = "audio/wav".toMediaType()
        private val http = cloudWebSocketClient.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()
    }
}
