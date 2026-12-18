package seeyuer.sayin.translation

import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.Closeable
import java.io.File
import org.json.JSONObject

enum class TranslationTemplate { Hunyuan, Index }

data class TranslationModel(
    val id: String, val fileName: String, val bytes: Long, val sha256: String,
    val architecture: String, val template: TranslationTemplate, val templateRevision: String,
    val languageProfile: TranslationLanguageProfile,
    val repository: String = "", val revision: String = "", val bundled: Boolean = false,
    val displayName: String = fileName, val quantization: String = "", val modelScope: String? = null,
)

class TranslationCatalog private constructor(val models: List<TranslationModel>, val defaultId: String) {
    val defaultModel get() = models.single { it.id == defaultId }
    companion object {
        fun read(context: Context): TranslationCatalog {
            val root = context.assets.open("translation-artifacts.json").bufferedReader().use { JSONObject(it.readText()) }
            val array = root.getJSONArray("models")
            return TranslationCatalog((0 until array.length()).map { index ->
                val m = array.getJSONObject(index)
                TranslationModel(m.getString("id"), m.getString("file"), m.getLong("bytes"), m.getString("sha256"),
                    m.getString("architecture"), TranslationTemplate.valueOf(m.getString("template")),
                    m.getString("templateRevision"), TranslationLanguageProfile.valueOf(m.getString("languageProfile")),
                    m.getString("repository"), m.getString("revision"), m.optBoolean("bundled", false),
                    m.getString("displayName"), m.getString("quantization"),
                    m.optString("modelScope").takeUnless { m.isNull("modelScope") })
            }, root.getString("defaultModel"))
        }
    }
}

enum class TranslationEnd {
    Complete, Cancelled, Truncated, Error, InputTooLong, Timeout, ModelMissing, Integrity,
    CloudNotConfigured, CloudAuthentication, CloudRateLimited, CloudNetwork, CloudService,
    CloudQuotaExceeded, CloudInputTooLong, CloudGoogleConfiguration,
}
enum class TranslationStage { Verifying, Loading, Generating, Prefill, Decoding }
data class TranslationProgress(val stage: TranslationStage, val fraction: Float = 0f)
data class TranslationResult(
    val end: TranslationEnd, val text: String = "", val sourceTokens: Int = 0, val promptTokens: Int = 0,
    val generatedTokens: Int = 0, val prefillMicros: Long = 0, val firstMicros: Long = 0,
    val totalMicros: Long = 0, val verifyMillis: Long = 0, val loadMillis: Long = 0,
)

interface Translator : Closeable {
    suspend fun translate(
        file: File, model: TranslationModel, source: String, threads: Int = 4,
        outputLimit: Int = 2048, timeoutMillis: Int = 120_000,
        direction: TranslationDirection = TranslationDirection.Default,
        onProgress: (TranslationProgress) -> Unit = {}, onPartial: (String) -> Unit = {},
    ): TranslationResult
    fun cancel()
    suspend fun release()
}

/** Translation directly from an uncompressed APK asset without extracting a second copy.
 * Implementations take ownership of [AssetFileDescriptor] and close it before returning or throwing.
 */
interface BundledTranslator : Translator {
    suspend fun translate(
        asset: AssetFileDescriptor, model: TranslationModel, source: String, threads: Int = 4,
        outputLimit: Int = 2048, timeoutMillis: Int = 120_000,
        direction: TranslationDirection = TranslationDirection.Default,
        onProgress: (TranslationProgress) -> Unit = {}, onPartial: (String) -> Unit = {},
    ): TranslationResult
}

class SerialTranslator(private val engine: SerialGguf = SerialGguf()) : BundledTranslator {
    override suspend fun translate(
        file: File, model: TranslationModel, source: String, threads: Int,
        outputLimit: Int, timeoutMillis: Int, direction: TranslationDirection,
        onProgress: (TranslationProgress) -> Unit, onPartial: (String) -> Unit,
    ): TranslationResult {
        val request = model.request(source, direction, outputLimit, timeoutMillis)
            ?: return TranslationResult(TranslationEnd.Error)
        return engine.generate(file, model.gguf(), request, threads, onProgress.adapt(), onPartial).translation()
    }

    override suspend fun translate(
        asset: AssetFileDescriptor, model: TranslationModel, source: String, threads: Int,
        outputLimit: Int, timeoutMillis: Int, direction: TranslationDirection,
        onProgress: (TranslationProgress) -> Unit, onPartial: (String) -> Unit,
    ): TranslationResult {
        val request = model.request(source, direction, outputLimit, timeoutMillis)
        if (request == null) {
            asset.close()
            return TranslationResult(TranslationEnd.Error)
        }
        return engine.generate(asset, model.gguf(), request, threads, onProgress.adapt(), onPartial).translation()
    }

    private fun TranslationModel.gguf() = GgufModel(bytes, sha256, architecture)

    private fun TranslationModel.request(
        source: String, direction: TranslationDirection, outputLimit: Int, timeoutMillis: Int,
    ): GgufRequest? {
        if (source.isEmpty() || outputLimit !in 1..2048) return null
        val prompt = prompt(direction) ?: return null
        return GgufRequest(
            listOf(GgufSegment(prompt.prefix, true), GgufSegment(source, false), GgufSegment(prompt.suffix, true)),
            contextLimit = 4096, outputLimit = outputLimit, timeoutMillis = timeoutMillis,
            sourceLimit = 1024, addBos = true, strict = false,
        )
    }

    private fun ((TranslationProgress) -> Unit).adapt(): (GgufProgress) -> Unit = {
        this(TranslationProgress(TranslationStage.valueOf(it.stage.name), it.fraction))
    }

    private fun GgufResult.translation() = TranslationResult(
        TranslationEnd.valueOf(end.name), text, sourceTokens, promptTokens, generatedTokens,
        prefillMicros, firstMicros, totalMicros, verifyMillis, loadMillis,
    )

    override fun cancel() = engine.cancel()
    override suspend fun release() = engine.release()
    override fun close() = engine.close()
}
