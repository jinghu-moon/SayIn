package seeyuer.sayin.data

import org.json.JSONObject

internal enum class DesktopInputAction(val wire: String) { Clear("clear"), Submit("submit") }

internal sealed interface InputCard {
    // No generated toString, parceling or serialization of the remote text.
    class Readable(
        val text: String, val truncated: Boolean, val count: Int, val hint: Boolean, val complete: Boolean,
    ) : InputCard
    data object Empty : InputCard
    data object Password : InputCard
    data object Unavailable : InputCard
}

internal enum class InputSurface(val wire: String) {
    Text("editable_text"), Rich("rich_text"), Terminal("terminal"), Window("terminal_window");
    val terminal get() = this == Terminal || this == Window
}

internal enum class InputMethod(val wire: String) {
    Native("native_replace"), Selection("selection_delete"), Keyboard("keyboard_clear"), Enter("enter"),
    Escape("terminal_escape"), TerminalLine("terminal_line");

    val otherTerminalClear get() = when (this) {
        Escape -> TerminalLine
        TerminalLine -> Escape
        else -> null
    }
}

internal data class InputRequest(
    val ref: String, val action: DesktopInputAction, val scope: ReceptionScope?, val skip: Boolean, val preview: Boolean,
)

internal sealed interface InputState {
    // Only pre-execution UI owns a reference. Once committed, retain just the receipt identity.
    sealed interface Dialog : InputState { val request: InputRequest }
    data class Inspecting(override val request: InputRequest) : Dialog
    data class Confirming(
        override val request: InputRequest, val id: String, val application: ForegroundApplication,
        val surface: InputSurface, val method: InputMethod, val card: InputCard, val reviewComposition: Boolean = false,
        val alternateId: String? = null,
    ) : Dialog {
        val required get() = reviewComposition || surface.terminal || method == InputMethod.Keyboard
        val direct get() = !required && request.skip && !request.preview

        fun choice(alternate: Boolean): Confirming? {
            if (!alternate) return this
            if (surface != InputSurface.Terminal || request.action != DesktopInputAction.Clear) return null
            return copy(id = alternateId ?: return null, method = method.otherTerminalClear ?: return null, alternateId = id)
        }
    }
    data class Blocked(
        override val request: InputRequest, val reason: String, val card: InputCard = InputCard.Unavailable,
    ) : Dialog
    data class Executing(val pending: InputReceipt, val direct: Boolean) : InputState
    data class Recovering(val pending: InputReceipt) : InputState
    data class Finished(val pending: InputReceipt, val status: String, val reason: String?, val review: Boolean, val direct: Boolean = false) : InputState
    data class Unknown(val pending: InputReceipt) : InputState
}

internal data class InputReceipt(val id: String, val action: DesktopInputAction, val method: InputMethod) {
    fun encode() = listOf(id, action.wire, method.wire).joinToString("/")
    companion object {
        fun decode(value: String): InputReceipt {
            val parts = value.split('/')
            require(parts.size == 3)
            return InputReceipt(validId(parts[0]), DesktopInputAction.entries.single { it.wire == parts[1] },
                InputMethod.entries.single { it.wire == parts[2] })
        }
    }
}

internal val ClientState.inputBusy: Boolean
    get() = input is InputState.Dialog || input is InputState.Executing || input is InputState.Recovering

internal fun ClientState.inputBlock(expected: ReceptionScope?): String? = when {
    !storageHealthy -> "STORAGE_UNAVAILABLE"
    imageBusy || imagePreparing -> "input_busy"
    receptionScope == null -> "input_paused"
    !inputSupported -> "unsupported_version"
    receptionScope != expected -> "target_changed"
    else -> null
}

private fun JSONObject.card(): InputCard = when (getString("kind")) {
    "empty" -> InputCard.Empty
    "password" -> InputCard.Password
    "unavailable" -> InputCard.Unavailable
    "readable" -> {
        val text = getString("text")
        require(text.codePointCount(0, text.length) <= 300)
        val count = getInt("inline_object_count").also { require(it in 0..32) }
        InputCard.Readable(text, getBoolean("truncated"), count, getBoolean("inline_object_hint"),
            getBoolean("inline_objects_complete"))
    }
    else -> error("Invalid input card")
}

internal fun InputRequest.inspected(frame: JSONObject): InputState.Dialog {
    require(frame.getString("ref") == ref && frame.getString("action") == action.wire)
    require(frame.has("snapshot") == preview)
    val card = frame.optJSONObject("snapshot")?.card() ?: InputCard.Unavailable
    val availability = frame.getString("availability")
    if (availability == "blocked") {
        require(!frame.has("id"))
        val reason = frame.getString("reason")
        return InputState.Blocked(this, reason, if (reason == "protected_field" || card == InputCard.Password)
            InputCard.Password else InputCard.Unavailable)
    }
    require(card != InputCard.Password)
    val surface = InputSurface.entries.single { it.wire == frame.getString("surface") }
    val method = InputMethod.entries.single { it.wire == frame.getString("method") }
    require((action == DesktopInputAction.Submit) == (method == InputMethod.Enter))
    require(surface != InputSurface.Window || method == InputMethod.Enter)
    val terminalClear = surface == InputSurface.Terminal && action == DesktopInputAction.Clear
    require((method.otherTerminalClear != null) == terminalClear)
    val id = validId(frame.getString("id"))
    val alternateId = if (frame.has("alternate_id")) {
        require(terminalClear)
        validId(frame.getString("alternate_id")).also { require(it != id) }
    } else null
    require(!surface.terminal || card == InputCard.Unavailable)
    val app = frame.getString("application")
    require(app.isNotBlank() && app.codePointCount(0, app.length) <= 96 && app.none(Char::isISOControl))
    // Never borrow the live foreground icon. It can arrive later, expire or
    // refer to a different executable with the same display name.
    val display = checkNotNull(ForegroundApplication.from(
        ForegroundApplicationHint(name = app, iconWebp = frame.opt("icon_webp") as? String)
    ))
    val plan = InputState.Confirming(this, id, display, surface, method, card,
        reviewComposition = availability == "confirm_ime_uncertain", alternateId = alternateId)
    when {
        plan.reviewComposition -> require(!surface.terminal && (method == InputMethod.Selection || method == InputMethod.Enter))
        plan.required -> require(availability == "confirm_required")
        else -> require(availability == "ready")
    }
    return plan
}

internal fun InputReceipt.result(frame: JSONObject): InputState.Finished? {
    require(!frame.has("snapshot") && frame.getString("id") == id)
    val status = frame.getString("status")
    if (frame.has("request_rev")) {
        require(frame.getString("action") == action.wire && frame.getString("method") == method.wire)
        val revision = receiptCounter(frame.getString("request_rev"))
        if (status == "executing") { require(revision == 0L); return null }
        require(revision > 0)
    } else require(status == "rejected")
    require(status in setOf("cleared", "requested", "rejected", "uncertain"))
    require(status != "cleared" || method == InputMethod.Native || method == InputMethod.Selection)
    return InputState.Finished(this, status, frame.opt("reason") as? String, frame.optBoolean("review_required"))
}

internal fun receiptCounter(value: String): Long {
    require(value.matches(Regex("[0-9]{1,20}")))
    return requireNotNull(value.toLongOrNull())
}
