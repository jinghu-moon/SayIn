package seeyuer.sayin.translation

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

data class GgufModel(val bytes: Long, val sha256: String, val architecture: String)
data class GgufSegment(val text: String, val trusted: Boolean)
data class GgufRequest(
    val segments: List<GgufSegment>,
    val contextLimit: Int,
    val outputLimit: Int,
    val timeoutMillis: Int,
    val sourceLimit: Int = Int.MAX_VALUE,
    val addBos: Boolean = false,
    val strict: Boolean = true,
    val measureOnly: Boolean = false,
    val protectedLiterals: Map<String, String> = emptyMap(),
    val stopMarkers: List<String> = emptyList(),
)
enum class GgufEnd { Complete, Cancelled, Truncated, Error, InputTooLong, Timeout, ModelMissing, Integrity }
enum class GgufStage { Verifying, Loading, Generating, Prefill, Decoding }
data class GgufProgress(val stage: GgufStage, val fraction: Float = 0f)
class VerifiedGgufFile internal constructor(private val file: File, private val identity: FileIdentity) {
    fun isCurrent(): Boolean = FileIdentity.read(file) == identity
}

data class GgufResult(
    val end: GgufEnd, val text: String = "", val sourceTokens: Int = 0, val promptTokens: Int = 0,
    val generatedTokens: Int = 0, val prefillMicros: Long = 0, val firstMicros: Long = 0,
    val totalMicros: Long = 0, val verifyMillis: Long = 0, val loadMillis: Long = 0,
    val verifiedFile: VerifiedGgufFile? = null,
)

internal interface NativeEvents { fun progress(fraction: Float); fun piece(bytes: ByteArray); fun stage(value: Int) }
internal class NativeResult(
    val status: Int, val output: ByteArray, val sourceTokens: Int, val promptTokens: Int,
    val generatedTokens: Int, val prefillMicros: Long, val firstMicros: Long, val totalMicros: Long,
)
internal class NativeBindings {
    init { System.loadLibrary("sayin_translation") }
    external fun create(): Long
    external fun reset(handle: Long)
    external fun cancel(handle: Long)
    external fun loadFd(handle: Long, fd: Int, offset: Long, length: Long, architecture: ByteArray, threads: Int, events: NativeEvents): Int
    external fun run(handle: Long, segments: Array<ByteArray>, trusted: BooleanArray, addBos: Boolean,
        sourceLimit: Int, contextLimit: Int, limit: Int, timeoutMillis: Int,
        strict: Boolean, measureOnly: Boolean, stopMarkers: Array<ByteArray>, events: NativeEvents): NativeResult
    external fun destroy(handle: Long)
}

/**
 * The owner serializes descriptor verification, model loading, decoding and destruction.
 * Cancellation flags work in progress. Only the owner destroys a handle after JNI returns.
 */
class SerialGguf : Closeable {
    private class Request { val cancelled = AtomicBoolean(false) }
    private sealed interface Input {
        class Local(val file: File) : Input
        class Asset(val descriptor: AssetFileDescriptor) : Input
    }
    private val owner = Executors.newSingleThreadExecutor { task -> Thread(task, "SayIn-GGUF") }
    private val lock = Any()
    private var native: NativeBindings? = null
    private var handle = 0L
    private var loaded: Loaded? = null
    private var active: Request? = null
    private var closed = false

    suspend fun generate(
        file: File, model: GgufModel, request: GgufRequest, threads: Int = 4,
        onProgress: (GgufProgress) -> Unit = {}, onPartial: (String) -> Unit = {},
    ): GgufResult = submit(Input.Local(file), model, request, threads, onProgress, onPartial)

    internal suspend fun generate(
        asset: AssetFileDescriptor, model: GgufModel, request: GgufRequest, threads: Int,
        onProgress: (GgufProgress) -> Unit, onPartial: (String) -> Unit,
    ): GgufResult = submit(Input.Asset(asset), model, request, threads, onProgress, onPartial)

