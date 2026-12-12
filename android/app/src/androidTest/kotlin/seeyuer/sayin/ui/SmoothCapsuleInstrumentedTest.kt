package seeyuer.sayin.ui

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import seeyuer.miuix.component.SegmentSelector
import seeyuer.miuix.foundation.shape.CapsuleShapes
import seeyuer.miuix.foundation.shape.SmoothCapsuleShape
import seeyuer.sayin.designsystem.SayInTheme
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleSurface
import kotlin.math.roundToInt
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SmoothCapsuleInstrumentedTest {
    @get:Rule(order = 0) val foregroundHost = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val host = "${instrumentation.targetContext.packageName}/androidx.activity.ComponentActivity"
            instrumentation.uiAutomation.executeShellCommand("am start -W -n $host").use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
            }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun compareMiuixAndBlossSilhouettes() {
        val backdrop = Color(0xFFE4E4E4)
        val fill = Color.White
        val tags = listOf("card-round", "card-miuix", "capsule-round", "capsule-miuix", "capsule-small-radius")
        val outlineComparison = listOf(
            "styled-round" to CircleShape,
            "styled-miuix-path" to miuixPathShape(24.dp),
            "styled-bloss" to CapsuleShapes.Standard,
        )
        val useSquircle = mutableStateOf(true)
        var shaderEnabled = false
        compose.setContent {
            CompositionLocalProvider(LocalSquircleEnabled provides useSquircle.value) {
                shaderEnabled = isSquircleEnabled()
                Column(
                    Modifier.verticalScroll(rememberScrollState()).background(backdrop).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val effects = listOf(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(fill),
                        Modifier.squircleSurface(fill, 16.dp),
                        Modifier.clip(CircleShape).background(fill),
                        Modifier.squircleSurface(fill, 24.dp),
                        Modifier.squircleSurface(fill, 16.dp),
                    )
                    for ((tag, effect) in tags.zip(effects)) {
                        Box(Modifier.width(200.dp).height(if (tag.startsWith("card")) 80.dp else 48.dp).testTag(tag).then(effect))
                    }
                    for ((tag, shape) in outlineComparison) {
                        Box(Modifier.testTag(tag).padding(6.dp)) {
                            Box(
                                Modifier.width(200.dp).height(48.dp)
                                    .dropShadow(shape, Shadow(radius = 2.5.dp, color = Color.Black.copy(alpha = .18f)))
                                    .background(fill, shape)
                                    .border(1.dp, Color(0xFF888888), shape),
                            )
                        }
                    }
                }
            }
        }

        val files = File(requireNotNull(compose.activity.getExternalFilesDir(null)), "squircle-comparison").apply { mkdirs() }
        val captures = (tags + outlineComparison.map { it.first }).associateWith { tag ->
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().captureToImage().asAndroidBitmap().also { bitmap ->
                assertEquals("opaque center for $tag", android.graphics.Color.WHITE, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                File(files, "$tag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        fun difference(a: Bitmap, b: Bitmap): Long {
            assertEquals(a.width, b.width)
            assertEquals(a.height, b.height)
            var total = 0L
            for (y in 0 until a.height) {
                for (x in 0 until a.width) {
                    val aRed = android.graphics.Color.red(a.getPixel(x, y))
                    val bRed = android.graphics.Color.red(b.getPixel(x, y))
                    total += kotlin.math.abs(aRed - bRed)
                }
            }
            return total
        }
        fun difference(first: String, second: String) = difference(captures.getValue(first), captures.getValue(second))
        val capsuleDifference = difference("capsule-round", "capsule-miuix")
        val cardDifference = difference("card-round", "card-miuix")
        val smallerRadiusDifference = difference("capsule-round", "capsule-small-radius")
        val blossDifference = difference("styled-round", "styled-bloss")
        Log.i("SquircleComparison", "shader=$shaderEnabled capsule=$capsuleDifference card=$cardDifference " +
            "smallerRadius=$smallerRadiusDifference bloss=$blossDifference")
        assertEquals("full-radius Miuix surface follows hardware capsule", 0L, capsuleDifference)
        if (shaderEnabled) assertTrue("Miuix card silhouette differs from standard 16 dp", cardDifference > 0L)
        assertTrue("reduced-radius Miuix outline differs", smallerRadiusDifference > 0L)
        assertTrue("Bloss outlined silhouette differs", blossDifference > 0L)
        compose.runOnIdle { useSquircle.value = false }
        val fallbackCard = compose.onNodeWithTag("card-miuix").performScrollTo().captureToImage().asAndroidBitmap()
        assertEquals("Miuix opt-out matches the rounded rectangle", 0L, difference(captures.getValue("card-round"), fallbackCard))
    }

    @Test
    fun measureOutlineCpuCost() {
        val density = Density(compose.activity.resources.displayMetrics.density)
        val height = 48 * density.density
        val scenarios = mapOf(
            "fixed" to listOf(Size(200 * density.density, height)),
            "changing-full" to List(64) { Size(height * (1.8f + it / 64f), height) },
            "changing-clamped" to List(64) { Size(height * (1.12f + it / 140f), height) },
        )
        val shapes = listOf("Circle" to CircleShape, "MiuixPath" to miuixPathShape(24.dp), "Bloss" to CapsuleShapes.Standard)
        fun measure(shape: Shape, sizes: List<Size>, count: Int): Double {
            val start = Debug.threadCpuTimeNanos()
            var width = 0f
            repeat(count) { index ->
                width += shape.createOutline(sizes[index % sizes.size], LayoutDirection.Ltr, density).bounds.width
            }
            val nanos = Debug.threadCpuTimeNanos() - start
            assertTrue(width > 0f && nanos > 0)
            return nanos.toDouble() / count / 1000
        }
        for ((scenario, sizes) in scenarios) {
            for ((_, shape) in shapes) measure(shape, sizes, 1024)
            val samples = shapes.associate { it.first to mutableListOf<Double>() }
            repeat(7) { batch ->
                for (i in shapes.indices) {
                    val (name, shape) = shapes[(i + batch) % shapes.size]
                    samples.getValue(name) += measure(shape, sizes, 1024)
                }
            }
            for ((name, times) in samples) {
                val sorted = times.sorted()
                Log.i("SquircleComparison", "$scenario $name CPU us/call median=${sorted[3]} range=${sorted.first()}..${sorted.last()}")
            }
        }
        BlossGeometryBenchmark.report()
    }

    @Test
    fun rasterizesStyledCapsulesAtFiveDensitiesAndAcrossHeightThreshold() {
        assertNearZeroCapsulesStayConvex()
        val density = mutableStateOf(1f)
        val height = mutableIntStateOf(23)
        val outline = mutableStateOf<Shape>(CapsuleShapes.Standard)
        val alwaysSmooth = SmoothCapsuleShape(minHeight = 0.dp)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density.value)) {
                Box(Modifier.testTag("density-capsule").background(Color(0xFFE4E4E4)).padding(6.dp)) {
                    val shape = outline.value
                    Box(
                        Modifier.width(120.dp).height(height.intValue.dp)
                            .dropShadow(shape, Shadow(radius = 2.5.dp, color = Color.Black.copy(alpha = .18f)))
                            .background(Color.White, shape)
                            .border(1.dp, Color(0xFF888888), shape),
                    )
                }
            }
        }
        val files = File(requireNotNull(compose.activity.getExternalFilesDir(null)), "squircle-comparison").apply { mkdirs() }
        val node = compose.onNodeWithTag("density-capsule")
        for (scale in listOf(1f, 2f, 2.75f, 3f, 4f)) {
            for (heightDp in listOf(23, 24, 48)) {
                compose.runOnIdle {
                    density.value = scale
                    height.intValue = heightDp
                    outline.value = CapsuleShapes.Standard
                }
                val shape = node.captureToImage().asAndroidBitmap()
                assertEquals(android.graphics.Color.WHITE, shape.getPixel(shape.width / 2, shape.height / 2))
                File(files, "styled-${scale}x-${heightDp}dp.png").outputStream().use {
                    shape.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                compose.runOnIdle { outline.value = CircleShape }
                val circle = node.captureToImage().asAndroidBitmap()
                assertEquals(shape.width, circle.width)
                assertEquals(shape.height, circle.height)
                var changed = 0
                var peak = 0
                for (y in 0 until shape.height) {
                    for (x in 0 until shape.width) {
                        val delta = abs(android.graphics.Color.red(shape.getPixel(x, y)) -
                            android.graphics.Color.red(circle.getPixel(x, y)))
                        if (delta > 0) changed++
                        peak = maxOf(peak, delta)
                    }
                }
                Log.i("SquircleComparison", "raster density=$scale heightDp=$heightDp changed=$changed peak=$peak")
                if (heightDp < 24) assertEquals("round fallback at density $scale", 0, changed)
                else assertTrue("Bloss visible in raster at density $scale height=$heightDp", changed > 0)
                if (heightDp == 23) {
                    compose.runOnIdle { outline.value = alwaysSmooth }
                    val smooth = node.captureToImage().asAndroidBitmap()
                    assertTrue("explicit height-animation profile at density $scale", !circle.sameAs(smooth))
                }
            }
        }
    }

    @Suppress("DEPRECATION") // Exercise the native Android convexity predicate directly.
    private fun assertNearZeroCapsulesStayConvex() {
        val shape = SmoothCapsuleShape(minHeight = 0.dp)
        for (height in listOf(48f, 100f, 132f, 224f)) {
            for (ratio in listOf(1.000015f, 1.000025f, 1.00005f, 1.0001f, 1.0002f)) {
                val size = Size(height * ratio, height)
                val outline = shape.createOutline(size, LayoutDirection.Ltr, Density(2.75f))
                val path = when (outline) {
                    is Outline.Generic -> outline.path
                    is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
                    else -> error("Unexpected outline $outline for $size")
                }
                assertTrue("near-zero capsule at $size must be convex", path.asAndroidPath().isConvex)
            }
        }
    }

    @Test
    fun twoThreeAndFourOptionsRenderAtBothDockingEnds() {
        compose.setContent {
            SayInTheme {
                Column {
                    for (count in 2..4) {
                        val selection = remember { mutableIntStateOf(0) }
                        SegmentSelector(
                            options = (0 until count).toList(),
                            selected = selection.intValue,
                            onSelect = { selection.intValue = it },
                            label = { "${it + 1}" },
                            modifier = Modifier.width(201.dp).height(48.dp).testTag("selector-$count"),
                            indicatorModifier = Modifier.testTag("indicator-$count"),
                            optionModifier = { Modifier.testTag("option-$count-$it") },
                            shape = CapsuleShapes.Standard,
                        )
                    }
                }
            }
        }

        val inset = (4 * compose.activity.resources.displayMetrics.density).roundToInt().toFloat()
        val files = File(requireNotNull(compose.activity.getExternalFilesDir(null)), "squircle-comparison").apply { mkdirs() }
        for (count in 2..4) {
            val selector = compose.onNodeWithTag("selector-$count").assertIsDisplayed()
            val indicator = compose.onNodeWithTag("indicator-$count", useUnmergedTree = true)
            val first = compose.onNodeWithTag("option-$count-0").assertIsSelected()
            val last = compose.onNodeWithTag("option-$count-${count - 1}")
            val track = selector.fetchSemanticsNode().boundsInRoot
            val left = selector.captureToImage()
            File(files, "selector-$count-left.png").outputStream().use {
                left.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val leftBounds = indicator.fetchSemanticsNode().boundsInRoot
            assertEquals(inset, leftBounds.left - track.left, 0f)
            assertEquals(inset, leftBounds.top - track.top, 0f)
            assertEquals(inset, track.bottom - leftBounds.bottom, 0f)
            last.performClick().assertIsSelected()
            val right = selector.captureToImage()
            File(files, "selector-$count-right.png").outputStream().use {
                right.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val rightBounds = indicator.fetchSemanticsNode().boundsInRoot
            assertEquals(inset, track.right - rightBounds.right, 0f)
            assertEquals(leftBounds.width, rightBounds.width, 0f)
            assertEquals(left.width, right.width)
            assertEquals(left.height, right.height)
            first.performClick().assertIsSelected()
        }
    }
}

private fun miuixPathShape(radius: Dp): Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(Path().apply {
            addSquircleRect(size.width, size.height, with(density) { radius.toPx() })
        })
}
