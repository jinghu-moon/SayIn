package seeyuer.sayin.ui

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon

/**
 * One configurable button in the draft card's tool row. The enum order is the default order;
 * the user's order and visibility are stored in [DraftTools].
 */
internal enum class DraftTool(val id: String, @StringRes val labelRes: Int) {
    Assist("assist", R.string.assist_open),
    Image("image", R.string.settings_draft_tool_image),
    Translate("translate", R.string.settings_draft_tool_translate),
    Polish("polish", R.string.polish_title),
    Copy("copy", R.string.speak_copy_draft),
    Clear("clear", R.string.speak_clear_draft),
    SendMode("send_mode", R.string.draft_tool_send_mode),
    Engine("engine", R.string.draft_tool_engine),
    SavePhrase("save_phrase", R.string.draft_tool_save_phrase),
    Share("share", R.string.draft_tool_share),
    SendSelection("send_selection", R.string.draft_tool_send_selection),
    InsertNewline("insert_newline", R.string.draft_tool_insert_newline),
    SelectParagraph("select_paragraph", R.string.draft_tool_select_paragraph),
    Paste("paste", R.string.assist_paste),
    ClearTarget("clear_target", R.string.clear_target_title),
    ;

    val icon: VoiceLinkIcon
        get() = when (this) {
            Assist -> VoiceLinkIcon.Clipboard
            Image -> VoiceLinkIcon.Photo
            Translate -> VoiceLinkIcon.Translate
            Polish -> VoiceLinkIcon.Ai
            Copy -> VoiceLinkIcon.Copy
            Clear -> VoiceLinkIcon.Clear
            SendMode -> VoiceLinkIcon.Send
            Engine -> VoiceLinkIcon.Cloud
            SavePhrase -> VoiceLinkIcon.Plus
            Share -> VoiceLinkIcon.Share
            SendSelection -> VoiceLinkIcon.TextSend
            InsertNewline -> VoiceLinkIcon.Pilcrow
            SelectParagraph -> VoiceLinkIcon.CursorText
            Paste -> VoiceLinkIcon.ClipboardPlain
            ClearTarget -> VoiceLinkIcon.Eraser
        }
}

/** Stable Compose test tag shared by the tool row and the overflow sheet. */
internal fun DraftTool.testTag(): String = when (this) {
    DraftTool.Assist -> "open-assist"
    DraftTool.Image -> "choose-image"
    DraftTool.Translate -> "translate-draft"
    DraftTool.Polish -> "polish-draft"
    DraftTool.Copy -> "copy-draft"
    DraftTool.Clear -> "clear-draft"
    DraftTool.SendMode -> "send-mode"
    DraftTool.Engine -> "engine"
    DraftTool.SavePhrase -> "save-phrase"
    DraftTool.Share -> "share-draft"
    DraftTool.SendSelection -> "send-selection"
    DraftTool.InsertNewline -> "insert-newline"
    DraftTool.SelectParagraph -> "select-paragraph"
    DraftTool.Paste -> "paste-draft"
    DraftTool.ClearTarget -> "clear-target"
}

/** Identity plus the user's visibility choice; the list position is the user's order. */
internal data class DraftToolEntry(val tool: DraftTool, val visible: Boolean)

internal enum class DraftHeaderItem(val id: String) {
    AppIcon("icon"),
    AppName("name"),
    Undo("undo"),
    Redo("redo"),
}

internal data class DraftHeaderEntry(val item: DraftHeaderItem, val visible: Boolean = true)

internal fun defaultHeaderEntries() = DraftHeaderItem.entries.map { DraftHeaderEntry(it) }

internal data class DraftHeaderSettings(
    val entries: List<DraftHeaderEntry> = defaultHeaderEntries(),
) {
    val visibleEntries: List<DraftHeaderEntry> get() = entries.filter { it.visible }
    fun isVisible(item: DraftHeaderItem): Boolean = entries.any { it.item == item && it.visible }
}

internal fun setHeaderItemVisible(
    entries: List<DraftHeaderEntry>,
    item: DraftHeaderItem,
    visible: Boolean,
): List<DraftHeaderEntry> = entries.map { if (it.item == item) it.copy(visible = visible) else it }