    private suspend fun submit(
        input: Input, model: GgufModel, generation: GgufRequest, threads: Int,
        onProgress: (GgufProgress) -> Unit, onPartial: (String) -> Unit,
    ): GgufResult = suspendCancellableCoroutine { continuation ->
        val request = Request()
        continuation.invokeOnCancellation { cancel(request) }
        try {
            owner.execute {
                val result = try {
                    synchronized(lock) {
                        check(!closed)
                        if (request.cancelled.get()) return@execute
                        active = request
                    }
                    // dlopen/backend initialization can be slow. Cancellation never waits for it on the UI thread.
                    val api = native ?: NativeBindings().also { native = it }
                    infer(api, request, input, model, generation, threads, onProgress, onPartial)
                } catch (_: Exception) {
                    GgufResult(if (request.cancelled.get()) GgufEnd.Cancelled else GgufEnd.Error)
                } catch (_: LinkageError) {
                    GgufResult(GgufEnd.Error)
                } finally {
                    closeInput(input)
                    synchronized(lock) { if (active === request) active = null }
                }
                if (continuation.isActive) {
                    continuation.resume(if (request.cancelled.get()) GgufResult(GgufEnd.Cancelled) else result)
                }
            }
        } catch (_: RejectedExecutionException) {
            closeInput(input)
            if (continuation.isActive) continuation.resume(GgufResult(GgufEnd.Error))
        }
    }

    private fun closeInput(input: Input) {
        if (input is Input.Asset) {
            try {
                input.descriptor.close()
            } catch (_: IOException) {
                // The owner has already completed the operation and retired the descriptor.
            }
        }
    }

    private data class Loaded(val model: GgufModel, val file: FileIdentity, val threads: Int)

