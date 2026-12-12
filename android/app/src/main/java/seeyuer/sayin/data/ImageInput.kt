package seeyuer.sayin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.net.Uri
import kotlinx.coroutines.CancellationException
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
import seeyuer.sayin.imageeditor.render.bakeImageEdit

internal enum class ImageIssue { INVALID, NOT_READY, NOT_SUPPORTED, SELECTION_LIMIT, BATCH_NOT_SUPPORTED, CONNECTION, STORAGE, QUOTA, UPLOAD_LIMIT, CANCELLED }

/** A committed input spends the image intention: the next open starts from the picker. Cancelled,
 * failed and uncertain inputs keep the prepared image so the user can retry or inspect it. */
private const val IMAGE_CONSUMED_STATE = "injected"

internal const val MAX_IMAGE_BATCH_SIZE = 10
internal data class ImageBatchProgress(
    val total: Int,
    val sent: Int = 0,
    val active: Boolean = false,
    val stopped: Boolean = false,
    val savedPaths: Int = 0,
    val copyingPaths: Boolean = false,
    val pathsCopied: Boolean = false,
)

internal data class LocalImageDraft(val image: ImageReference, val preview: ByteArray)
internal sealed interface ImageEvent {
    data class Select(val images: List<Uri>) : ImageEvent
    data class ChangeSelection(val revision: Long, val change: ImageSelectionChange) : ImageEvent
    data class ExpireUndo(val itemId: Long, val expiresAt: Long) : ImageEvent
    data class Prepared(val ticket: Long, val host: PairedHost, val image: ImageReference, val preview: ByteArray,
        val edit: SavedImageEdit? = null) : ImageEvent
    data class PreparationFailed(val ticket: Long) : ImageEvent
    data class Send(val resource: String, val reception: ReceptionScope?, val revision: Long) : ImageEvent
    data class Ready(val run: ImageRun, val image: ImageReference) : ImageEvent
    data class Failed(val run: ImageRun, val issue: ImageIssue = ImageIssue.CONNECTION) : ImageEvent
    data class CopyTimedOut(val key: OutboxKey) : ImageEvent
    data object StorageFailed : ImageEvent
    data object Cancel : ImageEvent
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
    private var ticket = 0L
    private var binding: String? = null
    private var supportsPathBatch = false
    private var run: ImageRun? = null
    private var nextItemId = 0L
    private val selection get() = state.value.imageSelection
    private data class Removal(val item: ImageSelectionItem, val index: Int, val expiresAt: Long)
    private var removal: Removal? = null
    private var undoJob: Job? = null
    private data class Preparation(val item: ImageSelectionItem, val newSelection: List<ImageSelectionItem>?,
        val openEditor: Boolean = false)
    private var preparing: Preparation? = null
    private var batchScope: ReceptionScope? = null
    private data class Batch(val id: String, val session: String, val reception: ReceptionScope) {
        fun descriptor() = JSONObject().put("id", id).put("session", session)
            .put("revision", checkNotNull(reception.revision))
    }
    private var batch: Batch? = null
    private var copyRequest: OutboxKey? = null
    private var copyDeadline: Job? = null

    private var nextEditorId = 0L

    suspend fun open() {
        files.cleanOrphans(dao.imageResources().toSet())
        loadDraft()
    }
    suspend fun hostChanged() {
        cancelPreparation()
        stopBatch()
        interrupt()
        releaseSelection()
        loadDraft()
        state.update { it.copy(imageBatch = null, imageSelection = it.imageSelection.copy(revision = it.imageSelection.revision + 1)) }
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
        val restored = displayed?.let { ImageSelectionItem(++nextItemId, null, draft = it) }
        publishSelection(listOfNotNull(restored), restored?.id)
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
        if (batchScope != null) stopBatch(ImageIssue.CONNECTION)
        run?.let { it.stop(); emit(ImageEvent.Failed(it)) }
    }
    fun scopeChanged() {
        if (batchScope != null && (batchScope != state.value.receptionScope || batch?.session?.let { it != session() } == true)) stopBatch(ImageIssue.NOT_READY)
        val current = run ?: return
        if (state.value.receptionScope != current.reception) { current.stop(); emit(ImageEvent.Failed(current)) }
    }
    fun close() { preparation?.cancel(); undoJob?.cancel(); copyDeadline?.cancel(); run?.stop() }

