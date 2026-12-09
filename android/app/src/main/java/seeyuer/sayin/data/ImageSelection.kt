package seeyuer.sayin.data

import android.net.Uri
import seeyuer.sayin.imageeditor.model.ImageEditSpec

internal data class ImageSelectionItem(
    val id: Long,
    val source: Uri?,
    val version: Long = 0,
    val draft: LocalImageDraft? = null,
    val edit: SavedImageEdit? = null,
) {
    val sendToken: String get() = draft?.image?.resourceId ?: id.toString()
}

internal data class SavedImageEdit(val source: ImageReference, val spec: ImageEditSpec)

internal data class EditingImage(
    val id: Long,
    val itemId: Long,
    val version: Long,
    val source: ImageReference,
    val spec: ImageEditSpec,
    val saving: Boolean = false,
    val failed: Boolean = false,
)

/** The snapshot is also the revision against which asynchronous picker results are checked. */
internal data class ImageSelection(
    val revision: Long = 0,
    val items: List<ImageSelectionItem> = emptyList(),
    val selectedId: Long? = null,
    val undoUntil: Long? = null,
    val editing: EditingImage? = null,
) {
    val selected: ImageSelectionItem? get() = items.firstOrNull { it.id == selectedId }
}

internal sealed interface ImageSelectionChange {
    data class Add(val images: List<Uri>) : ImageSelectionChange
    data class Replace(val id: Long, val image: Uri) : ImageSelectionChange
    data class Select(val id: Long) : ImageSelectionChange
    data class Remove(val id: Long) : ImageSelectionChange
    data class Move(val id: Long, val before: Long?) : ImageSelectionChange
    data class Edit(val id: Long) : ImageSelectionChange
    data class SaveEdit(val editorId: Long, val spec: ImageEditSpec) : ImageSelectionChange
    data class CloseEditor(val editorId: Long) : ImageSelectionChange
    data object Undo : ImageSelectionChange
}
