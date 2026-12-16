package seeyuer.sayin.asr

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import org.json.JSONObject
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.data.normalizedText

/**
 * Debug-only, opt-in record of the text the punctuation stage receives, for Model-Training/punc_v2.
 *
 * Keep sent text separate from the pre-punctuation inputs so blind annotation never reads model output.
 * Both logs require the opt-in flag in no_backup. Release builds never construct this recorder.
 */
internal class PunctuationInputCapture(
    directory: File,
    private val writer: Executor = Executors.newSingleThreadExecutor(),
) {
    private val flag = File(directory, FLAG)
    private val log = File(directory, LOG)
    private val sent = File(directory, SENT)
    // Only accessed on the serial writer. A session number is unique within one SpeechRecognition instance.
    private var lastWritten: Pair<Long, String>? = null

    fun record(session: Long, engine: String, raw: String, polished: String) {
        val at = System.currentTimeMillis()
        writer.execute {
            lastWritten = null
            if (!flag.isFile || polished.isBlank()) return@execute
            val id = UUID.randomUUID().toString()
            val row = JSONObject().put("at", at).put("id", id).put("engine", engine)
                .put("raw", raw).put("polished", polished)
            if (append(log, row)) lastWritten = session to id
        }
    }

    fun recordSent(session: Long, text: String) {
        val at = System.currentTimeMillis()
        writer.execute {
            val (_, id) = lastWritten?.takeIf { it.first == session } ?: return@execute
            lastWritten = null
            if (!flag.isFile || !log.isFile) return@execute
            val payload = runCatching { normalizedText(text) }.getOrNull() ?: return@execute
            append(sent, JSONObject().put("at", at).put("id", id).put("sent", payload))
        }
    }

    private fun append(file: File, row: JSONObject): Boolean = try {
        file.appendText(row.toString() + "\n")
        true
    } catch (error: IOException) {
        Log.w("SayInAsr", "Punctuation capture write failed", error)
        false
    }

    companion object {
        const val FLAG = "punc-capture.enabled"
        const val LOG = "punc-capture.jsonl"
        const val SENT = "punc-sent.jsonl"

        fun forBuild(context: Context): PunctuationInputCapture? =
            if (BuildConfig.DEBUG) PunctuationInputCapture(context.applicationContext.noBackupFilesDir) else null
    }
}
