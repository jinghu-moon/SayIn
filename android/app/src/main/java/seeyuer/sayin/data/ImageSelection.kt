package seeyuer.sayin.data

import android.net.Uri

internal data class ImageSelectionItem(
    val id: Long,
    val source: Uri?,
    val version: Long = 0,
    val draft: LocalImageDraft? = null,
) {
    val sendToken: String get() = draft?.image?.resourceId ?: id.toString()
}

/** The snapshot is also the revision against which asynchronous picker results are checked. */
internal data class ImageSelection(
    val revision: Long = 0,
    val items: List<ImageSelectionItem> = emptyList(),
    val selectedId: Long? = null,
    val undoUntil: Long? = null,
) {
    val selected: ImageSelectionItem? get() = items.firstOrNull { it.id == selectedId }
}

internal sealed interface ImageSelectionChange {
    data class Add(val images: List<Uri>) : ImageSelectionChange
    data class Replace(val id: Long, val image: Uri) : ImageSelectionChange
    data class Select(val id: Long) : ImageSelectionChange
    data class Remove(val id: Long) : ImageSelectionChange
    data class Move(val id: Long, val before: Long?) : ImageSelectionChange
    data object Undo : ImageSelectionChange
}