internal fun moveHeaderEntry(
    entries: List<DraftHeaderEntry>,
    item: DraftHeaderItem,
    target: DraftHeaderItem,
): List<DraftHeaderEntry> {
    val from = entries.indexOfFirst { it.item == item }
    val to = entries.indexOfFirst { it.item == target }
    if (from < 0 || to < 0 || from == to) return entries
    return entries.toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * Where a short tool row sits. Start/End follow the interface direction, so the row honors
 * mirrored layouts while the LTR labels read as left/right.
 */
internal enum class DraftToolSide(val id: String) {
    Start("start"),
    End("end"),
}

/** Each surface keeps its own order, visibility and side; the two profiles are independent. */
internal enum class DraftToolSurface(val id: String) {
    Page("page"),
    Quick("quick"),
}

/** The floating quick card starts with the first few visible tools and is configured separately. */
internal const val QUICK_DRAFT_TOOL_LIMIT = 5

/** Below this count the row no longer spans the card, so a side choice is meaningful. */
internal const val DRAFT_TOOL_SIDE_CHOICE_MAX = 3

internal fun defaultDraftTools(): List<DraftToolEntry> =
    DraftTool.entries.map { DraftToolEntry(it, it != DraftTool.ClearTarget) }

/** First-run quick profile: keep the page's first visible tools, hide the rest, keep the order. */
internal fun defaultQuickDraftTools(full: List<DraftToolEntry> = defaultDraftTools()): List<DraftToolEntry> {
    var shown = 0
    return full.map { entry ->
        val visible = entry.tool != DraftTool.ClearTarget && entry.visible && shown < QUICK_DRAFT_TOOL_LIMIT
        if (visible) shown++
        entry.copy(visible = visible)
    }
}

internal fun normalizeDraftToolSide(stored: String?): DraftToolSide =
    DraftToolSide.entries.firstOrNull { it.id == stored } ?: DraftToolSide.Start

/** The tools to render in the saved order. */
internal fun visibleDraftTools(entries: List<DraftToolEntry>): List<DraftTool> =
    entries.filter { it.visible }.map { it.tool }

/**
 * Decodes the persisted `id=1,id=0` list. Unknown ids are dropped, duplicates keep their first
 * slot, and tools added since the value was written are appended (visible for the page, hidden for
 * the quick card, so an upgrade cannot bloat the floating card). A missing or fully invalid value
 * falls back to [fallback].
 */
internal fun normalizeDraftTools(
    stored: String?,
    fallback: List<DraftToolEntry> = defaultDraftTools(),
    missingVisible: Boolean = true,
): List<DraftToolEntry> {
    val ordered = linkedMapOf<DraftTool, Boolean>()
    stored?.split(',')?.forEach { token ->
        val parts = token.trim().split('=', limit = 2)
        if (parts.size != 2) return@forEach
        val tool = DraftTool.entries.firstOrNull { it.id == parts[0].trim() } ?: return@forEach
        val flag = parts[1].trim()
        if (flag != "0" && flag != "1") return@forEach
        if (tool in ordered) return@forEach
        ordered[tool] = flag == "1"
    }
    if (ordered.isEmpty()) return fallback
    DraftTool.entries.forEach { tool ->
        val existing = fallback.firstOrNull { it.tool == tool }
        ordered.putIfAbsent(tool, existing?.visible ?: missingVisible)
    }
    return ordered.map { (tool, visible) -> DraftToolEntry(tool, visible) }
}

internal fun encodeDraftTools(entries: List<DraftToolEntry>): String =
    entries.joinToString(",") { "${it.tool.id}=${if (it.visible) 1 else 0}" }

internal fun setDraftToolVisible(entries: List<DraftToolEntry>, tool: DraftTool, visible: Boolean): List<DraftToolEntry> =
    entries.map { if (it.tool == tool) it.copy(visible = visible) else it }

/** Moves [from] into [to]'s slot in the full tool order, preserving visibility. */
internal fun moveDraftTool(entries: List<DraftToolEntry>, from: DraftTool, to: DraftTool): List<DraftToolEntry> {
    val fromIndex = entries.indexOfFirst { it.tool == from }
    val toIndex = entries.indexOfFirst { it.tool == to }
    if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return entries
    val moved = entries.toMutableList()
    val item = moved.removeAt(fromIndex)
    moved.add(toIndex.coerceIn(0, moved.size), item)
    return moved
}

/** Process-wide tool profiles, persisted with presentation prefs; the page and quick card differ. */
internal object DraftTools {
    private const val PREFS = "presentation"
    private fun entriesKey(surface: DraftToolSurface) =
        if (surface == DraftToolSurface.Page) "draft_tools" else "quick_draft_tools"
    private fun sideKey(surface: DraftToolSurface) =
        if (surface == DraftToolSurface.Page) "draft_tool_side" else "quick_draft_tool_side"
    private fun headerKey(surface: DraftToolSurface) = "${surface.id}_draft_header_items"
    private val pageEntries = MutableStateFlow(defaultDraftTools())
    private val quickEntries = MutableStateFlow(defaultQuickDraftTools())
    private val pageSide = MutableStateFlow(DraftToolSide.Start)
    private val quickSide = MutableStateFlow(DraftToolSide.Start)
    private val pageHeader = MutableStateFlow(DraftHeaderSettings())
    private val quickHeader = MutableStateFlow(DraftHeaderSettings())

    fun entriesFor(surface: DraftToolSurface) = if (surface == DraftToolSurface.Page) pageEntries else quickEntries
    fun sideFor(surface: DraftToolSurface) = if (surface == DraftToolSurface.Page) pageSide else quickSide
    fun headerFor(surface: DraftToolSurface) = if (surface == DraftToolSurface.Page) pageHeader else quickHeader

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, 0)
        val page = normalizeDraftTools(prefs.getString(entriesKey(DraftToolSurface.Page), null))
        pageEntries.value = page
        quickEntries.value = normalizeDraftTools(
            prefs.getString(entriesKey(DraftToolSurface.Quick), null),
            fallback = defaultQuickDraftTools(page),
            missingVisible = false,
        )
        val pageSideValue = normalizeDraftToolSide(prefs.getString(sideKey(DraftToolSurface.Page), null))
        pageSide.value = pageSideValue
        quickSide.value = prefs.getString(sideKey(DraftToolSurface.Quick), null)
            ?.let(::normalizeDraftToolSide) ?: pageSideValue
        val values = prefs.all
        for (surface in DraftToolSurface.entries) {
            headerFor(surface).value = DraftHeaderSettings(
                normalizeHeaderEntries(values[headerKey(surface)] as? String),
            )
        }
    }

    fun setHeader(context: Context, surface: DraftToolSurface, value: DraftHeaderSettings) {
        val normalized = normalizeHeaderEntries(encodeHeaderEntries(value.entries))
        context.getSharedPreferences(PREFS, 0).edit()
            .putString(headerKey(surface), encodeHeaderEntries(normalized))
            .apply()
        headerFor(surface).value = DraftHeaderSettings(normalized)
    }

    private fun encodeHeaderEntries(entries: List<DraftHeaderEntry>): String =
        entries.joinToString(",") { "${it.item.id}:${if (it.visible) 1 else 0}" }

    private fun normalizeHeaderEntries(raw: String?): List<DraftHeaderEntry> {
        val known = DraftHeaderItem.entries.associateBy { it.id }
        val result = mutableListOf<DraftHeaderEntry>()
        val seen = mutableSetOf<DraftHeaderItem>()
        raw?.split(',')?.forEach { token ->
            val parts = token.split(':', limit = 2)
            val item = parts.getOrNull(0)?.let(known::get) ?: return@forEach
            if (!seen.add(item)) return@forEach
            result += DraftHeaderEntry(item, visible = parts.getOrNull(1) != "0")
        }
        defaultHeaderEntries().forEach { if (seen.add(it.item)) result += it }
        return result
    }

    /** Persists the normalized order and visibility and updates every observing screen. */
    fun replace(context: Context, surface: DraftToolSurface, value: List<DraftToolEntry>) {
        val normalized = normalizeDraftTools(
            encodeDraftTools(value),
            missingVisible = surface == DraftToolSurface.Page,
        )
        context.getSharedPreferences(PREFS, 0).edit()
            .putString(entriesKey(surface), encodeDraftTools(normalized)).apply()
        if (surface == DraftToolSurface.Page) pageEntries.value = normalized
        else quickEntries.value = normalized
    }

    /** Persists the side used only while the selected profile's row is short enough to sit at one edge. */
    fun setSide(context: Context, surface: DraftToolSurface, value: DraftToolSide) {
        context.getSharedPreferences(PREFS, 0).edit().putString(sideKey(surface), value.id).apply()
        if (surface == DraftToolSurface.Page) pageSide.value = value else quickSide.value = value
    }

    fun defaultEntriesFor(surface: DraftToolSurface): List<DraftToolEntry> =
        if (surface == DraftToolSurface.Page) defaultDraftTools() else defaultQuickDraftTools()

    fun reset(context: Context, surface: DraftToolSurface) {
        replace(context, surface, defaultEntriesFor(surface))
        setSide(context, surface, DraftToolSide.Start)
    }
}
