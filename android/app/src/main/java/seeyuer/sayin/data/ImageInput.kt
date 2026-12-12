package seeyuer.sayin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.render.ImageBakePipeline
import seeyuer.sayin.imageeditor.render.ImageFormat

internal enum class ImageIssue { INVALID, SELECTION_LIMIT, NOT_READY, NOT_SUPPORTED, BATCH_NOT_SUPPORTED, CONNECTION, STORAGE, QUOTA, UPLOAD_LIMIT, CANCELLED }

/** A committed input spends the image intention: the next open starts from the picker. Cancelled,
 * failed and uncertain inputs keep the prepared image so the user can retry or inspect it. */
private const val IMAGE_CONSUMED_STATE = "injected"

internal const val MAX_IMAGE_BATCH_SIZE = 10
internal data class QueuedImage(
    val uri: Uri,
    val quarterTurns: Int = 0,
    val editSpec: ImageEditSpec? = null,
)
internal data class ImageBatchProgress(
    val total: Int,
    val sent: Int = 0,
    val active: Boolean = false,
    val stopped: Boolean = false,
    val queued: List<QueuedImage> = emptyList(),
    val savedPaths: Int = 0,
    val copyingPaths: Boolean = false,
    val pathsCopied: Boolean = false,
)

internal sealed interface ImageSelectionChange {
    data class Add(val images: List<Uri>) : ImageSelectionChange
    data class Replace(val image: Uri) : ImageSelectionChange
    data class Remove(val page: Int) : ImageSelectionChange
    data class Rotate(val page: Int, val quarterTurns: Int) : ImageSelectionChange
    data class Edit(val page: Int, val spec: ImageEditSpec) : ImageSelectionChange
}

internal data class LocalImageDraft(
    val image: ImageReference,
    val preview: ByteArray,
    val editSource: ImageReference? = null,
    val editSpec: ImageEditSpec? = null,
)
internal sealed interface ImageEvent {
    data class Select(val images: List<Uri>) : ImageEvent
    data class ChangeSelection(
        val resourceId: String, val queued: List<QueuedImage>, val change: ImageSelectionChange,
        val completion: CompletableDeferred<ImageIssue?>? = null,
    ) : ImageEvent
    data class Prepared(
        val ticket: Long, val host: PairedHost, val image: ImageReference, val preview: ByteArray,
        val newQueue: List<QueuedImage>?,
        val editSource: ImageReference? = null, val editSpec: ImageEditSpec? = null,
        val ownsEditSource: Boolean = false,
    ) : ImageEvent
    data class PreparationFailed(val ticket: Long) : ImageEvent
    data class Send(val resource: String, val reception: ReceptionScope?) : ImageEvent
    data class Ready(val run: ImageRun, val image: ImageReference) : ImageEvent
    data class Failed(val run: ImageRun, val issue: ImageIssue = ImageIssue.CONNECTION) : ImageEvent
    data class CopyTimedOut(val key: OutboxKey) : ImageEvent
    data object StorageFailed : ImageEvent
    data object Cancel : ImageEvent
    data object Clear : ImageEvent
}
internal class ImageRun(val item: OutboxItem, val reception: ReceptionScope, val transfer: ImageTransfer, val active: AtomicBoolean) {
    var job: Job? = null
    var submitted = false
    fun stop() { active.set(false); transfer.close(); job?.cancel() }
}

/** Uses the repository's existing actor for all DB/reference/intent mutations.
 * Only bounded bitmap/file and socket work is delegated to child jobs. */
