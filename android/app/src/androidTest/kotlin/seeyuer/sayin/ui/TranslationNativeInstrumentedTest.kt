package seeyuer.sayin.ui

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import seeyuer.sayin.asr.XAsrDecoder
import seeyuer.sayin.asr.LocalVoiceArtifact
import seeyuer.sayin.asr.OfflineSpeechDecoder
import seeyuer.sayin.models.LocalModelCatalog
import seeyuer.sayin.models.LocalModelStorage
import seeyuer.sayin.models.ModelCandidate
import seeyuer.sayin.translation.*

/** Explicit opt-in and isolated verification package only. No microphone or LAN use. */
class TranslationNativeInstrumentedTest {
    @Test fun importedOfflineRecognitionModelDecodesReferenceAudio() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = InstrumentationRegistry.getArguments().getString("recognitionModel")
        assumeTrue(id != null)
        val context = instrumentation.targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        val catalog = LocalModelCatalog(context, TranslationCatalog.read(context))
        val model = catalog.recognition.single { it.id == id }
        val directory = File(context.getExternalFilesDir(null), "model-validation/${model.id}")
        assertTrue(model.files.all { File(directory, it.path).length() == it.bytes })
        val bytes = instrumentation.context.assets.open("x-asr-smoke.pcm").use { it.readBytes() }
        val pcm = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val audio = FloatArray(pcm.remaining()) { pcm.get() / 32768f }
        OfflineSpeechDecoder(LocalVoiceArtifact(model.id, directory)).use { decoder ->
            decoder.warmUp()
            val result = decoder.decode(audio)
            assertTrue("Empty transcript for ${model.id}", result.isNotBlank())
            assertFalse(result.contains('\uFFFD'))
        }
    }

    @Test fun bundledModelsRunSequentialRequestsWithAsrWeights(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("localTranslation") == "true")
        check(context.packageName == "seeyuer.sayin.imagetest")
        val imported = InstrumentationRegistry.getArguments().getString("importTranslation") == "true"
        val catalog = TranslationCatalog.read(context)
        val localCatalog = LocalModelCatalog(context, catalog)
        val storage = LocalModelStorage(context, localCatalog)
        val models = if (imported) catalog.models.filter {
            File(context.getExternalFilesDir(null), "models/${it.fileName}").isFile
        } else catalog.models.filter { it.bundled }
        assertTrue("Bundled translation assets missing", models.isNotEmpty())
        val translator = SerialTranslator()
        val asr = XAsrDecoder(context.assets)
        val results = JSONArray()
        try {
            asr.warmUp() // Generated silence; no microphone, cloud, recording service or LAN.
            for (model in models) {
                val entry = localCatalog.translation.single { it.id == model.id }
                val store = TranslationModelStore(context, model, importedFile = storage.directory(entry).resolve(model.fileName))
                val source = File(context.getExternalFilesDir(null), "models/${model.fileName}")
                val bundled = store.bundled
                if (!imported) assertTrue("Bundled translation asset missing: ${model.id}", bundled)
                val preparationStart = android.os.SystemClock.elapsedRealtime()
                if (imported) {
                    storage.delete(entry)
                    storage.install(ModelCandidate(entry, mapOf(model.fileName to Uri.fromFile(source))), {}) {}
                    assertTrue("Imported model missing from local model manager: ${model.id}", entry.id in storage.installed())
                }
                val preparationMillis = android.os.SystemClock.elapsedRealtime() - preparationStart
                val sourceText = if (model.id.startsWith("hy-")) "SayIn 不会自动发送译文。😊" else "会议改到2026年11月14日下午3:05。"
                val result = if (!imported) translator.translate(store.openBundled()!!, model, sourceText)
                             else translator.translate(store.file, model, sourceText)
                assertEquals("${model.id} did not complete", TranslationEnd.Complete, result.end)
                assertTrue("${model.id} returned empty text", result.text.isNotBlank())
                assertFalse("${model.id} returned invalid UTF-8", result.text.contains('\uFFFD'))
                if (model.template == TranslationTemplate.Hunyuan) {
                    assertTrue("${model.id} lost the product name", result.text.contains("SayIn"))
                    assertTrue("${model.id} lost the emoji", result.text.contains("😊"))
                }
                if (model.template == TranslationTemplate.Index) {
                    assertTrue("Expected English meeting time, got ${result.text}",
                        result.text.contains("meeting", ignoreCase = true) && result.text.contains("3:05"))
                    assertFalse("Index output included a thinking marker", result.text.contains("think>"))
                }
                val directions = listOf(
                    Triple(TranslationDirection("en", "zh-Hans"), "I like apples.", "苹果"),
                    Triple(TranslationDirection("fr", "ja"), "Bonjour.", "こんにちは"),
                    Triple(TranslationDirection("auto", "ja"), "Bonjour.", "こんにちは"),
                )
                for ((direction, text, expected) in directions) {
                    val translated = if (imported) translator.translate(store.file, model, text, direction = direction)
                        else translator.translate(store.openBundled()!!, model, text, direction = direction)
                    assertEquals("${model.id} ${direction.encode()} did not complete", TranslationEnd.Complete, translated.end)
                    assertTrue("${model.id} ${direction.encode()} expected $expected, got ${translated.text}",
                        expected in translated.text)
                }
                results.put(JSONObject().put("id", model.id).put("sha256", model.sha256)
                    .put("bundled", bundled)
                    .put("preparation", when {
                        imported -> "verified local import"
                        bundled -> "bundled uncompressed APK asset"
                        else -> "verified local import"
                    })
                    .put("preparationMs", preparationMillis)
                    .put("firstMs", result.firstMicros / 1000).put("totalMs", result.totalMicros / 1000))
            }
            translator.release()
            val first = results.getJSONObject(0)
            val report = JSONObject().put("model", first.getString("id")).put("modelSha256", first.getString("sha256"))
                .put("models", results)
                .put("device", android.os.Build.MODEL).put("asrWeightsCoResident", true)
                .put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("debuggable", context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                .put("bundledCount", if (imported) 0 else models.size)
                .put("procStatus", File("/proc/self/status").readLines().filter { it.startsWith("Vm") }.joinToString("\n"))
                .put("passed", true)
            File(context.getExternalFilesDir(null), "product-native-report.json").writeText(report.toString(2))
        } finally { translator.close(); asr.close() }
    }
}
