package seeyuer.sayin.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class InputActionsTest {
    private val id = UUID.randomUUID().toString()
    private val ref = UUID.randomUUID().toString()
    private val scope = ReceptionScope("192.0.2.1", "focus", "9")
    private fun request(skip: Boolean = false, preview: Boolean = !skip, action: DesktopInputAction = DesktopInputAction.Clear) =
        InputRequest(ref, action, scope, skip, preview)
    private fun frame(method: String, surface: String = "editable_text", availability: String = "ready") = JSONObject()
        .put("ref", ref).put("id", id).put("application", "Editor").put("method", method).put("surface", surface)
        .put("action", if (method == "enter") "submit" else "clear").put("availability", availability)
    private fun readable(text: String, count: Int) = JSONObject().put("kind", "readable")
        .put("text", text).put("truncated", false).put("inline_object_count", count)
        .put("inline_objects_complete", true).put("inline_object_hint", false)

    @Test fun pureObjectAndMixedContentRemainReadableWithoutLeakingPreviewToDiagnostics() {
        for (text in listOf("", "Confidential preview", "😀".repeat(300))) {
            val result = request().inspected(frame("selection_delete", "rich_text")
                .put("snapshot", readable(text, 2))) as InputState.Confirming
            assertEquals(2, (result.card as InputCard.Readable).count)
            assertEquals(text, result.card.text)
            assertFalse(result.direct)
            if (text.isNotEmpty()) assertFalse(result.toString().contains(text))
        }
        assertThrows(IllegalArgumentException::class.java) {
            request().inspected(frame("native_replace").put("snapshot", readable("😀".repeat(301), 0)))
        }
    }

    @Test fun invalidOrMissingIconNeverInvalidatesAnInspectionOrChangesItsTarget() {
        for (action in DesktopInputAction.entries) {
            val method = if (action == DesktopInputAction.Submit) "enter" else "selection_delete"
            for (badIcon in listOf(null, JSONObject.NULL, 12, "not a WebP", "A".repeat(5468))) {
                val inspection = frame(method).put("icon_webp", badIcon).put("snapshot", readable("sample", 0))
                val plan = request(action = action).inspected(inspection) as InputState.Confirming
                assertEquals("Editor", plan.application.name)
                assertNull(plan.application.icon)
                assertEquals(id, plan.id)
                assertEquals("sample", (plan.card as InputCard.Readable).text)
                assertFalse(plan.required)
            }
        }
    }

    @Test fun directExecutionNeedsNoTextAndDoesNotBindPreviousApp() {
        val direct = request(skip = true)
        for (name in listOf("Editor", "New app")) {
            assertTrue((direct.inspected(frame("native_replace").put("application", name)) as InputState.Confirming).direct)
        }
        val longPress = request(skip = true, preview = true)
        val result = longPress.inspected(frame("native_replace").put("snapshot", JSONObject().put("kind", "empty")))
        assertFalse((result as InputState.Confirming).direct)
        assertTrue(result.request.skip)
        assertThrows(IllegalArgumentException::class.java) {
            direct.inspected(frame("native_replace").put("snapshot", readable("unexpected", 0)))
        }
    }

    @Test fun terminalAndUnverifiableSelectionCannotBeDowngradedToDirect() {
        for ((surface, method) in listOf("terminal" to "terminal_escape", "terminal_window" to "enter",
            "terminal" to "terminal_line", "terminal" to "enter", "editable_text" to "keyboard_clear")) {
            val action = if (method == "enter") DesktopInputAction.Submit else DesktopInputAction.Clear
            val check = request(skip = true, action = action)
            val plan = check.inspected(frame(method, surface, "confirm_required")) as InputState.Confirming
            assertTrue(plan.required)
            assertFalse(plan.direct)
            assertThrows(IllegalArgumentException::class.java) { check.inspected(frame(method, surface)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(true).inspected(frame("terminal_escape", "terminal_window", "confirm_required"))
        }
    }

    @Test fun terminalClearChoiceUsesOnlyItsIssuedIdAndNeverClaimsVerifiedDeletion() {
        val alternate = UUID.randomUUID().toString()
        for (method in listOf(InputMethod.Escape, InputMethod.TerminalLine)) {
            val offer = frame(method.wire, "terminal", "confirm_required")
                .put("snapshot", JSONObject().put("kind", "unavailable")).put("alternate_id", alternate)
            val plan = request().inspected(offer) as InputState.Confirming
            val selected = requireNotNull(plan.choice(true))
            assertEquals(method.otherTerminalClear, selected.method)
            assertEquals(alternate, selected.id)
            assertEquals(plan, selected.choice(true))
            assertTrue(selected.required)
            assertFalse(selected.direct)
            val receipt = InputReceipt(selected.id, DesktopInputAction.Clear, selected.method)
            assertEquals(receipt, InputReceipt.decode(receipt.encode()))
            val reply = frame(selected.method.wire).put("id", alternate).put("request_rev", "1").put("status", "requested")
            assertEquals("requested", receipt.result(reply)?.status)
            assertThrows(IllegalArgumentException::class.java) { receipt.result(reply.put("status", "cleared")) }
            assertThrows(IllegalArgumentException::class.java) { receipt.result(reply.put("status", "requested").put("method", method.wire)) }
            assertThrows(IllegalArgumentException::class.java) { request().inspected(offer.put("alternate_id", id)) }
            assertThrows(IllegalArgumentException::class.java) { request(true).inspected(frame(method.wire, "terminal_window", "confirm_required")) }
            assertThrows(IllegalArgumentException::class.java) { request(true).inspected(frame(method.wire)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(true).inspected(frame("native_replace").put("alternate_id", alternate))
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(true, action = DesktopInputAction.Submit).inspected(
                frame("enter", "terminal", "confirm_required").put("alternate_id", alternate))
        }
    }

    @Test fun protectedFieldsCannotCarryExecutionAuthority() {
        val frame = frame("native_replace").put("snapshot", JSONObject().put("kind", "password"))
        assertThrows(IllegalArgumentException::class.java) { request().inspected(frame) }
        frame.put("availability", "blocked").put("reason", "protected_field")
        assertThrows(IllegalArgumentException::class.java) { request().inspected(frame) }
        frame.remove("id")
        assertEquals(InputCard.Password, (request().inspected(frame) as InputState.Blocked).card)
    }

    @Test fun uncertainCompositionRequiresReviewForBothFieldActions() {
        for (action in DesktopInputAction.entries) {
            val method = if (action == DesktopInputAction.Submit) "enter" else "selection_delete"
            val direct = request(skip = true, action = action)
            for (surface in listOf("editable_text", "rich_text")) {
                val inspection = frame(method, surface, "confirm_ime_uncertain")
                val plan = direct.inspected(inspection) as InputState.Confirming
                assertTrue(plan.reviewComposition)
                assertTrue(plan.required)
                assertFalse(plan.direct)
                assertEquals(InputCard.Unavailable, plan.card)
                assertTrue((direct.inspected(frame(method, surface)) as InputState.Confirming).direct)
                val preview = request(action = action).inspected(inspection.put("snapshot", readable("已上屏", 0)))
                    as InputState.Confirming
                assertEquals("已上屏", (preview.card as InputCard.Readable).text)
                assertTrue(preview.required)
            }
            val blocked = frame(method, availability = "blocked").put("reason", "ime_composing")
            blocked.remove("id")
            assertEquals("ime_composing", (direct.inspected(blocked) as InputState.Blocked).reason)
        }
        for ((method, surface) in listOf("enter" to "terminal", "enter" to "terminal_window",
            "terminal_escape" to "terminal", "terminal_line" to "terminal",
            "keyboard_clear" to "editable_text", "native_replace" to "editable_text")) {
            val action = if (method == "enter") DesktopInputAction.Submit else DesktopInputAction.Clear
            assertThrows(IllegalArgumentException::class.java) {
                request(skip = true, action = action).inspected(frame(method, surface, "confirm_ime_uncertain"))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(skip = true).inspected(frame("enter", availability = "confirm_ime_uncertain").put("action", "clear"))
        }
    }

    @Test fun receiptRequiresCorrectActionAndMethodAndCannotConfirmAKeyboardRequest() {
        val pending = InputReceipt(id, DesktopInputAction.Submit, InputMethod.Enter)
        assertEquals(pending, InputReceipt.decode(pending.encode()))
        val frame = frame("enter").put("request_rev", "0").put("status", "executing")
        assertNull(pending.result(frame))
        frame.put("status", "requested").put("request_rev", "1")
        assertEquals("requested", pending.result(frame)?.status)
        assertThrows(IllegalArgumentException::class.java) { pending.result(frame.put("status", "cleared")) }
        assertThrows(IllegalArgumentException::class.java) { pending.result(frame.put("status", "requested").put("action", "clear")) }
    }

    @Test fun scopeChangesPauseAndSwitchPreventExecution() {
        val state = ClientState(connection = Connection.ONLINE, target = "focus", address = scope.address, revision = "9",
            paused = false, active = true, inputSupported = true)
        assertNull(state.inputBlock(scope))
        assertEquals("target_changed", state.copy(connectionEpoch = 2).inputBlock(scope))
        assertEquals("target_changed", state.copy(address = "192.0.2.2").inputBlock(scope))
        assertEquals("input_paused", state.copy(paused = true).inputBlock(scope))
    }
}
