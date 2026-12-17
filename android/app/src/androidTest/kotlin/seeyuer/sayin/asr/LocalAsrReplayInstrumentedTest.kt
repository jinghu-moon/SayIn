package seeyuer.sayin.asr

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.models.LocalModelCatalog
import seeyuer.sayin.models.LocalModelStorage
import seeyuer.sayin.translation.TranslationCatalog

@RunWith(AndroidJUnit4::class)
class LocalAsrReplayInstrumentedTest {
    @Test fun cancelsR2t2WhileFinishingWithoutPublishing() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(BuildConfig.LOCAL_MODEL_FIXTURES && InstrumentationRegistry.getArguments().getString("r2t2CancelProbe") == "true")
        val context = instrumentation.targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        val pcm = instrumentation.context.assets.open("x-asr-smoke.pcm").use { it.readBytes() }
        val audio = ReplayAudio(pcm, paddingMs = 0)
        val artifact = importedModel(context, "r2t2")
        withContext(Dispatchers.Main) {
            var published = false
            val engine = SpeechRecognition(context, openAudio = { audio }) { _, _, _, _ -> published = true }
            engine.localArtifact = { artifact }
            try {
                engine.prepareLocal()
                val model = withTimeout(120_000) {
                    engine.model.first { it in setOf(LocalModelPhase.Ready, LocalModelPhase.Missing, LocalModelPhase.Failed) }
                }
                check(model == LocalModelPhase.Ready) { "R2T2 did not become ready: $model" }
                engine.start(cloud = null, autoFinish = false, localSilenceMillis = LocalSilence.DefaultMillis)
                withTimeout(10_000) { engine.state.first { it.phase == RecognitionPhase.Listening } }
                delay(3_000)
                engine.finish()
                check(engine.state.value.phase == RecognitionPhase.Finishing)
                delay(250)
                check(engine.state.value.phase == RecognitionPhase.Finishing)
                val cancelledAt = SystemClock.elapsedRealtime()
                engine.cancel()
                val state = withTimeout(120_000) { engine.state.first { it.phase == RecognitionPhase.Idle } }
                check(!state.finished && state.issue == null && !published)
                instrumentation.sendStatus(2, Bundle().apply {
                    putLong("r2t2_cancel_to_idle_ms", SystemClock.elapsedRealtime() - cancelledAt)
                    putInt("r2t2_cancel_captured_ms", audio.capturedMs)
                })
            } finally {
                engine.close()
            }
        }
    }

    @Test fun replaysCorpusThroughSpeechRecognition() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixtureRun = args.getString("asrFixtureRun")
        assumeTrue(BuildConfig.LOCAL_MODEL_FIXTURES && fixtureRun != null)
        require(checkNotNull(fixtureRun).matches(Regex("[a-f0-9]{32}")))
        val ids = checkNotNull(args.getString("asrCorpus")).split(',')
        require(ids.isNotEmpty() && ids.distinct().size == ids.size && ids.all { it.matches(Regex("[A-Z][0-9]?-[A-E][0-9]{2}")) })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val modelId = checkNotNull(args.getString("asrModelId"))
        val artifact = if (modelId == "x-asr-bundled") null else importedModel(context, modelId)
        val continuous = args.getString("asrContinuous") == "true"
        val silenceMillis = args.getString("asrSilenceMillis")?.toInt() ?: LocalSilence.DefaultMillis
        require(silenceMillis in LocalSilence.options)

        withContext(Dispatchers.Main) {
            var source: ReplayAudio? = null
            var raw: String? = null
            var normalized: String? = null
            var normalizedAt = 0L
            val engine = SpeechRecognition(context, openAudio = { checkNotNull(source) }) { _, actualModel, before, after ->
                check(actualModel == modelId)
                raw = before
                normalized = after
                normalizedAt = SystemClock.elapsedRealtime()
            }
            engine.localArtifact = { artifact }
            try {
                val loadStarted = SystemClock.elapsedRealtime()
                engine.prepareLocal()
                val model = withTimeout(120_000) {
                    engine.model.first { it in setOf(LocalModelPhase.Ready, LocalModelPhase.Missing, LocalModelPhase.Failed) }
                }
                check(model == LocalModelPhase.Ready) { "Model $modelId did not become ready: $model" }
                val modelLoadMs = SystemClock.elapsedRealtime() - loadStarted
                for (id in ids) {
                    val pcm = withContext(Dispatchers.IO) { File(context.filesDir, "asr-replay/$fixtureRun/$id.pcm").readBytes() }
                    val manualTail = id.endsWith("-E10")
                    val autoFinish = !manualTail && (!continuous || id.endsWith("-E09"))
                    // Leave room for uncertain speech evidence and the 10-second no-speech deadline.
                    val padding = if (autoFinish) 11_000 else 0
                    val audio = ReplayAudio(pcm, padding)
                    source = audio
                    raw = null
                    normalized = null
                    normalizedAt = 0L
                    val oldSession = engine.state.value.session
                    var firstTextAt = 0L
                    val observe = launch {
                        engine.state.collect { state ->
                            if (state.session > oldSession && state.phase == RecognitionPhase.Listening &&
                                state.transcript.isNotBlank() && firstTextAt == 0L
                            ) firstTextAt = SystemClock.elapsedRealtime()
                        }
                    }
                    val outcome = try {
                        engine.start(cloud = null, autoFinish = autoFinish, localSilenceMillis = silenceMillis)
                        withTimeout(120_000) {
                            engine.state.first { it.session > oldSession && it.phase == RecognitionPhase.Idle }
                        }
                    } finally {
                        observe.cancelAndJoin()
                    }
                    val finalizedAt = SystemClock.elapsedRealtime()
                    val json = JSONObject()
                        .put("id", id).put("model", modelId).put("model_load_ms", modelLoadMs)
                        .put("first_text_ms", if (firstTextAt > 0) firstTextAt - audio.startMs else JSONObject.NULL)
                        .put("final_after_stop_ms", if (audio.stopMs.get() > 0) finalizedAt - audio.stopMs.get() else JSONObject.NULL)
                        .put("final_after_normalization_ms", if (normalizedAt > 0) finalizedAt - normalizedAt else JSONObject.NULL)
                        .put("captured_ms", audio.capturedMs).put("end", outcome.end?.name ?: JSONObject.NULL)
                        .put("issue", outcome.issue?.name ?: JSONObject.NULL).put("finished", outcome.finished)
                        .put("raw", raw ?: JSONObject.NULL).put("normalized", normalized ?: JSONObject.NULL)
                        .put("final", outcome.transcript)
                    instrumentation.sendStatus(2, Bundle().apply { putString("asr_replay", json.toString()) })
                }
            } finally {
                engine.close()
            }
        }
    }

    private fun importedModel(context: Context, id: String): LocalVoiceArtifact {
        val catalog = LocalModelCatalog(context, TranslationCatalog.read(context))
        val model = catalog.recognition.single { it.id == id }
        val storage = LocalModelStorage(context, catalog)
        check(id in storage.installed()) { "Import $id into the isolated SayIn app before replay" }
        return LocalVoiceArtifact(id, storage.directory(model))
    }

    private class ReplayAudio(pcm: ByteArray, paddingMs: Int) : PcmSource {
        init { require(pcm.isNotEmpty() && pcm.size % 2 == 0) }
        private val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        private val end = samples.remaining() + paddingMs * 16
        private var offset = 0
        var startMs = 0L
            private set
        val stopMs = AtomicLong()
        val capturedMs get() = offset / 16

        override suspend fun read(): FloatArray? {
            if (stopMs.get() != 0L || offset == end) return null
            if (startMs == 0L) startMs = SystemClock.elapsedRealtime()
            val count = minOf(1_600, end - offset)
            delay((startMs + (offset + count) / 16 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (stopMs.get() != 0L) return null
            offset += count
            return FloatArray(count) { if (samples.hasRemaining()) samples.get() / 32768f else 0f }
        }

        override fun requestStop() { stopMs.compareAndSet(0L, SystemClock.elapsedRealtime()) }
        override fun close() = requestStop()
    }
}
