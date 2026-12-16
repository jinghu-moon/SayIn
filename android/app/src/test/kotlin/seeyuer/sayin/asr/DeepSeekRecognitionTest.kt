package seeyuer.sayin.asr

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Test

class DeepSeekRecognitionTest {
    private val credentials = DeepSeekCredentials("fixture-key")

    @Test fun uploadsOneWaveFileOnlyAfterRecordingStops() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(
                """{"request_id":"test-id","text":" 你好。 ","duration_ms":1000}""",
            ).build())
            val waiting = CompletableDeferred<Unit>()
            val stop = CompletableDeferred<Unit>()
            val source = Source(FloatArray(16_001).apply { this[1] = 0.5f }) {
                waiting.complete(Unit)
                stop.await()
            }
            val progress = mutableListOf<CloudBillingProgress>()
            val result = async { recognizer(server).recognize(credentials, { source }, {}, { true }, progress::add) }
            withTimeout(5_000) { waiting.await() }
            assertEquals(0, server.requestCount)
            stop.complete(Unit)
            assertEquals("你好。", withTimeout(5_000) { result.await().text })
            assertTrue(source.closed)
            assertEquals(listOf(CloudBillingProgress(16_001)), progress)
            assertEquals(433L, CloudPrice.forProvider(CloudProvider.DeepSeek).estimate(progress.single()))

            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val body = checkNotNull(request.body)
            assertEquals("POST", request.method)
            assertEquals("/v1/tools/asr", request.url.encodedPath)
            assertEquals("Bearer fixture-key", request.headers["Authorization"])
            assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
            val start = body.indexOf("RIFF".encodeUtf8())
            assertTrue(start > 0)
            val headers = body.substring(0, start).utf8()
            assertTrue(headers.contains("name=\"file\"; filename=\"recording.wav\""))
            assertTrue(headers.contains("Content-Type: audio/wav", ignoreCase = true))
            assertFalse(headers.contains("fixture-key"))
            val expectedWave = Buffer().writeUtf8("RIFF").writeIntLe(32_038)
                .writeUtf8("WAVEfmt ").writeIntLe(16).writeShortLe(1).writeShortLe(1)
                .writeIntLe(16_000).writeIntLe(32_000).writeShortLe(2).writeShortLe(16)
                .writeUtf8("data").writeIntLe(32_002).writeShortLe(0).writeShortLe(16_384)
                .write(ByteArray(31_998)).snapshot()
            assertEquals(expectedWave, body.substring(start, start + expectedWave.size))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cancellationAndRejectedOrEmptyRecordingsNeverUpload() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = recognizer(server)
            val waiting = CompletableDeferred<Unit>()
            val source = Source(FloatArray(8)) {
                waiting.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            val recording = async { client.recognize(credentials, { source }, {}, { true }) }
            withTimeout(5_000) { waiting.await() }
            recording.cancelAndJoin()
            assertTrue(source.closed)
            assertEquals("", client.recognize(credentials, { Source(FloatArray(8)) }, {}, { false }).text)
            assertEquals("", client.recognize(credentials, { Source(null) }, {}, { true }).text)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun mapsErrorsWithoutRedirectingOrRetrying() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = recognizer(server)
            val responses = listOf(
                MockResponse.Builder().code(401).build() to CloudIssue.Authentication,
                MockResponse.Builder().code(429).build() to CloudIssue.Quota,
                MockResponse.Builder().code(307).addHeader("Location", "/redirect").build() to CloudIssue.Service,
                MockResponse.Builder().code(503).addHeader("Retry-After", "0").build() to CloudIssue.Service,
                MockResponse.Builder().body("""{"text":"missing request id"}""").build() to CloudIssue.Protocol,
            )
            for ((response, expected) in responses) {
                server.enqueue(response)
                val failure = runCatching {
                    client.recognize(credentials, { Source(FloatArray(8)) }, {}, { true })
                }.exceptionOrNull() as CloudRecognitionException
                assertEquals(expected, failure.issue)
                val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("/v1/tools/asr", request.url.encodedPath)
            }
            assertEquals(responses.size, server.requestCount)
        }
    }

    @Test fun cancelingAfterUploadCancelsTheHttpCall() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().headersDelay(2, TimeUnit.SECONDS).build())
            val canceled = CompletableDeferred<Unit>()
            val client = cloudWebSocketClient.newBuilder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { canceled.complete(Unit) }
            }).build()
            val service = DeepSeekRecognition(server.url("/v1/tools/asr").toString(), client)
            val result = async {
                service.recognize(credentials, { Source(FloatArray(8)) }, {}, { true })
            }
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                }
                result.cancelAndJoin()
                withTimeout(5_000) { canceled.await() }
            } finally {
                result.cancelAndJoin()
            }
            assertEquals(1, server.requestCount)
        }
    }

    private fun recognizer(server: MockWebServer) =
        DeepSeekRecognition(server.url("/v1/tools/asr").toString())

    private class Source(
        private var samples: FloatArray?,
        private val beforeEnd: suspend () -> Unit = {},
    ) : PcmSource {
        var closed = false
            private set

        override suspend fun read(): FloatArray? {
            val chunk = samples
            samples = null
            if (chunk == null) beforeEnd()
            return chunk
        }

        override fun requestStop() = Unit
        override fun close() { closed = true }
    }
}
