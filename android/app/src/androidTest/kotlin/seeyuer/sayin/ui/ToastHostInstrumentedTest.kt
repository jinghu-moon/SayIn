package seeyuer.sayin.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import seeyuer.miuix.component.ToastAction
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastHost
import seeyuer.miuix.component.ToastHostState
import seeyuer.miuix.component.ToastTone
import seeyuer.miuix.design.R as DesignR
import seeyuer.miuix.theme.NeutralMiuixTheme
import seeyuer.sayin.R
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.DesktopInputAction
import seeyuer.sayin.data.InputMethod
import seeyuer.sayin.data.InputReceipt
import seeyuer.sayin.data.InputState
import seeyuer.sayin.designsystem.SayInTheme
import top.yukonga.miuix.kmp.basic.Text

class ToastHostInstrumentedTest {
    @get:Rule(order = 0)
    val foreground = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val name = instrumentation.targetContext.packageName
            check(name == "seeyuer.sayin.imagetest")
            instrumentation.uiAutomation.executeShellCommand("am start -W -n $name/androidx.activity.ComponentActivity")
                .use { pipe -> FileInputStream(pipe.fileDescriptor).use { it.readBytes() } }
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun duplicateReturnsDisplayedIdAndLoadingUpdatesInPlace() {
        val state = ToastHostState()
        var actions = 0
        compose.setContent { NeutralMiuixTheme(brand = Color.Blue) { ToastHost(state) } }
        compose.runOnIdle {
            val id = state.show(ToastData("Preparing", ToastTone.Loading, dedupeKey = "task"))
            val merged = state.show(ToastData("Preparing", ToastTone.Loading, dedupeKey = "task"))
            assertEquals(id, merged)
        }
        compose.onNodeWithText("Preparing ×2").assertIsDisplayed()
        val bounds = compose.onNodeWithText("Preparing ×2").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            val id = state.show(ToastData("Preparing", ToastTone.Loading, dedupeKey = "task"))
            assertTrue(state.update(id, ToastData("Saved", ToastTone.Success, durationMillis = null,
                action = ToastAction("Open") { actions++ })))
        }
        compose.onNodeWithText("Saved ×3").assertIsDisplayed()
        assertEquals(bounds.left, compose.onNodeWithText("Saved ×3").fetchSemanticsNode().boundsInRoot.left, 1f)
        compose.onNodeWithText("Open").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Saved ×3").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(1, actions) }
    }

    @Test fun gesturesMoveStackAndLeaveUnderlyingControlTouchable() {
        val state = ToastHostState()
        var underlyingClicks = 0
        compose.setContent {
            NeutralMiuixTheme(brand = Color.Blue) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomCenter).size(56.dp).testTag("under-toast")
                        .clickable { underlyingClicks++ })
                    ToastHost(state, contentPadding = PaddingValues(bottom = 72.dp))
                }
            }
        }
        compose.runOnIdle {
            state.show(ToastData("Earlier", durationMillis = null))
            state.show(ToastData("Latest", durationMillis = null))
        }
        compose.onNodeWithTag("under-toast").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, underlyingClicks) }
        val latest = compose.onNodeWithText("Latest")
        latest.performTouchInput { swipe(center, center - Offset(0f, 104.dp.toPx()), 300) }
        val earlier = compose.onNodeWithText("Earlier").assertIsDisplayed()
        earlier.performTouchInput { swipe(center, center + Offset(155.dp.toPx(), 0f), 250) }
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Earlier").fetchSemanticsNodes().isEmpty() }
        compose.onRoot().performTouchInput { click(Offset(center.x, height * .12f)) }
        latest.assertIsDisplayed().performTouchInput { swipe(center, center + Offset(0f, 100.dp.toPx()), 260) }
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Latest").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun draggingTowardBottomKeepsTheShadowOutsideTheCard() {
        val state = ToastHostState()
        var dark by mutableStateOf(false)
        compose.setContent {
            NeutralMiuixTheme(brand = Color.Blue, dark = dark) {
                Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF181818) else Color.White)) {
                    ToastHost(state, contentPadding = PaddingValues(bottom = 100.dp))
                }
            }
        }
        compose.runOnIdle { state.show(ToastData("Drag shadow", durationMillis = null)) }
        val message = compose.onNodeWithText("Drag shadow")
        val close = compose.onNodeWithContentDescription(compose.activity.getString(DesignR.string.miuix_toast_close))
        val density = compose.activity.resources.displayMetrics.density
        val before = close.fetchSemanticsNode().boundsInRoot.bottom
        message.performTouchInput { down(center); moveBy(Offset(0f, 54.dp.toPx())) }
        try {
            val after = close.fetchSemanticsNode().boundsInRoot.bottom
            assertTrue("Toast did not move: ${after - before}", after - before > 24 * density)
            fun shadowAtEdges(): Pair<Int, Int> {
                val bounds = close.fetchSemanticsNode().boundsInRoot
                val screenshot = compose.onRoot().captureToImage().asAndroidBitmap()
                fun redAt(y: Float) = android.graphics.Color.red(
                    screenshot.getPixel(screenshot.width / 2, y.roundToInt()),
                )
                val background = redAt(bounds.bottom + 24 * density)
                return (background - redAt(bounds.top - 7 * density)) to
                    (background - redAt(bounds.bottom + 7 * density))
            }
            val (top, bottom) = shadowAtEdges()
            assertTrue("The dragged card should retain its shadow: top=$top, bottom=$bottom", top > 2 && bottom > 2)
            assertEquals("The shadow should stay centered on the card", top.toFloat(), bottom.toFloat(), 3f)
            compose.runOnIdle { dark = true }
            assertEquals(0 to 0, shadowAtEdges())
        } finally {
            message.performTouchInput { up() }
        }
    }

    @Test fun frontOnlyCountdownPausesWhilePressedAndThemesChange() {
        val state = ToastHostState()
        var dark by mutableStateOf(false)
        compose.setContent {
            NeutralMiuixTheme(brand = Color.Blue, dark = dark) {
                ToastHost(state)
            }
        }
        compose.runOnIdle {
            state.show(ToastData("Timed", durationMillis = 1_250))
            state.show(ToastData("Loading", ToastTone.Loading))
        }
        val loading = compose.onNodeWithText("Loading").assertIsDisplayed()
        val closeLabel = compose.activity.getString(DesignR.string.miuix_toast_close)
        val close = compose.onNodeWithContentDescription(closeLabel)
        fun colorOfCloseSurface(): Int {
            val image = close.captureToImage().asAndroidBitmap()
            return image.getPixel(image.width / 2, image.height / 8)
        }
        val light = colorOfCloseSurface()
        compose.runOnIdle { dark = true }
        assertNotEquals(light, colorOfCloseSurface())
        loading.assertIsDisplayed()
        Thread.sleep(1_300)
        close.performClick()
        val timed = compose.onNodeWithText("Timed").assertIsDisplayed()
        timed.performTouchInput { down(center) }
        Thread.sleep(1_400)
        timed.assertIsDisplayed().performTouchInput { up() }
        compose.waitUntil(4_000) { compose.onAllNodesWithText("Timed").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun hostTracksActualKeyboardInsetsWithoutCoveringControls() {
        val state = ToastHostState()
        var taps = 0
        compose.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        compose.setContent {
            NeutralMiuixTheme(brand = Color.Blue) {
                val density = LocalDensity.current
                val bottom = with(density) {
                    maxOf(WindowInsets.ime.getBottom(this), WindowInsets.navigationBars.getBottom(this)).toDp()
                }
                Box(Modifier.fillMaxSize()) {
                    BasicTextField(rememberTextFieldState(), Modifier.align(Alignment.Center).testTag("toast-keyboard-field"))
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottom)
                        .size(48.dp).testTag("toast-keyboard-control").clickable { taps++ })
                    ToastHost(state, contentPadding = PaddingValues(bottom = bottom + 56.dp))
                }
            }
        }
        compose.runOnIdle { state.show(ToastData("Keyboard notification", durationMillis = null)) }
        val close = compose.onNodeWithContentDescription(compose.activity.getString(DesignR.string.miuix_toast_close))
        val before = close.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom
        compose.onNodeWithTag("toast-keyboard-field").performClick()
        compose.waitUntil(10_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        val decor = compose.activity.window.decorView
        compose.waitUntil(5_000) {
            val ime = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            ime > 0
        }
        compose.waitForIdle()
        val after = close.fetchSemanticsNode().boundsInRoot.bottom
        val ime = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom
        assertTrue("Toast bottom before IME: $before, after: $after, IME: $ime", after < before - 60f)
        val control = compose.onNodeWithTag("toast-keyboard-control")
        assertTrue(close.fetchSemanticsNode().boundsInRoot.bottom < control.fetchSemanticsNode().boundsInRoot.top)
        control.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun inputResultsUseSayInHostAboveControlsInMainAndQuickLayouts() {
        resetIsolatedConfiguration()
        var quick by mutableStateOf(false)
        var input by mutableStateOf<InputState?>(null)
        compose.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        compose.setContent {
            SayInTheme {
                val context = LocalContext.current
                val session = remember { SpeakSession(context) }
                DisposableEffect(session) { onDispose { session.close() } }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    key(quick) {
                        Box(if (quick) Modifier.fillMaxWidth().height(500.dp) else Modifier.fillMaxSize()) {
                            SayInContent(
                                ClientState(input = input), session, rememberTestPhraseLibrary(),
                                onSend = { error("Feedback must not send") }, onHistoryAction = { _, _ -> },
                                connectionActions = { _, _ -> }, quick = quick,
                            )
                        }
                    }
                }
            }
        }
        val activity = compose.activity
        val keyboard = compose.onNodeWithTag("open-keyboard")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("open-keyboard") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        keyboard.performClick()
        fun imeBottom(): Int =
            ViewCompat.getRootWindowInsets(activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        compose.waitUntil(10_000) { imeBottom() > 180 }
        compose.runOnIdle {
            input = InputState.Finished(InputReceipt("clear", DesktopInputAction.Clear, InputMethod.Native),
                "cleared", null, false)
        }
        val close = compose.onNodeWithContentDescription(activity.getString(DesignR.string.miuix_toast_close))
        val voiceBar = compose.onNodeWithTag("voice-bar")
        fun assertAboveControls(message: Int) {
            compose.onNodeWithTag("sayin-toast-host").assertIsDisplayed()
            compose.onNodeWithText(activity.getString(message)).assertIsDisplayed()
            assertTrue(close.fetchSemanticsNode().boundsInRoot.bottom < voiceBar.fetchSemanticsNode().boundsInRoot.top)
        }
        assertAboveControls(R.string.input_cleared)
        close.performClick()
        compose.runOnIdle {
            WindowInsetsControllerCompat(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitUntil(5_000) { imeBottom() == 0 }
        compose.runOnIdle {
            quick = true
            input = InputState.Finished(InputReceipt("submit", DesktopInputAction.Submit, InputMethod.Enter),
                "requested", null, false)
        }
        assertAboveControls(R.string.input_entered)
        compose.onNodeWithText(activity.getString(R.string.input_cleared)).assertDoesNotExist()
    }
}