    private fun infer(
        api: NativeBindings, request: Request, input: Input, model: GgufModel,
        generation: GgufRequest, threads: Int, progress: (GgufProgress) -> Unit, partial: (String) -> Unit,
    ): GgufResult {
        val local = (input as? Input.Local)?.file
        val descriptor = when (input) {
            is Input.Asset -> input.descriptor
            is Input.Local -> try {
                AssetFileDescriptor(ParcelFileDescriptor.open(input.file, ParcelFileDescriptor.MODE_READ_ONLY), 0, model.bytes)
            } catch (_: FileNotFoundException) {
                retire()
                return GgufResult(GgufEnd.ModelMissing)
            }
        }
        try {
            val fd = descriptor.parcelFileDescriptor
            val identity = FileIdentity.read(fd.fileDescriptor, descriptor.startOffset)
            val key = Loaded(model, identity, threads)
            fun unchanged() = identity == FileIdentity.read(fd.fileDescriptor, descriptor.startOffset) &&
                (local == null || FileIdentity.read(local) == identity)
            if (descriptor.length != model.bytes || (local != null && identity.bytes != model.bytes) || !unchanged()) {
                retire()
                return GgufResult(GgufEnd.Integrity)
            }

            var verification = 0L
            var loading = 0L
            val preview = ByteArrayOutputStream()
            val output = RefinementOutput(generation.protectedLiterals)
            val events = object : NativeEvents {
                override fun stage(value: Int) {
                    if (!request.cancelled.get()) progress(GgufProgress(if (value == 0) GgufStage.Prefill else GgufStage.Decoding))
                }

                override fun progress(fraction: Float) {
                    if (!request.cancelled.get()) progress(GgufProgress(GgufStage.Loading, fraction))
                }

                override fun piece(bytes: ByteArray) {
                    if (request.cancelled.get()) return
                    preview.write(bytes)
                    val complete = Utf8Preview.completePrefix(preview.toByteArray())
                    if (generation.strict) {
                        output.preview(complete)?.let(partial)
                    } else {
                        partial(complete)
                    }
                }
            }

            if (loaded != key) {
                retire()
                if (local != null) {
                    val start = SystemClock.elapsedRealtime()
                    // pread reads the open descriptor without altering the native loader's offset.
                    if (!verifyOpenModel(fd.fileDescriptor, model, request.cancelled::get) {
                            progress(GgufProgress(GgufStage.Verifying, (it.toDouble() / model.bytes).toFloat()))
                        }) return GgufResult(if (request.cancelled.get()) GgufEnd.Cancelled else GgufEnd.Integrity)
                    verification = SystemClock.elapsedRealtime() - start
                }
                if (!unchanged()) return GgufResult(GgufEnd.Integrity)
                synchronized(lock) {
                    if (request.cancelled.get()) return GgufResult(GgufEnd.Cancelled)
                    handle = api.create().also { check(it != 0L) }
                }
                val loadStart = SystemClock.elapsedRealtime()
                val status = api.loadFd(handle, fd.fd, descriptor.startOffset,
                    descriptor.length, model.architecture.toByteArray(), threads, events)
                loading = SystemClock.elapsedRealtime() - loadStart
                val intact = unchanged()
                if (status != 0 || !intact) {
                    retire()
                    val end = when {
                        request.cancelled.get() -> GgufEnd.Cancelled
                        !intact -> GgufEnd.Integrity
                        else -> GgufEnd.Error
                    }
                    return GgufResult(end, verifyMillis = verification, loadMillis = loading)
                }
                loaded = key
            } else {
                synchronized(lock) {
                    if (request.cancelled.get()) return GgufResult(GgufEnd.Cancelled)
                    api.reset(handle)
                }
            }
            if (request.cancelled.get()) return GgufResult(GgufEnd.Cancelled)
            progress(GgufProgress(GgufStage.Generating))
            val pieces = generation.segments.map {
                val encoded = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(it.text))
                ByteArray(encoded.remaining()).also(encoded::get)
            }.toTypedArray()
            val result = api.run(handle, pieces, generation.segments.map { it.trusted }.toBooleanArray(),
                generation.addBos, generation.sourceLimit, generation.contextLimit, generation.outputLimit,
                generation.timeoutMillis, generation.strict, generation.measureOnly,
                generation.stopMarkers.map { it.toByteArray(Charsets.UTF_8) }.toTypedArray(), events)
            if (!unchanged()) {
                retire()
                return GgufResult(GgufEnd.Integrity)
            }
            val end = GgufEnd.entries.getOrNull(result.status) ?: GgufEnd.Error
            val decoded = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(result.output)).toString() }.getOrNull()
            val text = if (generation.strict && !generation.measureOnly) decoded?.let(output::finish) else decoded
            val invalid = text == null
            val checkedEnd = if (invalid && end == GgufEnd.Complete) GgufEnd.Error else end
            val checkedText = if (generation.strict && invalid) "" else text ?: Utf8Preview.completePrefix(result.output)
            return GgufResult(checkedEnd, checkedText, result.sourceTokens, result.promptTokens, result.generatedTokens,
                result.prefillMicros, result.firstMicros, result.totalMicros, verification, loading,
                local?.takeIf { checkedEnd == GgufEnd.Complete }?.let { VerifiedGgufFile(it, identity) })
        } finally {
            if (input is Input.Local) descriptor.close()
        }
    }

    private fun retire() {
        val retired = synchronized(lock) { handle.also { handle = 0L; loaded = null } }
        if (retired != 0L) native?.destroy(retired)
    }

    private fun cancel(request: Request) {
        synchronized(lock) {
            request.cancelled.set(true)
            if (active === request && handle != 0L) native?.cancel(handle)
        }
    }
    fun cancel() { synchronized(lock) { active?.let(::cancel) } }

    /** Await this before starting CPU-heavy ASR or replacing a model file. Never blocks the UI thread. */
    suspend fun release() {
        cancel()
        afterCurrentWork(::retire)
    }

    suspend fun awaitIdle() = afterCurrentWork {}

    private suspend fun afterCurrentWork(action: () -> Unit) {
        suspendCancellableCoroutine { continuation ->
            try { owner.execute {
                action()
                if (continuation.isActive) continuation.resume(Unit)
            } } catch (_: RejectedExecutionException) { if (continuation.isActive) continuation.resume(Unit) }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true; active?.let(::cancel)
            owner.execute {
                retire()
            }
            owner.shutdown()
        }
    }
}