internal class ImageInput(
    private val app: Context,
    private val store: ProtectedStore,
    private val dao: OutboxDao,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<ClientState>,
    private val host: () -> PairedHost?,
    private val client: () -> HostClient?,
    private val session: () -> String?,
    private val emit: (ImageEvent) -> Boolean,
    private val submit: suspend (OutboxItem) -> Unit,
    private val storageFailure: () -> Unit,
    private val timing: ((String, Long) -> Unit)?,
    private val registration: ((ImageReference, Long) -> Unit)?,
) {
    private val files = ImageFiles(imageStorageDirectory(app), store)
    private val preparationLimit = Semaphore(1)
    private var preparation: Job? = null
    private var editCompletion: CompletableDeferred<ImageIssue?>? = null
    private var ticket = 0L
    private var binding: String? = null
    private var supportsPathBatch = false
    private var run: ImageRun? = null
    private val remainingImages = ArrayDeque<QueuedImage>()
    private data class Batch(val id: String, val session: String, val reception: ReceptionScope) {
        fun descriptor() = JSONObject().put("id", id).put("session", session)
            .put("revision", checkNotNull(reception.revision))
    }
    private var batch: Batch? = null
    private var copyRequest: OutboxKey? = null
    private var copyDeadline: Job? = null

    suspend fun open() {
        files.cleanOrphans(dao.imageResources().toSet())
        loadDraft()
    }
    suspend fun hostChanged() {
        cancelPreparation()
        stopBatch()
        interrupt()
        releaseEditSource(state.value.imageDraft)
        loadDraft()
        state.update { it.copy(imageBatch = null) }
    }
    private suspend fun loadDraft() {
        val saved = host()
        var draft = saved?.let { dao.imageDraft(it.hostId, it.deviceId) }
        // A finished request must not resurface as the next upload. The resource row is retained
        // for history, but the input draft is single-use.
        if (saved != null && draft != null) {
            val request = dao.imageRequest(saved.hostId, saved.deviceId, draft.resourceId)
            if (request != null && request.payload == null && request.state == IMAGE_CONSUMED_STATE) {
                dao.deleteImageDraft(saved.hostId, saved.deviceId)
                if (!dao.imageReferenced(draft.resourceId)) files.remove(draft.resourceId)
                draft = null
            }
        }
        val displayed = if (saved != null && draft != null) {
            val image = decodeReference(draft)
            require(image.resourceId == draft.resourceId)
            val bytes = files.read(saved.hostId, saved.deviceId, image)
            try { LocalImageDraft(image, preview(bytes)) } finally { bytes.fill(0) }
        } else null
        state.update { it.copy(imageDraft = displayed) }
    }
    fun welcome(value: JSONObject) {
        binding = null
        val capabilities = value.getJSONArray("capabilities")
        val supported = (0 until capabilities.length()).any { capabilities.getString(it) == "image" }
        supportsPathBatch = (0 until capabilities.length()).any { capabilities.getString(it) == "image_path_batch" }
        if (supported) {
            val channel = value.getJSONObject("image")
            require(channel.getString("path") == "/sayin/v3/images" && channel.getInt("max_image_bytes") == MAX_IMAGE_BYTES &&
                channel.getInt("max_pixels") == MAX_IMAGE_PIXELS.toInt() && channel.getInt("max_side") == MAX_IMAGE_SIDE && channel.getInt("chunk_bytes") == IMAGE_CHUNK_BYTES)
            binding = channel.getString("binding").also { require(decode(it).size == 32) }
        }
        state.update { it.copy(imageSupported = supported) }
    }
    fun invalidate() {
        binding = null
        supportsPathBatch = false
        interrupt()
        state.update { it.copy(imageSupported = false) }
    }
    fun interrupt() {
        if (batch != null) stopBatch(ImageIssue.CONNECTION)
        run?.let { it.stop(); emit(ImageEvent.Failed(it)) }
    }
    fun scopeChanged() {
        if (batch?.let { it.reception != state.value.receptionScope || it.session != session() } == true) {
            stopBatch(ImageIssue.NOT_READY)
        }
        val current = run ?: return
        if (state.value.receptionScope != current.reception) { current.stop(); emit(ImageEvent.Failed(current)) }
    }
    fun close() { editCompletion?.complete(ImageIssue.CANCELLED); preparation?.cancel(); run?.stop(); copyDeadline?.cancel() }

    suspend fun handle(event: ImageEvent) {
        when (event) {
            is ImageEvent.Select -> select(event.images)
            is ImageEvent.ChangeSelection -> changeSelection(event)
            is ImageEvent.Prepared -> prepared(event)
            is ImageEvent.PreparationFailed -> if (event.ticket == ticket) {
                preparation = null
                state.update { it.copy(imagePreparing = false, imageIssue = ImageIssue.INVALID) }
                editCompletion?.complete(ImageIssue.INVALID)
                editCompletion = null
                if (batch != null) finishBatch(ImageIssue.INVALID)
            }
            is ImageEvent.Send -> if (batch == null) send(event)
            is ImageEvent.Ready -> ready(event)
            is ImageEvent.Failed -> failed(event.run, event.issue)
            is ImageEvent.CopyTimedOut -> if (copyRequest == event.key) stopBatch(ImageIssue.CONNECTION)
            ImageEvent.StorageFailed -> { stopBatch(); run?.stop(); storageFailure() }
            ImageEvent.Cancel -> {
                cancelPreparation()
                if (batch != null) stopBatch(ImageIssue.CANCELLED)
                run?.let { current -> if (!current.submitted) failed(current, ImageIssue.CANCELLED) }
            }
            ImageEvent.Clear -> {
                cancelPreparation()
                stopBatch()
                run?.let { failed(it, ImageIssue.CANCELLED) }
                clearSelection()
            }
        }
    }
    private fun cancelPreparation() {
        ticket++
        preparation?.cancel()
        preparation = null
        editCompletion?.complete(ImageIssue.CANCELLED)
        editCompletion = null
        state.update { it.copy(imagePreparing = false) }
    }

    private fun stopBatch(issue: ImageIssue? = null) {
        val progress = state.value.imageBatch ?: return
        if (!progress.active && (progress.sent == progress.total || progress.stopped)) return
        clearBatchIntent()
        remainingImages.clear()
        if (progress.active) cancelPreparation()
        state.update {
            it.copy(imageBatch = progress.copy(active = false, stopped = true, queued = emptyList(), copyingPaths = false),
                imageIssue = issue ?: it.imageIssue)
        }
    }

    private fun clearBatchIntent() {
        batch = null
        copyRequest = null
        copyDeadline?.cancel()
        copyDeadline = null
    }

    private fun select(images: List<Uri>) {
        if (run != null || state.value.imageBatch?.active == true || images.isEmpty()) return
        if (images.size > MAX_IMAGE_BATCH_SIZE) { issue(ImageIssue.SELECTION_LIMIT); return }
        val saved = host() ?: return
        prepare(QueuedImage(images.first()), saved, images.drop(1).map { QueuedImage(it) })
    }

    private suspend fun changeSelection(event: ImageEvent.ChangeSelection) {
        val current = state.value
        val image = current.imageDraft?.image
        val saved = host()
        if (run != null || batch != null || current.imagePreparing || !current.storageHealthy ||
            image == null || saved == null || image.resourceId != event.resourceId ||
            current.imageBatch?.queued.orEmpty() != event.queued) {
            event.completion?.complete(if (current.storageHealthy) ImageIssue.NOT_READY else ImageIssue.STORAGE)
            return
        }
        val queued = event.queued
        when (val change = event.change) {
            is ImageSelectionChange.Add -> {
                if (change.images.size > MAX_IMAGE_BATCH_SIZE - 1 - queued.size) {
                    issue(ImageIssue.SELECTION_LIMIT)
                } else if (change.images.isNotEmpty()) {
                    updateQueue(queued + change.images.map { QueuedImage(it) })
                }
            }
            is ImageSelectionChange.Replace -> if (queued.isEmpty()) prepare(QueuedImage(change.image), saved, emptyList())
            is ImageSelectionChange.Remove -> when (change.page) {
                0 -> if (queued.isEmpty()) clearSelection() else prepare(queued.first(), saved, queued.drop(1))
                in 1..queued.size -> updateQueue(queued.toMutableList().apply { removeAt(change.page - 1) })
            }
            is ImageSelectionChange.Rotate -> {
                if (change.quarterTurns !in 1..3) return
                if (change.page == 0) {
                    prepare(saved, queued, change.quarterTurns, { files.read(saved.hostId, saved.deviceId, image) })
                } else if (change.page in 1..queued.size) {
                    updateQueue(queued.toMutableList().apply {
                        val index = change.page - 1
                        this[index] = this[index].copy(quarterTurns = (this[index].quarterTurns + change.quarterTurns) % 4)
                    })
                }
            }
            is ImageSelectionChange.Edit -> {
                if (change.page == 0) {
                    val source = current.imageDraft.editSource ?: image
                    editCompletion = event.completion
                    prepare(saved, queued, 0, { files.read(saved.hostId, saved.deviceId, source) }, change.spec,
                        existingEditSource = source)
                } else if (change.page in 1..queued.size) {
                    updateQueue(queued.toMutableList().apply {
                        val index = change.page - 1
                        this[index] = this[index].copy(editSpec = change.spec)
                    })
                    event.completion?.complete(null)
                } else {
                    event.completion?.complete(ImageIssue.INVALID)
                }
            }
        }
    }

    private suspend fun clearSelection() {
        val oldDraft = state.value.imageDraft
        host()?.let { saved ->
            val previous = dao.imageDraft(saved.hostId, saved.deviceId)
            dao.deleteImageDraft(saved.hostId, saved.deviceId)
            if (previous != null && !dao.imageReferenced(previous.resourceId)) files.remove(previous.resourceId)
        }
        updateQueue(emptyList()) { it.copy(imageDraft = null, imagePreparing = false, imageRequest = null) }
        releaseEditSource(oldDraft)
    }

    private suspend fun releaseEditSource(draft: LocalImageDraft?, retained: ImageReference? = null) {
        val source = draft?.editSource ?: return
        if (source.resourceId != retained?.resourceId && !dao.imageReferenced(source.resourceId)) {
            files.remove(source.resourceId)
        }
    }

    private fun updateQueue(queued: List<QueuedImage>, update: (ClientState) -> ClientState = { it }) {
        remainingImages.clear()
        remainingImages.addAll(queued)
        state.update {
            update(it).copy(
                imageBatch = if (queued.isEmpty()) null else ImageBatchProgress(queued.size + 1, queued = queued),
                imageIssue = null,
            )
        }
    }

    private fun prepare(source: QueuedImage, saved: PairedHost, newQueue: List<QueuedImage>? = null) =
        prepare(saved, newQueue, source.quarterTurns, {
            require(source.uri.scheme == "content")
            requireNotNull(app.contentResolver.openInputStream(source.uri)).use { boundedImageRead(it) }
        }, source.editSpec)

    private fun prepare(
        saved: PairedHost,
        newQueue: List<QueuedImage>?,
        quarterTurns: Int,
        read: () -> ByteArray,
        editSpec: ImageEditSpec? = null,
        existingEditSource: ImageReference? = null,
    ) {
        val owner = ++ticket
        preparation?.cancel()
        state.update { it.copy(imagePreparing = true, imageIssue = null, imageRequest = null) }
        preparation = scope.launch { preparationLimit.withPermit {
            var image: ImageReference? = null
            var newEditSource: ImageReference? = null
            var transferred = false
            try {
                val source = measureImageStage(timing, "source_read", read)
                try {
                    val prepared = if (editSpec == null) prepareMobileImage(source, timing, quarterTurns) else {
                        val normalized = if (existingEditSource == null) prepareMobileImage(source, timing, quarterTurns) else null
                        try {
                            val originalBytes = normalized?.bytes ?: source
                            val mime = inspectImageContainer(originalBytes)
                            if (normalized != null) {
                                newEditSource = files.write(saved.hostId, saved.deviceId, normalized.metadata, originalBytes, timing)
                            }
                            val format = if (mime == ImageMime.PNG) ImageFormat.PNG else ImageFormat.JPEG
                            val baked = ImageBakePipeline.bakeForSend(originalBytes, format, editSpec)
                            PreparedMobileImage(
                                ImageMetadata(baked.bytes.size, mime, baked.width, baked.height, imageDigest(baked.bytes)),
                                baked.bytes,
                            )
                        } finally { normalized?.close() }
                    }
                    prepared.use {
                        currentCoroutineContext().ensureActive()
                        val thumbnail = measureImageStage(timing, "thumbnail") { preview(prepared.bytes) }
                        image = measureImageStage(timing, "encrypt_and_sync") {
                            files.write(saved.hostId, saved.deviceId, prepared.metadata, prepared.bytes, timing)
                        }
                        currentCoroutineContext().ensureActive()
                        transferred = emit(ImageEvent.Prepared(owner, saved, checkNotNull(image), thumbnail, newQueue,
                            existingEditSource ?: newEditSource, editSpec, newEditSource != null))
                    }
                } finally { source.fill(0) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { emit(ImageEvent.PreparationFailed(owner)) }
            finally {
                if (!transferred) {
                    image?.let { files.remove(it.resourceId) }
                    newEditSource?.let { files.remove(it.resourceId) }
                }
            }
        } }
    }
    private suspend fun prepared(event: ImageEvent.Prepared) {
        if (event.ticket != ticket || host()?.hostId != event.host.hostId || host()?.deviceId != event.host.deviceId) {
            files.remove(event.image.resourceId)
            if (event.ownsEditSource) event.editSource?.let { files.remove(it.resourceId) }
            if (event.ticket == ticket) {
                editCompletion?.complete(ImageIssue.CANCELLED)
                editCompletion = null
            }
            return
        }
        val oldDraft = state.value.imageDraft
        val previous = dao.imageDraft(event.host.hostId, event.host.deviceId)
        try {
            dao.saveImageDraft(ImageDraftEntity(event.host.hostId, event.host.deviceId, event.image.resourceId,
                store.encrypt(event.host.hostId, event.host.pairId, event.image.json().toString().toByteArray()), System.currentTimeMillis()))
            if (previous != null && previous.resourceId != event.editSource?.resourceId &&
                !dao.imageReferenced(previous.resourceId)) files.remove(previous.resourceId)
        } catch (_: Exception) {
            if (!dao.imageReferenced(event.image.resourceId)) files.remove(event.image.resourceId)
            if (event.ownsEditSource) event.editSource?.let { files.remove(it.resourceId) }
            editCompletion?.complete(ImageIssue.STORAGE)
            editCompletion = null
            storageFailure(); return
        }
        releaseEditSource(oldDraft, event.editSource)
        preparation = null
        val install: (ClientState) -> ClientState = {
            it.copy(imageDraft = LocalImageDraft(event.image, event.preview, event.editSource, event.editSpec),
                imagePreparing = false, imageIssue = null)
        }
        if (event.newQueue != null) updateQueue(event.newQueue, install) else state.update(install)
        editCompletion?.complete(null)
        editCompletion = null
        val authorized = batch?.reception
        if (authorized != null) send(ImageEvent.Send(event.image.resourceId, authorized))
    }
    private suspend fun send(event: ImageEvent.Send) {
        if (run != null || state.value.imagePreparing) return
        val saved = host() ?: run { issue(ImageIssue.NOT_READY); return }
        val draft = state.value.imageDraft ?: run { issue(ImageIssue.NOT_READY); return }
        if (event.reception == null || state.value.receptionScope != event.reception || draft.image.resourceId != event.resource) { issue(ImageIssue.NOT_READY); return }
        val token = binding ?: run { issue(ImageIssue.NOT_SUPPORTED); return }
        val transport = client() ?: run { issue(ImageIssue.NOT_READY); return }
        val sessionId = session() ?: run { issue(ImageIssue.NOT_READY); return }
        val selection = state.value.imageBatch?.takeIf { it.queued.isNotEmpty() }
        if (selection != null && !supportsPathBatch) { issue(ImageIssue.BATCH_NOT_SUPPORTED); return }
        if (!dao.canEnqueue(saved.hostId, saved.deviceId, 0) ||
            dao.pendingImagesFor(saved.hostId, saved.deviceId) >= 1 ||
            dao.pendingImagesForHost(saved.hostId) >= 2 ||
            dao.pendingImageBytesForHost(saved.hostId).toLong() + draft.image.metadata.bytes > 2L * MAX_IMAGE_BYTES) { issue(ImageIssue.QUOTA); return }
        val item = OutboxItem(UUID.randomUUID().toString(), saved.hostId, saved.deviceId, event.reception.target,
            store.encrypt(saved.hostId, saved.pairId, JSONObject().put("kind", "image_pending").toString().toByteArray()), 0, "uploading", null, null, System.currentTimeMillis(),
            kind = "image", imageResource = draft.image.resourceId,
            imageReference = store.encrypt(saved.hostId, saved.pairId, draft.image.json().toString().toByteArray()), imageByteCount = draft.image.metadata.bytes)
        try { cleanup(dao.enqueue(item)) } catch (_: Exception) { storageFailure(); return }
        if (selection != null) {
            batch = Batch(item.id, sessionId, event.reception)
            state.update { it.copy(imageBatch = selection.copy(active = true, queued = emptyList())) }
        }
        val active = AtomicBoolean(true)
        val transfer = ImageTransfer(transport::openImages, saved.hostId, saved.deviceId, sessionId, token, event.reception,
            { active.get() && state.value.receptionScope == event.reception })
        val current = ImageRun(item, event.reception, transfer, active)
        run = current
        state.update { it.copy(imageBusy = true, imageSubmitted = false, imageProgress = 0, imageIssue = null, imageRequest = item.key) }
        current.job = scope.launch {
            try {
                val bytes = try { files.read(saved.hostId, saved.deviceId, draft.image) }
                    catch (error: Exception) { emit(ImageEvent.StorageFailed); throw error }
                val image = try { transfer.upload(draft.image.metadata, bytes) { received ->
                    state.update { if (it.imageRequest == item.key && it.imageBusy) it.copy(imageProgress = received) else it }
                } } finally { bytes.fill(0) }
                registration?.invoke(image, SystemClock.elapsedRealtimeNanos())
                if (!emit(ImageEvent.Ready(current, image))) current.stop()
            } catch (cancel: CancellationException) { active.set(false); current.stop(); throw cancel }
            catch (error: Exception) {
                current.stop()
                emit(ImageEvent.Failed(current, if (error is ImageUploadLimit) ImageIssue.UPLOAD_LIMIT else ImageIssue.CONNECTION))
            }
        }
    }
    private suspend fun ready(event: ImageEvent.Ready) {
        val current = event.run
        if (run !== current || !current.active.get() || state.value.receptionScope != current.reception) { failed(current, ImageIssue.NOT_READY); return }
        val operation = JSONObject().put("kind", "image").put("image", event.image.json())
        batch?.let { operation.put("batch", it.descriptor()) }
        val payload = store.encrypt(current.item.hostId, current.item.deviceId, operation.toString().toByteArray())
        try { check(dao.imageReady(current.item.id, current.item.hostId, current.item.deviceId, payload) == 1) }
        catch (_: Exception) { storageFailure(); return }
        current.submitted = true
        state.update { it.copy(imageSubmitted = true) }
        submit(current.item.copy(payload = payload, state = "saved"))
        current.job = scope.launch { delay(8000); current.stop(); emit(ImageEvent.Failed(current)) }
    }
    private suspend fun failed(current: ImageRun, failure: ImageIssue) {
        current.stop()
        if (!current.submitted) {
            try { dao.status(current.item.id, current.item.hostId, current.item.deviceId, "cancelled", null, "image_not_submitted", true) }
            catch (_: Exception) { storageFailure(); return }
        }
        if (run === current) {
            run = null
            stopBatch(failure)
            state.update { it.copy(imageBusy = false, imageSubmitted = false, imageIssue = failure,
                imageRequest = it.imageRequest.takeUnless { failure == ImageIssue.UPLOAD_LIMIT }) }
        }
    }
    suspend fun status(item: OutboxItem, status: String, terminal: Boolean) {
        if (item.kind == IMAGE_BATCH_FINISH) {
            if (item.key != copyRequest || !(terminal || status in setOf("held", "uncertain"))) return
            val progress = checkNotNull(state.value.imageBatch)
            val copied = status == IMAGE_CONSUMED_STATE && item.method == IMAGE_PATH_COPY_METHOD &&
                item.executionStage == "input_submitted"
            clearBatchIntent()
            state.update { it.copy(imageBatch = progress.copy(active = false, copyingPaths = false,
                pathsCopied = copied, stopped = !copied || progress.sent < progress.total)) }
            return
        }
        val current = run?.takeIf { it.item.key == item.key }
        if (current != null && (terminal || status in setOf("held", "uncertain", "review"))) {
            current.stop()
            run = null
            state.update { it.copy(imageBusy = false, imageSubmitted = false) }
        }
        if (terminal && status == IMAGE_CONSUMED_STATE) {
            dropFinishedDraft(item)
            if (current != null) advanceBatch(current, item)
        } else if (current != null && (terminal || status in setOf("held", "uncertain", "review"))) {
            if (status == "failed" && state.value.imageBatch?.savedPaths?.let { it > 0 } == true) finishBatch()
            else stopBatch()
        }
    }

    private suspend fun advanceBatch(completed: ImageRun, item: OutboxItem) {
        val progress = state.value.imageBatch ?: return
        val intent = batch ?: return
        if (!progress.active || intent.reception != completed.reception) return
        val updated = progress.copy(sent = progress.sent + 1,
            savedPaths = progress.savedPaths + if (item.method == IMAGE_FILE_METHOD && item.executionStage == "file_saved") 1 else 0)
        state.update { it.copy(imageBatch = updated) }
        if (updated.sent == updated.total) {
            if (updated.savedPaths > 0) finishBatch()
            else {
                clearBatchIntent()
                state.update { it.copy(imageBatch = updated.copy(active = false)) }
            }
            return
        }
        val saved = host()
        if (saved == null || intent.reception != state.value.receptionScope || intent.session != session()) {
            stopBatch(ImageIssue.NOT_READY)
            return
        }
        prepare(remainingImages.removeFirst(), saved)
    }

    private suspend fun finishBatch(issue: ImageIssue? = null) {
        val intent = batch ?: return
        val progress = checkNotNull(state.value.imageBatch)
        val saved = host()
        if (progress.savedPaths == 0 || saved == null ||
            state.value.receptionScope != intent.reception || session() != intent.session) {
            stopBatch(issue)
            return
        }
        if (!dao.canEnqueue(saved.hostId, saved.deviceId, 0)) {
            stopBatch(ImageIssue.QUOTA)
            return
        }
        val operation = JSONObject().put("kind", IMAGE_BATCH_FINISH).put("batch", intent.descriptor())
        val item = try {
            val request = OutboxItem(UUID.randomUUID().toString(), saved.hostId, saved.deviceId, intent.reception.target,
                store.encrypt(saved.hostId, saved.deviceId, operation.toString().toByteArray()), 0, "saved",
                null, null, System.currentTimeMillis(), kind = IMAGE_BATCH_FINISH, historyHidden = true)
            cleanup(dao.enqueue(request))
            request
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { stopBatch(ImageIssue.STORAGE); storageFailure(); return }
        remainingImages.clear()
        copyRequest = item.key
        state.update { it.copy(imageBatch = progress.copy(copyingPaths = true), imageIssue = issue ?: it.imageIssue) }
        submit(item)
        copyDeadline = scope.launch { delay(8000); emit(ImageEvent.CopyTimedOut(item.key)) }
    }

    /** Removes the single-use input draft once its request can never be uploaded again. */
    private suspend fun dropFinishedDraft(item: OutboxItem) {
        val saved = host() ?: return
        if (item.hostId != saved.hostId || item.deviceId != saved.pairId) return
        val draft = dao.imageDraft(saved.hostId, saved.deviceId) ?: return
        if (item.imageResource != draft.resourceId) return
        val oldDraft = state.value.imageDraft
        dao.deleteImageDraft(saved.hostId, saved.deviceId)
        if (!dao.imageReferenced(draft.resourceId)) files.remove(draft.resourceId)
        state.update {
            it.copy(
                imageDraft = null,
                imageIssue = if (it.imageRequest == item.key && it.imageBatch?.stopped != true) null else it.imageIssue,
            )
        }
        releaseEditSource(oldDraft)
    }
    suspend fun preview(resourceId: String, edge: Int): Bitmap? = withContext(Dispatchers.IO) {
        val saved = host() ?: return@withContext null
        val current = state.value.imageDraft ?: return@withContext null
        val image = listOfNotNull(current.image, current.editSource).firstOrNull { it.resourceId == resourceId }
            ?: return@withContext null
        val bytes = runCatching { files.read(saved.hostId, saved.deviceId, image) }.getOrNull() ?: return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val maxEdge = edge.coerceIn(256, 2048)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
        } finally { bytes.fill(0) }
    }

    suspend fun cleanup(ids: List<String>) {
        val editSourceId = state.value.imageDraft?.editSource?.resourceId
        for (id in ids) if (id != editSourceId && !dao.imageReferenced(id)) files.remove(id)
    }
    suspend fun abandon(event: ImageEvent) {
        if (event is ImageEvent.ChangeSelection) event.completion?.complete(ImageIssue.STORAGE)
        if (event is ImageEvent.Prepared) {
            if (!dao.imageReferenced(event.image.resourceId)) files.remove(event.image.resourceId)
            if (event.ownsEditSource) event.editSource?.let { files.remove(it.resourceId) }
        }
    }
    private fun issue(issue: ImageIssue) {
        if (state.value.imageBatch?.active == true) stopBatch(issue)
        state.update { it.copy(imageIssue = issue) }
    }
    private fun decodeReference(draft: ImageDraftEntity): ImageReference {
        val decoded = store.decrypt(draft.hostId, draft.deviceId, draft.reference)
        return try { ImageReference.parse(strictJson(decoded.toString(Charsets.UTF_8))) } finally { decoded.fill(0) }
    }
}

private fun preview(bytes: ByteArray): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }))
    try { return ByteArrayOutputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray().also { require(it.size <= 512 * 1024) } } }
    finally { bitmap.recycle() }
}