    suspend fun handle(event: ImageEvent) {
        when (event) {
            is ImageEvent.Select -> select(event.images)
            is ImageEvent.ChangeSelection -> changeSelection(event)
            is ImageEvent.ExpireUndo -> if (removal?.let { it.item.id == event.itemId && it.expiresAt == event.expiresAt } == true) {
                forgetUndo()
            }
            is ImageEvent.Prepared -> prepared(event)
            is ImageEvent.PreparationFailed -> if (event.ticket == ticket) {
                preparation = null
                preparing = null
                if (state.value.imageBatch?.savedPaths?.let { it > 0 } == true) finishBatch(ImageIssue.INVALID)
                else stopBatch(ImageIssue.INVALID)
                val editor = selection.editing
                state.update {
                    it.copy(imagePreparing = false, imageIssue = ImageIssue.INVALID,
                        imageSelection = it.imageSelection.copy(editing = editor?.copy(saving = false, failed = true)))
                }
            }
            is ImageEvent.Send -> if (batchScope == null) send(event)
            is ImageEvent.Ready -> ready(event)
            is ImageEvent.Failed -> failed(event.run, event.issue)
            is ImageEvent.CopyTimedOut -> if (copyRequest == event.key) stopBatch(ImageIssue.CONNECTION)
            ImageEvent.StorageFailed -> { stopBatch(); run?.stop(); storageFailure() }
            ImageEvent.Cancel -> {
                cancelPreparation()
                setEditor(null)
                forgetUndo()
                stopBatch(ImageIssue.CANCELLED)
                run?.let { current -> if (!current.submitted) failed(current, ImageIssue.CANCELLED) }
            }
        }
    }
    private fun cancelPreparation() {
        ticket++
        preparation?.cancel()
        preparation = null
        preparing = null
        state.update { it.copy(imagePreparing = false) }
    }

    private fun stopBatch(issue: ImageIssue? = null) {
        if (batchScope == null) return
        clearBatchIntent()
        cancelPreparation()
        state.update {
            it.copy(imageBatch = it.imageBatch?.copy(active = false, stopped = true, copyingPaths = false), imageIssue = issue ?: it.imageIssue)
        }
    }

    private fun clearBatchIntent() {
        batchScope = null
        batch = null
        copyRequest = null
        copyDeadline?.cancel()
        copyDeadline = null
    }

    private suspend fun select(images: List<Uri>) {
        if (run != null || batchScope != null || selection.editing != null || images.isEmpty()) return
        if (images.size > MAX_IMAGE_BATCH_SIZE) { issue(ImageIssue.SELECTION_LIMIT); return }
        val saved = host() ?: return
        cancelPreparation()
        val items = images.map { ImageSelectionItem(++nextItemId, it) }
        prepare(items.first(), saved, newSelection = items)
    }