internal class RefinementOutput(private val literals: Map<String, String> = emptyMap()) {
    private fun hasControl(text: String): Boolean = '\uFFFD' in text || markers.any(text::contains)

    fun preview(text: String): String? {
        if (hasControl(text)) return null
        val possibleMarker = (markers + literals.keys).maxOf { marker ->
            (minOf(text.length, marker.length - 1) downTo 1)
                .firstOrNull { text.endsWith(marker.take(it)) } ?: 0
        }
        return restore(text.dropLast(possibleMarker))?.takeIf(String::isNotEmpty)
    }

    fun finish(text: String): String? {
        if (hasControl(text)) return null
        if (literals.keys.any { marker ->
                val index = text.indexOf(marker)
                index < 0 || text.indexOf(marker, index + marker.length) >= 0
            }) return null
        return restore(text)
    }

    private fun restore(text: String): String? {
        if (literals.isEmpty()) return text
        val prefix = literals.keys.first().substringBeforeLast(':') + ':'
        val result = StringBuilder(text.length)
        var consumed = 0
        for (match in placeholder.findAll(text)) {
            if (!match.value.startsWith(prefix)) continue
            if (text.indexOf(prefix, consumed) != match.range.first) return null
            result.append(text, consumed, match.range.first)
            result.append(literals[match.value] ?: return null)
            consumed = match.range.last + 1
        }
        if (text.indexOf(prefix, consumed) >= 0) return null
        return result.append(text, consumed, text.length).toString()
    }

    companion object {
        private val markers = listOf("<think>", "</think>", "<tool_call>", "</tool_call>",
            "<tool_response>", "</tool_response>", "<|", "<｜")
        private val placeholder = Regex("\\[SAYIN_LITERAL[0-9]*:[0-9]+\\]")
        private val tagBody = "(?:/?(?:think|tool_call|tool_response)|[|｜][^<>\r\n]*?[|｜])"
        private val literalTag = Regex("<$tagBody>|&lt;$tagBody&gt;")

        fun protect(system: String, user: String): Pair<String, Map<String, String>> {
            if (!literalTag.containsMatchIn(user)) return user to emptyMap()
            var prefix = "[SAYIN_LITERAL:"
            var suffix = 1
            while (prefix in user || prefix in system) prefix = "[SAYIN_LITERAL${suffix++}:"
            val literals = linkedMapOf<String, String>()
            val encoded = literalTag.replace(user) { tag ->
                val marker = "$prefix${literals.size + 1}]"
                literals[marker] = tag.value
                marker
            }
            return encoded to literals
        }
    }
}

internal object Utf8Preview {
    /** Token boundaries need not be Unicode boundaries; withhold an incomplete final code point. */
    fun completePrefix(bytes: ByteArray): String {
        var end = bytes.size
        if (end > 0) {
            var lead = end - 1
            while (lead >= 0 && bytes[lead].toInt() and 0xc0 == 0x80) lead--
            if (lead >= 0) {
                val b = bytes[lead].toInt() and 0xff
                val size = when { b < 0x80 -> 1; b and 0xe0 == 0xc0 -> 2; b and 0xf0 == 0xe0 -> 3; b and 0xf8 == 0xf0 -> 4; else -> 1 }
                if (end - lead < size) end = lead
            }
        }
        return String(bytes, 0, end, Charsets.UTF_8)
    }
}
