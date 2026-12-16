package seeyuer.sayin.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.R
import seeyuer.sayin.IsolatedActivityRule
import seeyuer.sayin.data.*
import seeyuer.sayin.designsystem.SayInTheme
import top.yukonga.miuix.kmp.basic.Scaffold
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InputActionInstrumentedTest {
    @get:Rule(order = 0) val foreground = IsolatedActivityRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val online = ClientState(connection = Connection.ONLINE, active = true, paused = false, inputSupported = true,
        target = "focus", address = "192.0.2.1", revision = "1")
    private fun uuid() = UUID.randomUUID().toString()
    private val request = InputRequest(uuid(), DesktopInputAction.Submit, online.receptionScope, skip = false, preview = true)
    private fun plan(card: InputCard, icon: Bitmap? = null) = InputState.Confirming(request, uuid(), ForegroundApplication("Test editor", icon),
        InputSurface.Text, InputMethod.Enter, card)
    private fun text(value: String, count: Int = 0, truncated: Boolean = false) =
        InputCard.Readable(value, truncated, count, false, true)
    private fun tag(value: String) = compose.onNodeWithTag("input-$value")
    private fun label(value: Int) = compose.activity.getString(value)
    private fun captureSheet(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureSheet") != "true") return
        val image = tag("sheet").captureToImage().asAndroidBitmap()
        File(compose.activity.getExternalFilesDir(null), name).outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun realSheetShowsMixedAndPureObjectsAndEmptyTextCanSubmit() {
        val icon = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        var current by mutableStateOf(plan(text("Short input"), icon))
        val computer = PairedTarget(uuid(), uuid(), online.address, online.port, alias = "Office PC")
        var foreground by mutableStateOf<ForegroundApplication?>(null)
        val paired = online.copy(pairedTargets = listOf(computer), selectedHostId = computer.hostId)
        var ref by mutableStateOf<String?>(request.ref)
        val actions = mutableListOf<InputEvent>()
        compose.setContent {
            SayInTheme {
                Scaffold {
                    InputActionSheet(ref, paired.copy(input = current, foregroundApplication = foreground),
                        true, { actions += it }, { ref = it }, {})
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-preview").fetchSemanticsNodes().isNotEmpty() }
        tag("app-name").assertIsDisplayed().assertTextEquals(current.application.name)
        tag("app-icon").assertIsDisplayed()
        compose.onNodeWithText(computer.displayName, substring = true).assertDoesNotExist()
        tag("text").assertTextEquals("Short input")
        tag("objects").assertDoesNotExist()
        tag("cancel").assertHeightIsAtLeast(48.dp)
        tag("confirm").assertHeightIsAtLeast(48.dp)
        compose.runOnIdle { foreground = ForegroundApplication("Other app", icon) }
        tag("app-icon").assertIsDisplayed()
        compose.runOnIdle {
            foreground = ForegroundApplication(current.application.name, icon)
            current = plan(text("Caption", 2))
        }
        tag("app-name").assertTextEquals(current.application.name)
        tag("app-icon").assertDoesNotExist()
        tag("text").assertTextEquals("Caption")
        tag("objects").assertIsDisplayed()
        captureSheet("input-sheet.png")
        compose.runOnIdle { current = plan(text("", 1)) }
        tag("text").assertDoesNotExist()
        tag("objects").assertIsDisplayed()
        compose.runOnIdle { current = plan(InputCard.Empty) }
        compose.onNodeWithText(label(R.string.input_empty)).assertIsDisplayed()
        tag("skip").assertIsOff().performClick().assertIsOn()
        tag("confirm").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertNull(ref)
            assertEquals(listOf(InputEvent.Confirm(request.ref, true)), actions.filterIsInstance<InputEvent.Confirm>())
        }
    }

    @Test fun largeDarkPreviewExpandsAndCollapsesWithActionsReachable() {
        val long = plan(text("中😀 文 ".repeat(60), truncated = true)).copy(application = ForegroundApplication("Long editor name ".repeat(5)))
        compose.setContent {
            SayInTheme(dark = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.7f)) {
                    Box(Modifier.size(320.dp, 480.dp)) { InputSheetContent(long, online, {}, {}, {}) }
                }
            }
        }
        tag("app-name").assertIsDisplayed().assertTextEquals(long.application.name)
        tag("expand").performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.input_limit)).performScrollTo().assertIsDisplayed()
        tag("confirm").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        tag("expand").performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.input_limit)).assertDoesNotExist()
    }

    @Test fun rejectedExecutionRequiresFreshPreviewAndEnglishLandscapeActionsStayReachable() {
        val receipt = InputReceipt(uuid(), DesktopInputAction.Submit, InputMethod.Enter)
        val failed = InputState.Finished(receipt, "rejected", "action_expired", false, direct = true)
        val events = mutableListOf<InputEvent>()
        val english = compose.activity.createConfigurationContext(Configuration(compose.activity.resources.configuration).apply {
            setLocale(java.util.Locale.ENGLISH)
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }).resources
        var landscape by mutableStateOf(false)
        val limited = plan(InputCard.Unavailable).copy(request = request.copy(action = DesktopInputAction.Clear, skip = true),
            method = InputMethod.Keyboard)
        compose.setContent {
            SayInTheme {
                Scaffold {
                    if (!landscape) InputActionSheet(null, online.copy(input = failed), true, { events += it }, {}, {})
                    else CompositionLocalProvider(LocalResources provides english) {
                        Box(Modifier.size(390.dp, 240.dp)) { InputSheetContent(limited, online, {}, {}, {}) }
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-confirm").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label(R.string.input_expired)).assertIsDisplayed()
        tag("app-name").assertDoesNotExist()
        tag("skip").assertDoesNotExist()
        tag("confirm").performClick()
        compose.runOnIdle {
            assertEquals(InputEvent.Dismiss(receipt.id), events.first())
            val retry = events.filterIsInstance<InputEvent.Inspect>().single()
            assertTrue(retry.force)
            assertNotEquals(receipt.id, retry.ref)
            assertTrue(events.none { it is InputEvent.Confirm })
            landscape = true
        }
        compose.onNodeWithText("Clear input").performScrollTo().assertIsDisplayed()
        tag("app-name").assertTextEquals(limited.application.name)
        tag("confirm").assertTextEquals("Clear")
        compose.onNodeWithText(english.getString(R.string.input_keyboard_help)).performScrollTo().assertIsDisplayed()
        tag("skip").assertDoesNotExist()
        tag("confirm").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        tag("cancel").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun passwordAndTerminalDoNotOfferBypass() {
        var current by mutableStateOf<InputState.Dialog>(InputState.Inspecting(request))
        var checks = 0
        var confirmed = 0
        compose.setContent { SayInTheme { Scaffold {
            InputActionSheet(current.request.ref, online.copy(input = current), true, { event ->
                when (event) {
                    is InputEvent.Confirm -> confirmed++
                    is InputEvent.Inspect -> checks++
                    else -> Unit
                }
            }, {}, {})
        } } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-confirm").fetchSemanticsNodes().isNotEmpty() }
        tag("app-name").assertDoesNotExist()
        compose.runOnIdle { current = InputState.Blocked(request, "protected_field", InputCard.Password) }
        compose.onNodeWithText(label(R.string.input_password)).assertIsDisplayed()
        tag("app-name").assertDoesNotExist()
        tag("skip").assertDoesNotExist()
        tag("confirm").performClick()
        compose.runOnIdle {
            assertEquals(1, checks)
            assertEquals(0, confirmed)
            current = plan(InputCard.Unavailable).copy(request = request.copy(ref = uuid()), surface = InputSurface.Window)
        }
        compose.onNodeWithText(label(R.string.input_window_help)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.input_terminal_check)).assertIsDisplayed()
        tag("app-name").assertTextEquals("Test editor")
        tag("skip").assertDoesNotExist()
        tag("preview").assertDoesNotExist()
        tag("terminal-line").assertDoesNotExist()
        tag("confirm").assertTextEquals(label(R.string.input_enter)).performClick()
        compose.runOnIdle {
            assertEquals(1, confirmed)
            current = plan(InputCard.Unavailable).copy(request = request.copy(ref = uuid()), surface = InputSurface.Terminal,
                application = ForegroundApplication("Windows Terminal"))
        }
        compose.onNodeWithText(label(R.string.input_enter_question)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.input_terminal_check)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.input_enter_help)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.input_window_help)).assertDoesNotExist()
        tag("app-name").assertTextEquals("Windows Terminal")
        tag("preview").assertDoesNotExist()
        tag("skip").assertDoesNotExist()
        tag("terminal-escape").assertDoesNotExist()
        tag("terminal-line").assertDoesNotExist()
        tag("confirm").assertTextEquals(label(R.string.input_enter))
        captureSheet("terminal-submit.png")
        tag("confirm").performClick()
        compose.runOnIdle {
            assertEquals(2, confirmed)
            current = plan(InputCard.Unavailable)
        }
        tag("skip").assertIsOff()
        tag("preview").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.input_unavailable)).assertIsDisplayed()
    }

    @Test fun bothActionsReviewAnUncertainImeOnceAndKeepTheirSkipPreference() {
        val encoded = InstrumentationRegistry.getInstrumentation().context.assets.open("status-budget-with-icon.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("application").getString("icon_webp") }
        val name = "input-test-" + uuid()
        val preferences = compose.activity.getSharedPreferences(name, Context.MODE_PRIVATE)
        val key = uuid() + "/" + uuid()
        val state = MutableStateFlow(online)
        val sent = mutableListOf<Pair<String, JSONObject>>()
        val owner = InputCoordinator(state, preferences, { kind, value -> sent += kind to value }, {}, {})
        try {
            assertTrue(preferences.edit().putBoolean("submit", true).putBoolean("clear", true).commit())
            compose.setContent {
                SayInTheme {
                    val current by state.collectAsState()
                    Scaffold {
                        val ref = (current.input as? InputState.Dialog)?.request?.ref
                        InputActionSheet(ref, current, true, { event ->
                            if (event is InputEvent.Confirm) owner.handle(event, key)
                            owner.handle(event, key)
                        }, {}, { error("Review must offer the requested action") })
                    }
                }
            }
            for (action in listOf(DesktopInputAction.Submit, DesktopInputAction.Clear)) {
                val submit = action == DesktopInputAction.Submit
                val method = if (submit) "enter" else "selection_delete"
                val ref = uuid()
                val id = uuid()
                compose.runOnIdle {
                    owner.handle(InputEvent.Inspect(ref, action, online.receptionScope, force = submit), key)
                    val reply = JSONObject().put("ref", ref).put("action", action.wire).put("id", id)
                        .put("method", method).put("surface", "editable_text").put("application", "Microsoft Edge")
                        .put("icon_webp", encoded)
                        .put("availability", "confirm_ime_uncertain")
                    if (submit) reply.put("snapshot", JSONObject().put("kind", "readable").put("text", "输入测试")
                        .put("truncated", false).put("inline_object_hint", false).put("inline_objects_complete", true)
                        .put("inline_object_count", 0))
                    owner.inspected(reply, key)
                    assertEquals("input.inspect", sent.single().first)
                    assertEquals(submit, sent.single().second.getBoolean("preview"))
                }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-app-name").fetchSemanticsNodes().isNotEmpty() }
                tag("app-name").assertTextEquals("Microsoft Edge")
                tag("app-icon").assertIsDisplayed()
                tag("skip").assertDoesNotExist()
                compose.onNodeWithText(label(R.string.input_ime_review)).assertIsDisplayed()
                compose.onNodeWithText(label(if (submit) R.string.input_submit_help else R.string.input_clear_help)).assertIsDisplayed()
                if (submit) {
                    tag("text").assertTextEquals("输入测试")
                    captureSheet("ime-submit.png")
                } else tag("text").assertDoesNotExist()
                tag("confirm").assertTextEquals(label(if (submit) R.string.input_submit else R.string.input_clear)).performClick()
                compose.runOnIdle {
                    val execute = sent.single { it.first == "input.execute" }.second
                    assertEquals(1, execute.length())
                    assertEquals(id, execute.getString("id"))
                    assertFalse((state.value.input as InputState.Executing).direct)
                    assertTrue(owner.result(key, JSONObject().put("id", id).put("action", action.wire)
                        .put("method", method).put("status", "requested").put("request_rev", "1")))
                    assertEquals(mapOf("submit" to true, "clear" to true), preferences.all)
                    sent.clear()
                }
            }
        } finally { compose.activity.deleteSharedPreferences(name) }
    }

    @Test fun terminalLineChoiceIsScopedToOneConfirmationAndSurvivesReceiptRecovery() {
        val name = "input-test-" + uuid()
        val preferences = compose.activity.getSharedPreferences(name, Context.MODE_PRIVATE)
        val key = uuid() + "/" + uuid()
        val state = MutableStateFlow(online)
        val sent = mutableListOf<Pair<String, JSONObject>>()
        val queried = mutableListOf<String>()
        fun coordinator() = InputCoordinator(state, preferences, { kind, value -> sent += kind to value }, { queried += it }, {})
        val owner = coordinator()
        preferences.edit().putBoolean("clear", true).commit()
        fun offer(method: String, force: Boolean = false): String {
            val ref = uuid()
            val alternate = uuid()
            owner.handle(InputEvent.Inspect(ref, DesktopInputAction.Clear, online.receptionScope, force), key)
            val reply = JSONObject().put("ref", ref).put("id", uuid()).put("application", "Windows Terminal")
                .put("action", "clear").put("surface", "terminal").put("method", method)
                .put("availability", "confirm_required").put("alternate_id", alternate)
            if (force) reply.put("snapshot", JSONObject().put("kind", "unavailable"))
            owner.inspected(reply, key)
            return alternate
        }
        try {
            val selected = offer("terminal_escape")
            compose.setContent { SayInTheme { Scaffold {
                val current by state.collectAsState()
                val ref = (current.input as? InputState.Confirming)?.request?.ref
                InputActionSheet(ref, current, true, { event ->
                    if (event is InputEvent.Confirm) repeat(2) { owner.handle(event, key) }
                }, {}, {})
            } } }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-terminal-line").fetchSemanticsNodes().isNotEmpty() }
            tag("skip").assertDoesNotExist()
            tag("preview").assertDoesNotExist()
            tag("confirm").assertTextEquals(label(R.string.input_clear))
            val bounds = tag("confirm").getUnclippedBoundsInRoot()
            compose.onNodeWithText(label(R.string.input_escape_help)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.input_escape_hint)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.input_line_help)).assertDoesNotExist()
            tag("terminal-escape").assertTextEquals(label(R.string.input_escape_option)).assertIsSelected()
                .assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
            captureSheet("terminal-escape.png")
            tag("terminal-line").assertTextEquals(label(R.string.input_line_option)).assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
            tag("terminal-escape").assertIsNotSelected()
            compose.onNodeWithText(label(R.string.input_escape_help)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.input_line_help)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.input_line_hint)).assertIsDisplayed()
            assertEquals(bounds, tag("confirm").getUnclippedBoundsInRoot())
            compose.runOnIdle { assertTrue(sent.none { it.first == "input.execute" }) }
            captureSheet("terminal-clear.png")
            tag("confirm").assertTextEquals(label(R.string.input_clear)).performClick()
            compose.runOnIdle {
                val payload = sent.single { it.first == "input.execute" }.second
                assertEquals(1, payload.length())
                assertEquals(selected, payload.getString("id"))
                state.value = online
                val restored = coordinator()
                restored.recover(key)
                assertEquals(listOf(selected), queried)
                assertTrue(restored.result(key, JSONObject().put("id", selected).put("action", "clear")
                    .put("method", "terminal_line").put("status", "requested").put("request_rev", "1")))
                assertEquals(InputMethod.TerminalLine, (state.value.input as InputState.Finished).pending.method)
                assertEquals(mapOf("clear" to true), preferences.all)
                offer("terminal_escape")
            }
            tag("terminal-line").assertIsNotSelected()
            tag("terminal-escape").assertIsSelected()
            var escapeId = ""
            compose.runOnIdle {
                owner.handle(InputEvent.Dismiss((state.value.input as InputState.Confirming).request.ref), key)
                escapeId = offer("terminal_line", force = true)
                assertTrue(preferences.getBoolean("clear", false))
            }
            tag("terminal-line").assertIsSelected().performClick().assertIsSelected()
            tag("confirm").assertTextEquals(label(R.string.input_clear))
            tag("terminal-escape").assertIsNotSelected().performClick().assertIsSelected()
            compose.onNodeWithText(label(R.string.input_escape_help)).assertIsDisplayed()
            tag("confirm").assertTextEquals(label(R.string.input_clear)).performClick()
            compose.runOnIdle {
                assertEquals(listOf(selected, escapeId), sent.filter { it.first == "input.execute" }.map { it.second.getString("id") })
                assertTrue(preferences.getBoolean("clear", false))
                state.value = online.copy(input = plan(InputCard.Unavailable).copy(
                    request = request.copy(action = DesktopInputAction.Clear), surface = InputSurface.Terminal,
                    method = InputMethod.Escape))
            }
            tag("terminal-line").assertDoesNotExist()
            tag("terminal-escape").assertDoesNotExist()
            compose.onNodeWithText(label(R.string.input_escape_hint)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.input_escape_help)).assertIsDisplayed()
            tag("confirm").assertTextEquals(label(R.string.input_clear))
        } finally {
            compose.activity.deleteSharedPreferences(name)
        }
    }

    @Test fun longPressHasAnAccessibleActionAndDoesNotAlsoTriggerShortPress() {
        var clicks = 0
        var holds = 0
        compose.setContent { SayInTheme {
            InputToolButton(DraftTool.ClearInput, DraftToolSurface.Quick, true, { clicks++ }, { holds++ })
        } }
        tag("clear").performClick()
        tag("clear").performTouchInput { longClick(durationMillis = 900) }
        tag("clear").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle {
            assertEquals(1, clicks)
            assertEquals(2, holds)
        }
    }

    @Test fun preferencesCancellationDirectExecutionAndRecoveryNeverPersistPreviewOrRepeatKeys() {
        val context = compose.activity
        val name = "input-test-" + uuid()
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val key = uuid() + "/" + uuid()
        val state = MutableStateFlow(online)
        val sent = mutableListOf<Pair<String, JSONObject>>()
        val queries = mutableListOf<String>()
        fun coordinator() = InputCoordinator(state, preferences, { kind, value -> sent += kind to value }, { queries += it }, {})
        var owner = coordinator()
        fun inspect(force: Boolean = false, action: DesktopInputAction = DesktopInputAction.Submit): String {
            val ref = uuid()
            owner.handle(InputEvent.Inspect(ref, action, online.receptionScope, force), key)
            return ref
        }
        fun reply(ref: String, preview: Boolean, terminal: Boolean = false): String {
            val id = uuid()
            val frame = JSONObject().put("ref", ref).put("id", id).put("application", "Test")
                .put("action", "submit").put("method", "enter").put("surface", if (terminal) "terminal" else "editable_text")
                .put("availability", if (terminal) "confirm_required" else "ready")
            if (preview) frame.put("snapshot", JSONObject().put("kind", "readable").put("text", "private-marker")
                .put("truncated", false).put("inline_object_hint", false).put("inline_objects_complete", true)
                .put("inline_object_count", 0))
            owner.inspected(frame, key)
            return id
        }
        fun finish(id: String) {
            val frame = JSONObject().put("id", id).put("action", "submit").put("method", "enter")
                .put("request_rev", "1").put("status", "requested")
            assertTrue(owner.result(key, frame))
            assertFalse(owner.result(key, frame))
        }
        try {
            val cancelled = inspect()
            reply(cancelled, true)
            owner.handle(InputEvent.Dismiss(cancelled), key)
            assertTrue(preferences.all.isEmpty())
            val ref = inspect()
            val id = reply(ref, true)
            repeat(2) { owner.handle(InputEvent.Confirm(ref, true), key) }
            assertEquals(1, sent.count { it.first == "input.execute" })
            assertFalse(preferences.all.toString().contains("private-marker"))
            assertFalse(state.value.toString().contains("private-marker"))
            owner.handle(InputEvent.Timeout(id, false), key)
            owner.handle(InputEvent.Timeout(id, false), key)
            assertEquals(listOf(id), queries)
            finish(id)
            val direct = inspect()
            assertFalse(sent.last().second.getBoolean("preview"))
            val next = reply(direct, false)
            assertTrue(state.value.input is InputState.Executing)
            assertEquals(2, sent.count { it.first == "input.execute" })
            state.value = online
            owner = coordinator()
            owner.recover("other/host")
            owner.recover(key)
            assertEquals(listOf(id, next), queries)
            finish(next)
            val terminal = inspect()
            reply(terminal, false, true)
            assertTrue((state.value.input as InputState.Confirming).required)
            owner.handle(InputEvent.Dismiss(terminal), key)
            val clear = inspect(action = DesktopInputAction.Clear)
            assertTrue(sent.last().second.getBoolean("preview"))
            owner.handle(InputEvent.Dismiss(clear), key)
            val held = inspect(force = true)
            reply(held, true)
            assertTrue((state.value.input as InputState.Confirming).request.skip)
            owner.handle(InputEvent.Dismiss(held), key)
            assertTrue(preferences.getBoolean("submit", false))
            val restore = inspect(force = true)
            val resetId = reply(restore, true)
            owner.handle(InputEvent.Confirm(restore, false), key)
            finish(resetId)
            assertFalse(preferences.getBoolean("submit", true))
            val delayed = inspect()
            owner.handle(InputEvent.Timeout(delayed, false), key)
            reply(delayed, true)
            assertTrue(state.value.input is InputState.Blocked)
            assertEquals(3, sent.count { it.first == "input.execute" })
        } finally { context.deleteSharedPreferences(name) }
    }
}