    private suspend fun changeSelection(event: ImageEvent.ChangeSelection) {
        if (selection.revision != event.revision || run != null || batchScope != null || !state.value.storageHealthy) return
        val saved = host() ?: return
        val items = selection.items
        val current = selection.selectedId
        val editor = selection.editing
        if (editor != null) {
            when (val change = event.change) {
                is ImageSelectionChange.SaveEdit -> if (change.editorId == editor.id && !editor.saving) {
                    val item = items.firstOrNull { it.id == editor.itemId && it.version == editor.version } ?: return
                    if (editor.spec == change.spec) setEditor(null)
                    else {
                        setEditor(editor.copy(saving = true, failed = false))
                        launchPreparation(Preparation(item, null), saved, SavedImageEdit(editor.source, change.spec))
                    }
                }
                is ImageSelectionChange.CloseEditor -> if (change.editorId == editor.id) {
                    cancelPreparation()
                    setEditor(null)
                }
                else -> Unit
            }
            return
        }
        if (preparation != null && event.change !is ImageSelectionChange.Select) return
        when (val change = event.change) {
            is ImageSelectionChange.Select -> if (items.any { it.id == change.id }) {
                publishSelection(items, change.id)
            }
            is ImageSelectionChange.Add -> {
                if (change.images.isEmpty()) return
                if (items.size + change.images.size > MAX_IMAGE_BATCH_SIZE) { issue(ImageIssue.SELECTION_LIMIT); return }
                val newItems = change.images.map { ImageSelectionItem(++nextItemId, it) }
                if (items.isEmpty()) prepare(newItems.first(), saved, newSelection = newItems)
                else publishSelection(items + newItems, current, resetProgress = true)
            }
            is ImageSelectionChange.Replace -> {
                val item = items.firstOrNull { it.id == change.id } ?: return
                prepare(item.copy(source = change.image, version = item.version + 1, draft = null, edit = null), saved)
            }
            is ImageSelectionChange.Move -> {
                val item = items.firstOrNull { it.id == change.id } ?: return
                if (item.id == change.before) return
                val reordered = items.filterNot { it.id == item.id }.toMutableList()
                val destination = change.before?.let { id -> reordered.indexOfFirst { it.id == id } } ?: reordered.size
                if (destination < 0) return
                reordered.add(destination, item)
                if (reordered == items) return
                persistHead(saved, reordered.first().draft)
                publishSelection(reordered.toList(), current, resetProgress = true)
            }
            is ImageSelectionChange.Remove -> {
                val index = items.indexOfFirst { it.id == change.id }
                if (index < 0) return
                val item = items[index]
                val remaining = items.filterNot { it.id == item.id }
                val next = if (current == item.id) remaining.getOrNull(index.coerceAtMost(remaining.lastIndex))?.id else current
                if (preparing?.item?.id == item.id) cancelPreparation()
                forgetUndo()
                val expiresAt = SystemClock.elapsedRealtime() + 3_000
                removal = Removal(item, index, expiresAt)
                undoJob = scope.launch {
                    delay(3_000)
                    emit(ImageEvent.ExpireUndo(item.id, expiresAt))
                }
                if (index == 0) persistHead(saved, remaining.firstOrNull()?.draft)
                publishSelection(remaining, next, resetProgress = true)
            }
            ImageSelectionChange.Undo -> {
                val removed = removal ?: return
                if (SystemClock.elapsedRealtime() >= removed.expiresAt) { forgetUndo(); return }
                if (items.size >= MAX_IMAGE_BATCH_SIZE) return
                val restored = items.toMutableList().apply { add(removed.index.coerceAtMost(size), removed.item) }
                persistHead(saved, restored.first().draft)
                undoJob?.cancel()
                removal = null
                publishSelection(restored.toList(), removed.item.id, resetProgress = true)
            }
            is ImageSelectionChange.Edit -> {
                if (preparation != null) return
                val item = items.firstOrNull { it.id == change.id } ?: return
                if (item.draft == null) launchPreparation(Preparation(item, null, openEditor = true), saved)
                else openEditor(item)
            }
            is ImageSelectionChange.CloseEditor, is ImageSelectionChange.SaveEdit -> Unit
        }
    }

    private fun openEditor(item: ImageSelectionItem) {
        val source = item.edit?.source ?: checkNotNull(item.draft).image
        setEditor(EditingImage(++nextEditorId, item.id, item.version, source, item.edit?.spec ?: ImageEditSpec()))
    }

    private fun setEditor(editor: EditingImage?) {
        state.update { it.copy(imageSelection = it.imageSelection.copy(editing = editor)) }
    }

    private fun publishSelection(
        items: List<ImageSelectionItem>, selectedId: Long?, resetProgress: Boolean = false, closeEditor: Boolean = false,
    ) {
        state.update {
            val revision = it.imageSelection.revision + if (it.imageSelection.items == items) 0 else 1
            val open = it.imageSelection.editing?.takeIf { editor ->
                !closeEditor && items.any { item -> item.id == editor.itemId && item.version == editor.version }
            }
            it.copy(
                imageSelection = ImageSelection(revision, items, selectedId, removal?.expiresAt, open),
                imageBatch = if (resetProgress) items.size.takeIf { size -> size > 1 }?.let(::ImageBatchProgress)
                    else it.imageBatch,
                imageIssue = if (resetProgress) null else it.imageIssue,
                imageRequest = if (resetProgress) null else it.imageRequest,
            )
        }
    }

