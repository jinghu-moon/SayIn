package seeyuer.sayin.asr

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import org.json.JSONObject
import seeyuer.sayin.BuildConfig

/**
 * Debug-only, opt-in record of the text the punctuation stage receives, for Model-Training/punc_v2.
 *
 * Writes nothing unless `no_backup/punc-capture.enabled` exists (created with `adb shell run-as`). Each local
 * final appends `{at, raw, polished}` to `no_backup/punc-capture.jsonl` inside the app sandbox; `polished` is
 * exactly the input of PunctuationRestorer. Release builds never construct it.
 */
internal class PunctuationInputCapture(
    directory: File,
    private val writer: Executor = Executors.newSingleThreadExecutor(),
) {
    private val flag = File(directory, FLAG)
    private val log = File(directory, LOG)

    fun record(raw: String, polished: String) {
        val at = System.currentTimeMillis()
        writer.execute {
            if (!flag.exists()) return@execute
            try {
                log.appendText(JSONObject().put("at", at).put("raw", raw).put("polished", polished).toString() + "\n")
            } catch (error: IOException) {
                Log.w("SayInAsr", "Punctuation capture write failed", error)
            }
        }
    }

    companion object {
        const val FLAG = "punc-capture.enabled"
        const val LOG = "punc-capture.jsonl"

        fun forBuild(context: Context): ((String, String) -> Unit)? =
            if (BuildConfig.DEBUG) PunctuationInputCapture(context.applicationContext.noBackupFilesDir)::record else null
    }
}
