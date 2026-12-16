package seeyuer.sayin.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal sealed interface InputEvent {
    data class Inspect(val ref: String, val action: DesktopInputAction, val scope: ReceptionScope?, val force: Boolean) : InputEvent
    data class Confirm(val ref: String, val skip: Boolean, val alternate: Boolean = false) : InputEvent
    data class Dismiss(val id: String) : InputEvent
    data class Timeout(val id: String, val recovering: Boolean) : InputEvent
}

/** Driven only by the repository mailbox. No card, app, or draft enters durable state. */
internal class InputCoordinator(
    private val state: MutableStateFlow<ClientState>,
    private val preferences: SharedPreferences,
    private val transmit: (String, JSONObject) -> Unit,
    private val query: (String) -> Unit,
    private val timeout: (InputEvent.Timeout) -> Unit,
) {
    private val current get() = state.value.input

    private fun show(input: InputState?) = state.update { it.copy(input = input) }

    fun handle(event: InputEvent, key: String?) {
        when (event) {
            is InputEvent.Inspect -> {
                if (state.value.inputBusy) return
                // A forced preview can open a terminal or be cancelled. Only a confirmed, editable choice updates preferences.
                val skip = preferences.getBoolean(event.action.wire, false)
                val request = InputRequest(event.ref, event.action, event.scope, skip, event.force || !skip)
                val reason = state.value.inputBlock(event.scope)
                when {
                    reason != null || key == null -> show(InputState.Blocked(request, reason ?: "input_paused"))
                    preferences.contains(key) -> recover(key)
                    else -> {
                        show(InputState.Inspecting(request))
                        transmit("input.inspect", JSONObject().put("ref", request.ref)
                            .put("action", request.action.wire).put("preview", request.preview))
                        timeout(InputEvent.Timeout(request.ref, false))
                    }
                }
            }
            is InputEvent.Confirm -> {
                val plan = (current as? InputState.Confirming)?.choice(event.alternate) ?: return
                if (plan.request.ref == event.ref) execute(plan, key, event.skip.takeUnless { plan.required })
            }
            is InputEvent.Dismiss -> {
                val id = when (val input = current) {
                    is InputState.Dialog -> input.request.ref
                    is InputState.Finished -> input.pending.id
                    is InputState.Unknown -> input.pending.id
                    else -> return
                }
                if (id == event.id) show(null)
            }
            is InputEvent.Timeout -> when (val input = current) {
                is InputState.Inspecting -> if (event.id == input.request.ref) show(InputState.Blocked(input.request, "probe_timeout"))
                is InputState.Executing -> if (event.id == input.pending.id) recover(key)
                is InputState.Recovering -> if (event.recovering && event.id == input.pending.id) show(InputState.Unknown(input.pending))
                else -> Unit
            }
        }
    }

    fun inspected(frame: JSONObject, key: String?) {
        val request = (current as? InputState.Inspecting)?.request ?: return
        if (request.ref != frame.optString("ref")) return
        val reason = state.value.inputBlock(request.scope)
        if (reason != null) return show(InputState.Blocked(request, reason))
        val plan = request.inspected(frame)
        if (plan is InputState.Confirming && plan.direct) execute(plan, key, null) else show(plan)
    }

    fun invalidate(reason: String, ref: String? = null) {
        val dialog = current as? InputState.Dialog ?: return
        if (ref == null || dialog.request.ref == ref) show(InputState.Blocked(dialog.request, reason))
    }

    private fun execute(plan: InputState.Confirming, key: String?, skip: Boolean?) {
        val receipt = InputReceipt(plan.id, plan.request.action, plan.method)
        val reason = state.value.inputBlock(plan.request.scope)
        if (reason != null || key == null) return show(InputState.Finished(receipt, "rejected", reason ?: "target_changed", false))
        val edit = preferences.edit().putString(key, receipt.encode())
        if (skip != null) edit.putBoolean(plan.request.action.wire, skip)
        if (!edit.commit()) {
            // A failed disk write can still publish a change in memory. No
            // execute was sent, so discard that intent and require confirmation.
            preferences.edit().remove(key).remove(plan.request.action.wire).apply()
            return show(InputState.Finished(receipt, "rejected", "STORAGE_UNAVAILABLE", false))
        }
        show(InputState.Executing(receipt, plan.direct))
        transmit("input.execute", JSONObject().put("id", receipt.id))
        timeout(InputEvent.Timeout(receipt.id, false))
    }

    fun recover(key: String?) {
        if (key == null) return
        val saved = preferences.getString(key, null) ?: return
        val receipt = InputReceipt.decode(saved)
        if (current is InputState.Recovering) return
        show(InputState.Recovering(receipt))
        query(receipt.id)
        timeout(InputEvent.Timeout(receipt.id, true))
    }

    /** A missing receipt ends this intent too. A later click must start a fresh inspection. */
    fun result(key: String?, frame: JSONObject, missing: Boolean = false): Boolean {
        if (key == null) return false
        val receipt = preferences.getString(key, null)?.let(InputReceipt::decode) ?: return false
        if (receipt.id != frame.optString("id")) return false
        val result = if (missing) InputState.Unknown(receipt) else receipt.result(frame) ?: return true
        check(preferences.edit().remove(key).commit())
        val direct = (current as? InputState.Executing)?.direct == true
        show(if (result is InputState.Finished && direct) result.copy(direct = true) else result)
        return true
    }
}