    private suspend fun forgetUndo() {
        val removed = removal ?: return
        undoJob?.cancel()
        undoJob = null
        removal = null
        publishSelection(selection.items, selection.selectedId)
        release(removed.item)
    }

    private suspend fun releaseSelection() {
        val old = selection.items
        forgetUndo()
        publishSelection(emptyList(), null)
        for (item in old) release(item)
    }

    private suspend fun release(item: ImageSelectionItem) {
        cleanup(listOfNotNull(item.draft?.image?.resourceId, item.edit?.source?.resourceId))
    }

    private suspend fun persistHead(saved: PairedHost, draft: LocalImageDraft?) {
        if (draft == null) dao.deleteImageDraft(saved.hostId, saved.deviceId)
        else dao.saveImageDraft(ImageDraftEntity(saved.hostId, saved.deviceId, draft.image.resourceId,
            store.encrypt(saved.hostId, saved.pairId, draft.image.json().toString().toByteArray()), System.currentTimeMillis()))
    }

    private fun prepare(item: ImageSelectionItem, saved: PairedHost, newSelection: List<ImageSelectionItem>? = null) {
        launchPreparation(Preparation(item, newSelection), saved)
    }

    private fun launchPreparation(operation: Preparation, saved: PairedHost, edit: SavedImageEdit? = null) {
        val owner = ++ticket
        preparation?.cancel()
        preparing = operation
        state.update { it.copy(imagePreparing = true, imageIssue = null, imageRequest = null) }
        preparation = scope.launch { preparationLimit.withPermit {
            var image: ImageReference? = null
            var transferred = false
            try {
                val source = measureImageStage(timing, "source_read") {
                    if (edit != null) files.read(saved.hostId, saved.deviceId, edit.source)
                    else {
                        val uri = checkNotNull(operation.item.source)
                        require(uri.scheme == "content")
                        requireNotNull(app.contentResolver.openInputStream(uri)).use { boundedImageRead(it) }
                    }
                }
                try {
                    val prepared = if (edit == null) prepareMobileImage(source, timing) else bakeEdit(source, edit)
                    prepared.use {
                        currentCoroutineContext().ensureActive()
                        val thumbnail = measureImageStage(timing, "thumbnail") { preview(prepared.bytes) }
                        image = measureImageStage(timing, "encrypt_and_sync") {
                            files.write(saved.hostId, saved.deviceId, prepared.metadata, prepared.bytes, timing)
                        }
                        currentCoroutineContext().ensureActive()
                        transferred = emit(ImageEvent.Prepared(owner, saved, checkNotNull(image), thumbnail, edit))
                    }
                } finally { source.fill(0) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { emit(ImageEvent.PreparationFailed(owner)) }
            finally { if (!transferred) image?.let { files.remove(it.resourceId) } }
        } }
    }

    private fun bakeEdit(bytes: ByteArray, edit: SavedImageEdit): PreparedMobileImage {
        val source = decodeImagePixels(bytes)
        try {
            // Reserve heap for the working preview, encoding, encryption and the rest of the application.
            val pixelBudget = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(32_000_000)
            val output = bakeImageEdit(source, edit.spec, pixelBudget)
            try { return encodeImagePixels(output, edit.source.metadata.mime, timing) }
            finally { output.recycle() }
        } finally { source.recycle() }
    }
    private suspend fun prepared(event: ImageEvent.Prepared) {
        val operation = preparing
        val items = operation?.newSelection ?: selection.items
        val index = items.indexOfFirst { it.id == operation?.item?.id }
        if (event.ticket != ticket || operation == null || index < 0 ||
            host()?.hostId != event.host.hostId || host()?.deviceId != event.host.deviceId) {
            files.remove(event.image.resourceId); return
        }
        val draft = LocalImageDraft(event.image, event.preview)
        try {
            if (index == 0) persistHead(event.host, draft)
        } catch (_: Exception) {
            if (!dao.imageReferenced(event.image.resourceId)) files.remove(event.image.resourceId)
            storageFailure(); return
        }
        preparation = null
        preparing = null
        val abandoned = if (operation.newSelection == null) listOf(items[index]) else selection.items
        if (operation.newSelection != null) forgetUndo()
        val updatedItem = operation.item.copy(draft = draft, edit = event.edit)
        val updated = items.toMutableList().apply { this[index] = updatedItem }
        val selected = if (operation.newSelection == null && !operation.openEditor && event.edit == null) selection.selectedId
            else operation.item.id
        publishSelection(updated.toList(), selected, resetProgress = batchScope == null, closeEditor = event.edit != null)
        for (previous in abandoned) release(previous)
        state.update { it.copy(imagePreparing = false, imageIssue = null) }
        if (operation.openEditor) openEditor(updatedItem)
        val authorized = batchScope
        if (authorized != null && index == 0) {
            if (state.value.imageBatch?.active != true) batchScope = null
            upload(draft, authorized, event.host)
        }
    }
    private suspend fun send(event: ImageEvent.Send) {
        if (run != null || state.value.imagePreparing || selection.editing != null) return
        val saved = host() ?: run { issue(ImageIssue.NOT_READY); return }
        val head = selection.items.firstOrNull() ?: return
        if (event.reception == null || state.value.receptionScope != event.reception ||
            selection.revision != event.revision || head.sendToken != event.resource) {
            issue(ImageIssue.NOT_READY)
            return
        }
        forgetUndo()
        if (selection.items.size > 1) {
            if (!supportsPathBatch) { issue(ImageIssue.BATCH_NOT_SUPPORTED); return }
            val sessionId = session() ?: run { issue(ImageIssue.NOT_READY); return }
            batch = Batch(UUID.randomUUID().toString(), sessionId, event.reception)
            batchScope = event.reception
            state.update { it.copy(imageBatch = ImageBatchProgress(selection.items.size, active = true)) }
        }
        val draft = head.draft
        if (draft == null) {
            // A reordered source may still need normalization before an explicit send.
            if (batchScope == null) batchScope = event.reception
            prepare(head, saved)
        } else upload(draft, event.reception, saved)
    }

    private suspend fun upload(draft: LocalImageDraft, reception: ReceptionScope, saved: PairedHost) {
        if (state.value.receptionScope != reception) { issue(ImageIssue.NOT_READY); return }
        val prior = dao.imageRequest(saved.hostId, saved.deviceId, draft.image.resourceId)
        if (prior?.state == IMAGE_CONSUMED_STATE || prior?.state == "uncertain") {
            issue(ImageIssue.NOT_READY)
            return
        }
        val token = binding ?: run { issue(ImageIssue.NOT_SUPPORTED); return }
        val transport = client() ?: run { issue(ImageIssue.NOT_READY); return }
        val sessionId = session() ?: run { issue(ImageIssue.NOT_READY); return }
        if (!dao.canEnqueue(saved.hostId, saved.deviceId, 0) ||
            dao.pendingImagesFor(saved.hostId, saved.deviceId) >= 1 ||
            dao.pendingImagesForHost(saved.hostId) >= 2 ||
            dao.pendingImageBytesForHost(saved.hostId).toLong() + draft.image.metadata.bytes > 2L * MAX_IMAGE_BYTES) { issue(ImageIssue.QUOTA); return }
        val intent = batch
        if (intent != null && intent.session != sessionId) { issue(ImageIssue.NOT_READY); return }
        val firstId = intent?.id?.takeIf { state.value.imageBatch?.sent == 0 }
        val item = OutboxItem(firstId ?: UUID.randomUUID().toString(), saved.hostId, saved.deviceId, reception.target,
            store.encrypt(saved.hostId, saved.pairId, JSONObject().put("kind", "image_pending").toString().toByteArray()), 0, "uploading", null, null, System.currentTimeMillis(),
            kind = "image", imageResource = draft.image.resourceId,
            imageReference = store.encrypt(saved.hostId, saved.pairId, draft.image.json().toString().toByteArray()), imageByteCount = draft.image.metadata.bytes)
        try { cleanup(dao.enqueue(item)) } catch (_: Exception) { storageFailure(); return }
        val active = AtomicBoolean(true)
        val transfer = ImageTransfer(transport::openImages, saved.hostId, saved.deviceId, sessionId, token, reception,
            { active.get() && state.value.receptionScope == reception })
        val current = ImageRun(item, reception, transfer, active)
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
            val removedHead = dropFinishedDraft(item)
            if (current != null) {
                if (removedHead) advanceBatch(current, item) else stopBatch(ImageIssue.NOT_READY)
            }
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
        val next = checkNotNull(selection.items.firstOrNull())
        val draft = next.draft
        if (draft == null) prepare(next, saved) else upload(draft, completed.reception, saved)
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
        copyRequest = item.key
        state.update { it.copy(imageBatch = progress.copy(copyingPaths = true), imageIssue = issue ?: it.imageIssue) }
        submit(item)
        copyDeadline = scope.launch { delay(8000); emit(ImageEvent.CopyTimedOut(item.key)) }
    }

    /** Removes the single-use input draft once its request can never be uploaded again. */
    private suspend fun dropFinishedDraft(item: OutboxItem): Boolean {
        val saved = host() ?: return false
        if (item.hostId != saved.hostId || item.deviceId != saved.deviceId) return false
        val resource = item.imageResource ?: return false
        val removed = selection.items.firstOrNull { it.draft?.image?.resourceId == resource }
        val removedHead = removed != null && selection.items.firstOrNull()?.id == removed.id
        val remaining = selection.items.filterNot { it.id == removed?.id }
        if (removedHead) persistHead(saved, remaining.firstOrNull()?.draft)
        if (removal?.item?.draft?.image?.resourceId == resource) forgetUndo()
        if (removed == null) return false
        if (preparing?.item?.id == removed.id) cancelPreparation()
        val selected = selection.selectedId.takeIf { id -> remaining.any { it.id == id } } ?: remaining.firstOrNull()?.id
        publishSelection(remaining, selected)
        release(removed)
        state.update {
            it.copy(
                imageIssue = if (it.imageRequest == item.key && it.imageBatch?.stopped != true) null else it.imageIssue,
            )
        }
        return removedHead
    }
    suspend fun preview(resourceId: String, edge: Int): Bitmap? = withContext(Dispatchers.IO) {
        val saved = host() ?: return@withContext null
        val image = selection.items.firstNotNullOfOrNull { item ->
            item.draft?.image?.takeIf { it.resourceId == resourceId }
        } ?: return@withContext null
        val bytes = runCatching { files.read(saved.hostId, saved.deviceId, image) }.getOrNull() ?: return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val maxEdge = edge.coerceIn(256, 1600)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
        } finally { bytes.fill(0) }
    }

    suspend fun editorPreview(id: Long): Bitmap? = withContext(Dispatchers.IO) {
        val editor = selection.editing?.takeIf { it.id == id } ?: return@withContext null
        val saved = host() ?: return@withContext null
        try {
            val bytes = files.read(saved.hostId, saved.deviceId, editor.source)
            try { decodeImagePixels(bytes, ImageBakePipeline.WORK_MAX_EDGE) } finally { bytes.fill(0) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }

    suspend fun cleanup(ids: List<String>) {
        for (id in ids) {
            if (selection.items.none { it.draft?.image?.resourceId == id || it.edit?.source?.resourceId == id } &&
                removal?.item?.draft?.image?.resourceId != id && removal?.item?.edit?.source?.resourceId != id &&
                !dao.imageReferenced(id)) files.remove(id)
        }
    }
    suspend fun abandon(event: ImageEvent) {
        if (event is ImageEvent.Prepared && !dao.imageReferenced(event.image.resourceId)) files.remove(event.image.resourceId)
    }
    private fun issue(issue: ImageIssue) {
        stopBatch(issue)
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
