package seeyuer.sayin.data

import android.content.Context
import android.graphics.Bitmap
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import seeyuer.sayin.designsystem.SayInTheme
import seeyuer.sayin.ui.DraftTool
import seeyuer.sayin.ui.DraftToolSurface
import seeyuer.sayin.ui.InputActionSheet
import seeyuer.sayin.ui.InputToolButton
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Only the companion Rust test creates the marked EDIT, browser page or terminal recorder. */
class InputActionTransportTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun markedWindowsInput() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName == "seeyuer.sayin.imagetest")
        val tag = validId(checkNotNull(args.getString("inputFixture")))
        val fixture = checkNotNull(args.getString("inputSurface"))
        check(fixture in setOf("edit", "browserIme", "terminal"))
        val terminal = fixture == "terminal"
        val namespace = "input-${UUID.randomUUID()}-"
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String) = target.getDatabasePath(namespace + name)
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(namespace + name, mode)
        }
        val repository = SayInRepository(context, HostDiscovery { _, _ -> emptyList() })
        fun phase(label: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("actionTiming", label)
        })
        suspend fun await(predicate: (ClientState) -> Boolean) = withTimeout(15_000) {
            repository.state.first { state -> check(state.issue == null); predicate(state) }
        }
        val requests = Channel<Pair<InputEvent.Inspect, Long>>(1)
        val confirms = Channel<Long>(1)
        val results = Channel<Pair<ClientState, Long>>(1)
        var activity: ActivityScenario<ComponentActivity>? = null
        try {
            await { it.connection == Connection.OFFLINE }
            repository.foreground(true)
            repository.pairCode(checkNotNull(args.getString("fixtureAddress")), checkNotNull(args.getString("fixturePort")),
                checkNotNull(args.getString("fixtureCode")))
            check(await { it.ready }.inputSupported)
            phase("paired")
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "am start -W -n ${target.packageName}/androidx.activity.ComponentActivity",
            ).use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
            activity = ActivityScenario.launch(ComponentActivity::class.java)
            activity.onActivity { host ->
                host.setContent {
                    val state by repository.state.collectAsState()
                    var ref by remember { mutableStateOf<String?>(null) }
                    SayInTheme {
                        Scaffold {
                            Row {
                                for (action in DesktopInputAction.entries) {
                                    val tool = if (action == DesktopInputAction.Submit) DraftTool.SubmitInput else DraftTool.ClearInput
                                    InputToolButton(tool, DraftToolSurface.Page, !state.inputBusy, {
                                        val id = UUID.randomUUID().toString()
                                        val event = InputEvent.Inspect(id, action, state.receptionScope, false)
                                        check(requests.trySend(event to SystemClock.elapsedRealtimeNanos()).isSuccess)
                                        ref = id
                                        repository.input(event)
                                    }, { error("Unexpected long press") })
                                }
                            }
                            // An inspection must carry its own app identity even before the
                            // first foreground notification, or after that hint expires.
                            InputActionSheet(ref, state.copy(foregroundApplication = null), true, { event ->
                                if (event is InputEvent.Confirm) {
                                    check(confirms.trySend(SystemClock.elapsedRealtimeNanos()).isSuccess)
                                    // Simulate a duplicate delivery of this exact confirmation.
                                    repository.input(event)
                                }
                                if (event is InputEvent.Dismiss && (state.input as? InputState.Finished)?.pending?.id == event.id) {
                                    check(results.trySend(state to SystemClock.elapsedRealtimeNanos()).isSuccess)
                                }
                                repository.input(event)
                            }, { ref = it }, { error("Unexpected disconnect") })
                        }
                    }
                }
            }
            val actions = if (terminal) listOf(DesktopInputAction.Clear, DesktopInputAction.Clear, DesktopInputAction.Submit)
                else listOf(DesktopInputAction.Submit, DesktopInputAction.Clear)
            for ((index, action) in actions.withIndex()) {
                compose.onNodeWithTag("input-${action.wire}").performTouchInput { click() }
                val (request, start) = withTimeout(5_000) { requests.receive() }
                check(request.action == action)
                val ref = request.ref
                phase("inspecting")
                val plan = await { it.input is InputState.Confirming || it.input is InputState.Blocked }.input
                check(plan is InputState.Confirming && plan.request.ref == ref && !plan.direct)
                if (terminal) {
                    check(plan.surface == InputSurface.Terminal && plan.card == InputCard.Unavailable && plan.required)
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-app-name").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("input-app-name").assertTextEquals(plan.application.name)
                    val line = compose.onNodeWithTag("input-terminal-line")
                    val escape = compose.onNodeWithTag("input-terminal-escape")
                    if (action == DesktopInputAction.Clear) {
                        check(plan.method == InputMethod.Escape && plan.alternateId != null)
                        line.assertIsNotSelected()
                        escape.assertIsSelected()
                        if (index == 0) {
                            line.performTouchInput { click() }
                            line.assertIsSelected()
                            escape.assertIsNotSelected()
                        }
                    } else {
                        check(plan.method == InputMethod.Enter && plan.alternateId == null)
                        line.assertDoesNotExist()
                        escape.assertDoesNotExist()
                    }
                    compose.onNodeWithTag("input-preview").assertDoesNotExist()
                    compose.onNodeWithTag("input-skip").assertDoesNotExist()
                } else {
                    check(plan.card is InputCard.Readable)
                    if (fixture == "browserIme") {
                        check(plan.card.text.startsWith("SayIn-$tag") && plan.card.text.length > "SayIn-$tag".length)
                        check(plan.reviewComposition && plan.required)
                        check(plan.method == if (action == DesktopInputAction.Submit) InputMethod.Enter else InputMethod.Selection)
                    } else {
                        check(plan.application.name.startsWith("network-"))
                        check(plan.card.text == "SayIn 测试 😀 $tag")
                    }
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("input-text").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("input-text").assertIsDisplayed().assertTextEquals(plan.card.text)
                    if (fixture == "browserIme") {
                        compose.onNodeWithTag("input-skip").assertDoesNotExist()
                        val icon = checkNotNull(plan.application.icon)
                        check(icon.width == 48 && icon.height == 48)
                        compose.onNodeWithTag("input-app-name").assertTextEquals(plan.application.name)
                        compose.onNodeWithTag("input-app-icon").assertIsDisplayed()
                    }
                }
                val chosen = requireNotNull(plan.choice(terminal && index == 0))
                if ((terminal || fixture == "browserIme") && args.getString("captureSheet") == "true") {
                    val name = if (terminal) "terminal-${chosen.method.wire}" else "edge-${action.wire}"
                    val sheet = compose.onNodeWithTag("input-sheet").captureToImage().asAndroidBitmap()
                    File(target.getExternalFilesDir(null), "$name.png").outputStream().use {
                        check(sheet.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
                val visible = SystemClock.elapsedRealtimeNanos()
                compose.onNodeWithTag("input-confirm").performTouchInput { click() }
                val verified = withTimeout(5_000) { confirms.receive() }
                phase("confirmed")
                // Advance the Compose test clock while waiting for the result feedback effect.
                var observed: Pair<ClientState, Long>? = null
                compose.waitUntil(15_000) {
                    observed = results.tryReceive().getOrNull()
                    observed != null
                }
                val (done, elapsed) = checkNotNull(observed)
                val result = done.input
                check(result is InputState.Finished && result.pending.id == chosen.id && result.pending.method == chosen.method)
                check(result.status == if (terminal || action == DesktopInputAction.Submit) "requested" else "cleared")
                check(done.history.isEmpty() && done.savedDraft == null)
                InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                    putString("actionTiming", "${action.wire} visibleUs=${(visible-start)/1000} resultUs=${(elapsed-verified)/1000}")
                })
                await { it.input == null }
            }
            check(context.getSharedPreferences("input_actions", 0).all.values.none { it.toString().contains(tag) })
            check(repository.loadSpeakingDraft() == null)
        } finally {
            activity?.close()
            repository.close()
            target.deleteDatabase(namespace + "sayin-outbox.db")
            for (name in listOf("sayin_paired_host", "input_actions")) target.deleteSharedPreferences(namespace + name)
            imageStorageDirectory(context).deleteRecursively()
        }
    }
}
