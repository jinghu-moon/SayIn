package seeyuer.sayin.asr

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TencentRecognitionTest {
    private val engine = TencentRecognition(checkNotNull(CloudProvider.Tencent.tencentModel))
    private val credentials = TencentCredentials("123456", "testId1", "test-secret")

    @Test fun signsSortedUtf8ParamsAndKeepsSecretKeyOffTheWire() {
        val url = engine.request(
            credentials, listOf("司南", "Wi-Fi + SayIn", "contains,comma", "contains|pipe", "一二三四五六七八九十一"),
            1_700_000_000, 381, "test-voice",
        ).url
        assertEquals("https", url.scheme)
        assertEquals("asr.cloud.tencent.com", url.host)
        assertEquals("/asr/v2/123456", url.encodedPath)
        assertEquals("Hy-ASR-3.0-preview", url.queryParameter("engine_model_type"))
        assertEquals("司南|5,Wi-Fi + SayIn|5", url.queryParameter("hotword_list"))
        assertEquals("r5XW4nppjXlxl2Qbb8IDu35UoMI=", url.queryParameter("signature"))
        assertTrue(url.encodedQuery.orEmpty().contains("r5XW4nppjXlxl2Qbb8IDu35UoMI%3D"))
        assertFalse(url.toString().contains("test-secret"))
        assertFalse(credentials.toString().contains("test-secret"))
        val first = engine.task(credentials, emptyList()).request.url
        val second = engine.task(credentials, emptyList()).request.url
        assertNotEquals(first.queryParameter("voice_id"), second.queryParameter("voice_id"))
        assertNull(first.queryParameter("hotword_list"))
    }

    @Test fun selectedTencentOptionDeterminesTheModelInTheSignedRequest() {
        val profiles = CloudProfiles(selected = CloudProvider.TencentGeneral, tencent = credentials, hotwords = listOf("SayIn"))
        val general = checkNotNull(CloudSettingsState(profiles).config)
        val hunyuan = checkNotNull(CloudSettingsState(profiles.copy(selected = CloudProvider.Tencent)).config)
        assertSame(credentials, general.credentials)
        assertSame(credentials, hunyuan.credentials)
        assertEquals("16k_zh", cloudTask(general).request.url.queryParameter("engine_model_type"))
        assertEquals("Hy-ASR-3.0-preview", cloudTask(hunyuan).request.url.queryParameter("engine_model_type"))
        assertEquals("SayIn|5", cloudTask(general).request.url.queryParameter("hotword_list"))
    }

    @Test fun serverHandshakeReleasesAudioAndStopDrainsTailBeforeFinal() = runBlocking {
        val frames = CopyOnWriteArrayList<Int>()
        val commands = CopyOnWriteArrayList<String>()
        val previews = CopyOnWriteArrayList<String>()
        withServer(listener = { id ->
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(reply(id))
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    frames += bytes.size
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    commands += text
                    webSocket.send(segment(id, 0, 0, "实"))
                    webSocket.send(segment(id, 0, 1, "实时"))
                    webSocket.send(segment(id, 0, 2, "实时。"))
                    webSocket.send(segment(id, 0, 2, "实时。"))
                    webSocket.send(segment(id, 1, 2, "Hello"))
                    webSocket.send(segment(id, 2, 2, "SayIn"))
                    webSocket.send(reply(id, final = 1))
                }
            }
        }) { task ->
            val source = Source()
            val result = streamCloud(task, cloudWebSocketClient, 1_000, { source }, {}, { previews += it })
            assertEquals(listOf(6400, 400), frames)
            assertEquals(listOf("""{"type":"end"}"""), commands)
            assertEquals(listOf("实", "实时", "实时。", "实时。Hello", "实时。Hello SayIn"), previews)
            assertEquals("实时。Hello SayIn", result.text)
            assertTrue(source.closed)
        }
    }

    @Test fun authorizationFailureDoesNotOpenMicrophoneOrExposeProviderMessage() = runBlocking {
        withServer(listener = { id ->
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONObject(reply(id)).put("code", 4002).put("message", "provider detail").toString())
                }
            }
        }) { task ->
            val error = runCatching {
                streamCloud(task, cloudWebSocketClient, 1_000, { error("Microphone opened") }, {}, {})
            }.exceptionOrNull() as CloudRecognitionException
            assertEquals(CloudIssue.Authentication, error.issue)
            assertEquals("Cloud ASR: Authentication", error.message)
        }
    }

    @Test fun unconfirmedTailCannotBecomeAFinalTranscript() {
        val task = engine.task(credentials, emptyList())
        val id = checkNotNull(task.request.url.queryParameter("voice_id"))
        assertTrue(task.receive(CloudFrame.Json(reply(id))).ready)
        assertEquals("半句", task.receive(CloudFrame.Json(segment(id, 0, 1, "半句"))).transcript)
        val error = assertThrows(CloudRecognitionException::class.java) {
            task.receive(CloudFrame.Json(reply(id, final = 1)))
        }
        assertEquals(CloudIssue.Protocol, error.issue)
    }

    @Test fun finalWithoutSpeechIsAValidEmptyResultAndMismatchedVoiceIsRejected() {
        val task = engine.task(credentials, emptyList())
        val id = checkNotNull(task.request.url.queryParameter("voice_id"))
        val error = assertThrows(CloudRecognitionException::class.java) {
            task.receive(CloudFrame.Json(reply("other-voice")))
        }
        assertEquals(CloudIssue.Protocol, error.issue)
        assertTrue(task.receive(CloudFrame.Json(reply(id))).ready)
        assertEquals(CloudEvent(transcript = "", finished = true), task.receive(CloudFrame.Json(reply(id, final = 1))))
    }

    private suspend fun withServer(listener: (String) -> WebSocketListener, block: suspend (CloudStreamingTask) -> Unit) {
        val task = engine.task(credentials, emptyList())
        MockWebServer().use { server ->
            val id = checkNotNull(task.request.url.queryParameter("voice_id"))
            server.enqueue(MockResponse.Builder().webSocketUpgrade(listener(id)).build())
            server.start()
            block(object : CloudStreamingTask by task {
                override val request = task.request.newBuilder().url(server.url("/")).build()
            })
        }
    }

    private fun reply(id: String, final: Int? = null) = JSONObject().put("code", 0).put("voice_id", id)
        .apply { final?.let { put("final", it) } }.toString()

    private fun segment(id: String, index: Int, type: Int, text: String) = JSONObject(reply(id)).put(
        "result", JSONObject().put("index", index).put("slice_type", type).put("voice_text_str", text),
    ).toString()

    private class Source : PcmSource {
        private val sizes = listOf(1600, 1600, 200).iterator()
        var closed = false
            private set
        override suspend fun read(): FloatArray? = if (sizes.hasNext()) FloatArray(sizes.next()) else null
        override fun requestStop() = Unit
        override fun close() { closed = true }
    }
}
