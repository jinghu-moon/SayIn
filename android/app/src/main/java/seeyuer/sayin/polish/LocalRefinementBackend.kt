package seeyuer.sayin.polish

import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import seeyuer.sayin.translation.GgufEnd
import seeyuer.sayin.translation.GgufProgress
import seeyuer.sayin.translation.RefinementModel
import seeyuer.sayin.translation.SerialGguf
import seeyuer.sayin.translation.VerifiedGgufFile

internal class LocalRefinementBackend(
    private val engine: SerialGguf,
    private val model: RefinementModel,
    private val file: File,
    private val prepareMemory: suspend () -> Unit,
    private val onProgress: (GgufProgress) -> Unit,
) : RefinementBackend {
    private var verifiedFile: VerifiedGgufFile? = null

    fun matchesLoadedFile() = verifiedFile?.isCurrent() == true

    override suspend fun run(
        request: RefinementRequest,
        cancellation: RefinementCancellation,
        onPreview: (String) -> Unit,
    ): RefinementResult = coroutineScope {
        val started = SystemClock.elapsedRealtime()
        val generation = async(start = CoroutineStart.LAZY) {
            try {
                prepareMemory()
                val messages = request.messages
                val outputLimit = (request.original.codePointCount(0, request.original.length) * 2).coerceIn(128, 1024)
                engine.generate(file, model.artifact, model.request(messages.system, messages.user, outputLimit),
                    onProgress = onProgress,
                    onPartial = { if (request.streaming) onPreview(request.preview(it)) })
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { engine.awaitIdle() }
                throw cancelled
            }
        }
        if (!cancellation.attach { generation.cancel() }) generation.cancel()
        val result = generation.await()
        verifiedFile = result.verifiedFile
        when (result.end) {
            GgufEnd.Complete -> request.validate(result.text, SystemClock.elapsedRealtime() - started)
            GgufEnd.Cancelled, GgufEnd.Error -> RefinementResult.Failed(PolishFailure.InvalidResponse)
            GgufEnd.Truncated -> RefinementResult.Failed(PolishFailure.Truncated)
            GgufEnd.InputTooLong -> RefinementResult.Failed(PolishFailure.InputTooLong)
            GgufEnd.Timeout -> RefinementResult.Failed(PolishFailure.Timeout)
            GgufEnd.ModelMissing, GgufEnd.Integrity -> RefinementResult.Failed(PolishFailure.ModelUnavailable)
        }
    }
}
