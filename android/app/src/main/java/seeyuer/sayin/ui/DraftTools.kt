package seeyuer.sayin.ui

import kotlinx.serialization.Serializable

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import seeyuer.sayin.config.DraftProfile
import seeyuer.sayin.config.UiConfig
import seeyuer.sayin.config.observe
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.SayInIcon

/**
 * One configurable button in the draft card's tool row. The enum order is the default order;
 * the user's order and visibility are stored in [DraftTools].
 */
@Serializable
internal enum class DraftTool(
    val id: String,
    @StringRes val labelRes: Int,
    @StringRes val toolLabelRes: Int = labelRes,
) {
    Assist("assist", R.string.assist_open),
    Image("image", R.string.settings_draft_tool_image),
    Translate("translate", R.string.settings_draft_tool_translate),
    Polish("polish", R.string.refinement_action),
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
    @kotlinx.serialization.SerialName("ClearTarget")
    ClearInput("input_clear", R.string.input_clear_title, R.string.input_clear_tool),
    @kotlinx.serialization.SerialName("SubmitTarget")
    SubmitInput("input_submit", R.string.input_submit_title, R.string.input_submit_tool),
    ;

    fun icon(surface: DraftToolSurface): SayInIcon = when (this) {
        Assist -> SayInIcon.Clipboard
        Image -> SayInIcon.Photo
        Translate -> SayInIcon.Translate
        Polish -> SayInIcon.Ai
        Copy -> SayInIcon.Copy
        Clear -> SayInIcon.Clear
        SendMode -> if (surface == DraftToolSurface.Page) SayInIcon.StopwatchSend else SayInIcon.Send
        Engine -> SayInIcon.Cloud
        SavePhrase -> SayInIcon.Plus
        Share -> SayInIcon.Share
        SendSelection -> SayInIcon.TextSend
        InsertNewline -> SayInIcon.Pilcrow
        SelectParagraph -> SayInIcon.CursorText
        Paste -> SayInIcon.ClipboardPlain
        ClearInput -> if (surface == DraftToolSurface.Page) SayInIcon.DesktopInputClear else SayInIcon.Eraser
        SubmitInput -> if (surface == DraftToolSurface.Page) SayInIcon.DesktopInputEnter else SayInIcon.Send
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
    DraftTool.ClearInput -> "input-clear"
    DraftTool.SubmitInput -> "input-submit"
}

/** Identity plus the user's visibility choice; the list position is the user's order. */
@Serializable
internal data class DraftToolEntry(val tool: DraftTool, val visible: Boolean)

@Serializable
internal enum class DraftHeaderItem(val id: String) {
    AppIcon("icon"),
    AppName("name"),
    Undo("undo"),
    Redo("redo"),
}

@Serializable
internal data class DraftHeaderEntry(val item: DraftHeaderItem, val visible: Boolean = true)

internal fun defaultHeaderEntries() = DraftHeaderItem.entries.map { DraftHeaderEntry(it) }

@Serializable
internal data class DraftHeaderSettings(
    val entries: List<DraftHeaderEntry> = defaultHeaderEntries(),
) {
    val visibleEntries: List<DraftHeaderEntry> get() = entries.filter { it.visible }
    fun isVisible(item: DraftHeaderItem): Boolean = entries.any { it.item == item && it.visible }
}

internal fun toggleHeaderItem(
    entries: List<DraftHeaderEntry>,
    item: DraftHeaderItem,
): List<DraftHeaderEntry> = entries.map { if (it.item == item) it.copy(visible = !it.visible) else it }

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
@Serializable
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
    DraftTool.entries.map { DraftToolEntry(it, it != DraftTool.ClearInput && it != DraftTool.SubmitInput) }

/** First-run quick profile: keep the page's first visible tools, hide the rest, keep the order. */
internal fun defaultQuickDraftTools(full: List<DraftToolEntry> = defaultDraftTools()): List<DraftToolEntry> {
    var shown = 0
    return full.map { entry ->
        val visible = entry.tool != DraftTool.ClearInput && entry.tool != DraftTool.SubmitInput &&
            entry.visible && shown < QUICK_DRAFT_TOOL_LIMIT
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

internal fun toggleDraftTool(entries: List<DraftToolEntry>, tool: DraftTool): List<DraftToolEntry> =
    entries.map { if (it.tool == tool) it.copy(visible = !it.visible) else it }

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

/** The two tool profiles are projections of the same application configuration. */
internal object DraftTools {
    private data class ToolViews(
        val entries: StateFlow<List<DraftToolEntry>>,
        val side: StateFlow<DraftToolSide>,
        val header: StateFlow<DraftHeaderSettings>,
    )

    private lateinit var views: Map<DraftToolSurface, ToolViews>

    fun entriesFor(surface: DraftToolSurface) = views.getValue(surface).entries
    fun sideFor(surface: DraftToolSurface) = views.getValue(surface).side
    fun headerFor(surface: DraftToolSurface) = views.getValue(surface).header

    fun bind(context: Context, scope: CoroutineScope) {
        val config = context.userConfiguration
        val defaults = UiConfig()
        views = DraftToolSurface.entries.associateWith { surface ->
            val profile = defaults.profile(surface)
            ToolViews(
                config.observe(scope, profile.tools) { it.core.ui.profile(surface).tools },
                config.observe(scope, profile.side) { it.core.ui.profile(surface).side },
                config.observe(scope, profile.header) { it.core.ui.profile(surface).header },
            )
        }
    }

    fun setHeader(context: Context, surface: DraftToolSurface, value: DraftHeaderSettings) =
        updateProfile(context, surface) { it.copy(header = value) }

    fun replace(context: Context, surface: DraftToolSurface, value: List<DraftToolEntry>) =
        updateProfile(context, surface) { it.copy(tools = value) }

    fun setSide(context: Context, surface: DraftToolSurface, value: DraftToolSide) =
        updateProfile(context, surface) { it.copy(side = value) }

    fun defaultEntriesFor(surface: DraftToolSurface): List<DraftToolEntry> =
        if (surface == DraftToolSurface.Page) defaultDraftTools() else defaultQuickDraftTools()

    fun reset(context: Context, surface: DraftToolSurface) = updateProfile(context, surface) {
        it.copy(tools = defaultEntriesFor(surface), side = DraftToolSide.Start)
    }

    fun updateProfile(context: Context, surface: DraftToolSurface, change: (DraftProfile) -> DraftProfile) =
        context.userConfiguration.updateCore { core ->
            val ui = core.ui
            val updated = change(ui.profile(surface))
            core.copy(ui = if (surface == DraftToolSurface.Page) ui.copy(home = updated) else ui.copy(quick = updated))
        }
}

internal fun UiConfig.profile(surface: DraftToolSurface) = if (surface == DraftToolSurface.Page) home else quick
