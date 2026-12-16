package seeyuer.sayin.asr

import android.content.Context
import android.util.Log
import java.io.Closeable
import java.security.MessageDigest
import org.json.JSONArray

/**
 * Inserts ，。？ into a final transcript with the two bundled students (Model-Training/punc_v2).
 * Short input uses the 12-layer ELECTRA, longer input the L1 MiniRBT-H256. The split is a verified
 * numerical contract, not a speed optimisation: see docs/122 §5. Only gaps are labelled, so existing
 * characters, spaces and punctuation are kept verbatim. Thread-confined.
 */
internal class PunctuationRestorer(private val context: Context) : Closeable {
    private val models = arrayOfNulls<PunctuationModel>(BRANCHES)
    private val failed = BooleanArray(BRANCHES)
    private val sessions = ArrayList<PunctuationOnnx.Session>(BRANCHES)

    /** Loads the branch short input needs; the long branch stays lazy until a long input arrives. */
    fun prepare() {
        load(SHORT)
    }

    fun restore(text: String): String {
        if (text.length > MAX_INPUT_CHARS) return text
        val current = load(branch(text.codePointCount(0, text.length))) ?: return text
        return runCatching { current.punctuate(text) }.getOrElse {
            Log.w("SayInAsr", "Punctuation failed", it)
            text
        }
    }

    private fun load(branch: Int): PunctuationModel? {
        models[branch]?.let { return it }
        if (failed[branch]) return null
        return runCatching { create(branch) }.getOrElse {
            failed[branch] = true
            Log.w("SayInAsr", "Punctuation model unavailable: ${ASSETS[branch]}", it)
            null
        }
    }

    private fun create(branch: Int): PunctuationModel {
        val assets = context.applicationContext.assets
        val vocab = assets.open("$DIRECTORY/vocab.txt").use { it.readBytes() }
        val created = PunctuationOnnx.Session(assets.open("$DIRECTORY/${ASSETS[branch]}").use { it.readBytes() }, THREADS)
        try {
            fun meta(key: String) = checkNotNull(created.metadata("sayin.punc.$key")) { "Punctuation model lacks $key" }
            check(meta("labels") == "KEEP,COMMA,PERIOD,QUESTION") { "Unexpected punctuation labels" }
            check(meta("max_input_utf16").toInt() == MAX_INPUT_CHARS) { "Unexpected punctuation input limit" }
            check(meta("vocab_sha256") == sha256(vocab)) { "Punctuation vocabulary does not match the model" }
            val six = JSONArray(meta("bias")).let { array -> List(array.length()) { array.getDouble(it).toFloat() } }
            val model = PunctuationModel(
                PunctuationTokenizer.load(vocab.toString(Charsets.UTF_8).lineSequence()),
                PunctuationBias.fromSix(six),
                maxTokens = meta("max_tokens").toInt(),
                forward = created::run,
            )
            sessions += created
            return model.also { models[branch] = it }
        } catch (error: Throwable) {
            created.close()
            throw error
        }
    }

    override fun close() {
        models.fill(null)
        sessions.forEach { it.close() }
        sessions.clear()
    }

    companion object {
        const val MAX_INPUT_CHARS = 512

        /** Verified bound for ELECTRA: ≤128 code points keeps every audited row inside the 1.0 logit limit. */
        const val SHORT_MAX_CODE_POINTS = 128
        private const val DIRECTORY = "punctuation"
        private const val THREADS = 2
        private const val SHORT = 0
        private const val LONG = 1
        private const val BRANCHES = 2
        private val ASSETS = arrayOf("punc-l1-electra.int8.onnx", "punc-l1.int8.onnx")

        /** [SHORT] for ELECTRA, [LONG] for the L1 fallback. */
        internal fun branch(codePoints: Int) = if (codePoints <= SHORT_MAX_CODE_POINTS) SHORT else LONG

        private fun sha256(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Tokenizes, runs [forward] (`[CLS] tokens [SEP]` ids → `tokens × 4` logits) over windows, and decodes gaps. */
internal class PunctuationModel(
    private val tokenizer: PunctuationTokenizer,
    private val bias: PunctuationBias,
    maxTokens: Int,
    private val forward: (LongArray) -> FloatArray,
) {
    private val width = maxTokens - 2

    fun punctuate(text: String): String {
        val cps = text.codePoints().toArray()
        val terminal = PunctuationGaps.terminalGap(cps)
        if (terminal < 0) return text
        val legal = PunctuationGaps.legalMask(text, cps)
        return PunctuationGaps.apply(cps, PunctuationGaps.decode(gapLogits(cps), legal, terminal, bias))
    }

    /** Per-gap logits; gaps no token ends on keep the KEEP row `[0, -1e4, -1e4, -1e4]`. */
    fun gapLogits(cps: IntArray): FloatArray {
        val out = FloatArray(cps.size * PunctuationGaps.CLASSES)
        for (g in cps.indices) for (k in 1 until PunctuationGaps.CLASSES) out[g * PunctuationGaps.CLASSES + k] = -1e4f
        val encoding = tokenizer.encode(cps)
        val n = encoding.ids.size
        for ((start, owned) in PunctuationGaps.windows(n, width)) {
            val length = minOf(width, n)
            val ids = LongArray(length + 2)
            ids[0] = tokenizer.cls.toLong()
            for (t in 0 until length) ids[t + 1] = encoding.ids[start + t].toLong()
            ids[length + 1] = tokenizer.sep.toLong()
            val logits = forward(ids)
            check(logits.size == ids.size * PunctuationGaps.CLASSES) { "Unexpected punctuation output size" }
            for (j in owned) {
                val gap = encoding.gaps[j]
                if (gap < 0) continue
                logits.copyInto(out, gap * PunctuationGaps.CLASSES, (j - start + 1) * PunctuationGaps.CLASSES,
                    (j - start + 2) * PunctuationGaps.CLASSES)
            }
        }
        return out
    }
}

/** Minimal ONNX Runtime binding over the `libonnxruntime.so` shipped with sherpa-onnx. */
internal object PunctuationOnnx {
    init {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("sayin_punctuation")
    }

    class Session(model: ByteArray, threads: Int) : Closeable {
        private var handle = create(model, threads)

        fun metadata(key: String): String? = metadata(live(), key)

        /** `input_ids` `[1, T]` → `logits` `[1, T, 4]`, flattened. */
        fun run(ids: LongArray): FloatArray = run(live(), ids)

        private fun live() = handle.also { check(it != 0L) { "Punctuation session is closed" } }

        override fun close() {
            if (handle != 0L) release(handle)
            handle = 0L
        }
    }

    external fun create(model: ByteArray, threads: Int): Long
    external fun metadata(handle: Long, key: String): String?
    external fun run(handle: Long, ids: LongArray): FloatArray
    external fun release(handle: Long)
}
