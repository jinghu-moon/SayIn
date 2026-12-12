package seeyuer.sayin.ui

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.miuix.component.SegmentSelector
import seeyuer.miuix.foundation.shape.CapsuleShapes
import seeyuer.sayin.designsystem.SayInTheme

@RunWith(AndroidJUnit4::class)
class SmoothCapsuleFrameInstrumentedTest {
    @Test
    fun measureRealFrameTimesDuringSegmentSlideAndResize() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = "${instrumentation.targetContext.packageName}/androidx.activity.ComponentActivity"
        // MIUI can block ActivityScenario's launch from background instrumentation.
        instrumentation.uiAutomation.executeShellCommand("am start -W -n $host").use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            for (resize in listOf(false, true)) measureSegmentAnimation(scenario, resize)
        }
    }

    private fun measureSegmentAnimation(scenario: ActivityScenario<ComponentActivity>, resize: Boolean) {
        val completed = CountDownLatch(1)
        val durations = mutableListOf<Long>()
        var missed = 0
        var dropped = 0
        var recording = false
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, droppedReports ->
            if (recording && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                val deadline = metrics.getMetric(FrameMetrics.DEADLINE)
                if (duration > 0 && deadline > 0) {
                    durations += duration
                    if (duration > deadline) missed++
                }
                dropped += droppedReports
            }
        }
        scenario.onActivity { activity ->
            activity.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
            // This activity runs without a Compose test rule so the display drives animations.
            activity.setContent {
                val selection = remember { mutableIntStateOf(0) }
                val width = remember { mutableIntStateOf(201) }
                val height = remember { mutableIntStateOf(48) }
                SayInTheme {
                    SegmentSelector(
                        options = listOf(0, 1, 2), selected = selection.intValue,
                        onSelect = { selection.intValue = it }, label = { "${it + 1}" },
                        modifier = Modifier.width(width.intValue.dp).height(height.intValue.dp),
                        shape = CapsuleShapes.Standard,
                    )
                }
                LaunchedEffect(resize) {
                    val start = withFrameNanos { it }
                    while (true) {
                        val elapsedMs = (withFrameNanos { it } - start) / 1_000_000L
                        if (elapsedMs >= 3300L) break
                        recording = elapsedMs >= 800L
                        selection.intValue = if (elapsedMs / 275L % 2L == 0L) 0 else 2
                        if (resize) {
                            val wave = sin(elapsedMs * Math.PI / 500.0)
                            width.intValue = (206 + 44 * wave).roundToInt()
                            height.intValue = (46 + 4 * wave).roundToInt()
                        }
                    }
                    recording = false
                    completed.countDown()
                }
            }
        }
        try {
            assertTrue("real animation clock finished", completed.await(12, TimeUnit.SECONDS))
        } finally {
            scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
        }
        val sorted = durations.sorted()
        assertTrue("captured enough real frames: ${sorted.size}", sorted.size >= 20)
        fun percentile(fraction: Double) = sorted[((sorted.size - 1) * fraction).roundToInt()] / 1_000_000.0
        Log.i("SquircleComparison", "frames resize=$resize n=${sorted.size} p50Ms=${percentile(.5)} " +
            "p95Ms=${percentile(.95)} missed=$missed dropped=$dropped")
    }
}
