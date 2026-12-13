package seeyuer.sayin.ui

import android.content.Context
import android.content.res.Configuration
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
    private fun plan(card: InputCard) = InputState.Confirming(request, uuid(), "Test editor",
        InputSurface.Text, InputMethod.Enter, card)
    private fun text(value: String, count: Int = 0, truncated: Boolean = false) =
        InputCard.Readable(value, truncated, count, false, true)
    private fun tag(value: String) = compose.onNodeWithTag("input-$value")
    private fun label(value: Int) = compose.activity.getString(value)

    @Test fun realSheetShowsMixedAndPureObjectsAndEmptyTextCanSubmit() {
        var current by mutableStateOf(plan(text("Short input")))
        var ref by mutableStateOf<String?>(request.ref)
        val actions = mutableListOf<InputEvent>()
        compose.setContent {
            SayInTheme {
                Scaffold {
                    InputActionSheet(ref, online.copy(input = current), true, { actions += it }, { ref = it }, {})
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-preview").fetchSemanticsNodes().isNotEmpty() }
        tag("text").assertTextEquals("Short input")
        tag("objects").assertDoesNotExist()
        tag("cancel").assertHeightIsAtLeast(48.dp)
        tag("confirm").assertHeightIsAtLeast(48.dp)
        compose.runOnIdle { current = plan(text("Caption", 2)) }
        tag("text").assertTextEquals("Caption")
        tag("objects").assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("captureSheet") == "true") {
            val image = tag("sheet").captureToImage().asAndroidBitmap()
            File(compose.activity.getExternalFilesDir(null), "input-sheet.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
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
        val long = plan(text("中😀 文 ".repeat(60), truncated = true))
        compose.setContent {
            SayInTheme(dark = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.7f)) {
                    Box(Modifier.size(320.dp, 480.dp)) { InputSheetContent(long, online, {}, {}, {}) }
                }
            }
        }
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
        compose.onNodeWithText("Clear input?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(english.getString(R.string.input_keyboard_help)).performScrollTo().assertIsDisplayed()
        tag("skip").assertDoesNotExist()
        tag("confirm").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        tag("cancel").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun passwordAndTerminalDoNotOfferBypass() {
        var current by mutableStateOf<InputState.Dialog>(InputState.Blocked(request, "protected_field", InputCard.Password))
        var checks = 0
        var confirmed = 0
        compose.setContent { SayInTheme { key(current) { InputSheetContent(current, online, {}, { confirmed++ }, { checks++ }) } } }
        compose.onNodeWithText(label(R.string.input_password)).assertIsDisplayed()
        tag("skip").assertDoesNotExist()
        tag("confirm").performClick()
        compose.runOnIdle {
            assertEquals(1, checks)
            assertEquals(0, confirmed)
            current = plan(InputCard.Unavailable).copy(surface = InputSurface.Window)
        }
        compose.onNodeWithText(label(R.string.input_window_help)).assertIsDisplayed()
        tag("skip").assertDoesNotExist()
        tag("confirm").performClick()
        compose.runOnIdle {
            assertEquals(1, confirmed)
            current = plan(InputCard.Unavailable)
        }
        tag("skip").assertIsOff()
        compose.onNodeWithText(label(R.string.input_unavailable)).assertIsDisplayed()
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
