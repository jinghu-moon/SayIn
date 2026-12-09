package seeyuer.sayin.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import seeyuer.sayin.R
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.ImageBatchProgress
import seeyuer.sayin.data.ImageMetadata
import seeyuer.sayin.data.ImageMime
import seeyuer.sayin.data.ImageReference
import seeyuer.sayin.data.ImageSelection
import seeyuer.sayin.data.ImageSelectionItem
import seeyuer.sayin.data.LocalImageDraft
import seeyuer.sayin.data.imageDigest
import seeyuer.sayin.designsystem.VoiceLinkTheme
import top.yukonga.miuix.kmp.basic.Scaffold

class ImageSheetLayoutInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @get:Rule(order = 0)
    val foreground = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "seeyuer.sayin.imagetest")
            instrumentation.uiAutomation.executeShellCommand(
                "am start -W -n ${context.packageName}/androidx.activity.ComponentActivity"
            ).use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun capturesPickerPreviewAndUploadWithFixedImages() {
        resetIsolatedConfiguration()
        val ready = ClientState(
            paired = true, connection = Connection.ONLINE, paused = false, active = true,
            target = "image-sheet-layout", revision = "1", imageSupported = true,
        )
        var state by mutableStateOf(ready)
        var viewport by mutableStateOf(Viewport.Device)
        val output = checkNotNull(context.getExternalFilesDir("image-sheet-layout"))
        val fixtureDir = File(context.filesDir, "test-images").apply { mkdirs() }
        val portrait = draft(450, 1000)
        val landscape = draft(960, 432)
        val square = draft(480, 480)
        val long = draft(270, 960)
        val wide = draft(1440, 320)
        val files = listOf(landscape, square).map { image ->
            File.createTempFile("layout-", ".png", fixtureDir).apply { writeBytes(image.preview) }
        }
        val items = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fixtures", it) }
        val samples = JSONArray()
        try {
            compose.setContent {
                VoiceLinkTheme {
                    key(viewport) {
                        when (viewport) {
                            Viewport.Main, Viewport.Quick -> {
                                val context = LocalContext.current
                                val session = remember { SpeakSession(context) }
                                DisposableEffect(session) { onDispose { session.close() } }
                                val quick = viewport == Viewport.Quick
                                Box(if (quick) Modifier.fillMaxWidth().height(500.dp) else Modifier.fillMaxSize()) {
                                    VoiceLinkContent(state, session, rememberTestPhraseLibrary(),
                                        { error("A layout probe cannot send text") },
                                        { _, _ -> }, {}, quick = quick,
                                        onSendImage = { _, _, _ -> error("A layout probe cannot send images") },
                                    )
                                }
                            }
                            else -> {
                                val size = when (viewport) {
                                    Viewport.Narrow -> Modifier.size(320.dp, 640.dp)
                                    Viewport.Short -> Modifier.size(384.dp, 320.dp)
                                    else -> Modifier.fillMaxSize()
                                }
                                Box(size) {
                                    Scaffold { ImageInputSheet(true, state, true, {}, { _, _, _ -> }, {}) }
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag("image-input").assertIsDisplayed()
            samples.put(capture(output, "picker"))
            for ((label, image) in listOf(
                "portrait" to portrait, "landscape" to landscape, "square" to square,
                "long" to long, "wide" to wide,
            )) {
                val start = compose.runOnIdle {
                    state = ready.copy(imageSelection = selection(image))
                    SystemClock.elapsedRealtime()
                }
                awaitDimensions(image)
                awaitPreviewEdges()
                val observed = SystemClock.elapsedRealtime() - start
                samples.put(capture(output, label).put("previewObservationMs", observed))
                compose.onNodeWithTag("image-send").assertIsDisplayed()
            }
            compose.runOnIdle {
                state = ready.copy(imageSelection = selection(portrait, items), imageBatch = ImageBatchProgress(3))
            }
            compose.onNodeWithTag("image-preview-pager").assertIsDisplayed()
            samples.put(capture(output, "three-images"))
            compose.runOnIdle {
                state = ready.copy(
                    imageSelection = selection(portrait, items), imageBatch = ImageBatchProgress(3, active = true),
                    imageBusy = true, imageProgress = portrait.preview.size / 2,
                )
            }
            compose.onNodeWithTag("image-upload-progress").performScrollTo().assertIsDisplayed()
            samples.put(capture(output, "upload"))
            for (surface in listOf(Viewport.Main, Viewport.Quick, Viewport.Narrow, Viewport.Short)) {
                compose.runOnIdle {
                    state = ready
                    viewport = surface
                }
                val prefix = surface.name.lowercase()
                if (surface == Viewport.Main || surface == Viewport.Quick) {
                    compose.waitUntil(5_000) { compose.onAllNodesWithTag("choose-image").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag("choose-image").performClick()
                    samples.put(capture(output, "$prefix-picker"))
                }
                compose.runOnIdle { state = ready.copy(imageSelection = selection(portrait)) }
                awaitDimensions(portrait)
                samples.put(capture(output, "$prefix-portrait"))
                compose.onNodeWithTag("image-send").assertIsDisplayed()
            }
            File(output, "layout.json").writeText(samples.toString(2))
        } finally {
            files.forEach { it.delete() }
        }
    }

    private enum class Viewport { Device, Main, Quick, Narrow, Short }

    private fun selection(draft: LocalImageDraft, sources: List<android.net.Uri> = emptyList()) = ImageSelection(
        items = listOf(ImageSelectionItem(1, null, draft = draft)) +
            sources.mapIndexed { index, uri -> ImageSelectionItem(index.toLong() + 2, uri) },
        selectedId = 1,
    )

    private fun awaitPreviewEdges() {
        val node = compose.onNodeWithTag("image-preview-open")
        node.assertIsDisplayed()
        compose.waitUntil(5_000) {
            val bitmap = node.captureToImage().asAndroidBitmap()
            val centerX = bitmap.width / 2
            val centerY = bitmap.height / 2
            val edge = maxOf(1, minOf(bitmap.width, bitmap.height) / 24)
            bitmap.getPixel(centerX, edge) == Color.RED &&
                bitmap.getPixel(bitmap.width - edge - 1, centerY) == Color.GREEN &&
                bitmap.getPixel(centerX, bitmap.height - edge - 1) == Color.BLUE &&
                bitmap.getPixel(edge, centerY) == Color.MAGENTA
        }
    }

    private fun awaitDimensions(image: LocalImageDraft) {
        val metadata = image.image.metadata
        val dimensions = context.getString(R.string.image_dimensions, metadata.width, metadata.height)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(dimensions).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(output: File, label: String): JSONObject {
        val sheet = compose.onNodeWithTag("image-input").fetchSemanticsNode().boundsInRoot
        val screenshot = compose.onRoot().captureToImage().asAndroidBitmap()
        File(output, "$label.png").outputStream().use {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return JSONObject()
            .put("scenario", label)
            .put("sheetWidthPx", sheet.width)
            .put("sheetHeightPx", sheet.height)
            .put("hostHeightPx", screenshot.height)
    }

    private fun draft(width: Int, height: Int): LocalImageDraft {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val bytes = try {
            val canvas = Canvas(image)
            val paint = Paint()
            val edge = minOf(width, height) / 12f
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawColor(Color.LTGRAY)
            paint.color = Color.RED
            canvas.drawRect(0f, 0f, w, edge, paint)
            paint.color = Color.GREEN
            canvas.drawRect(w - edge, edge, w, h - edge, paint)
            paint.color = Color.BLUE
            canvas.drawRect(0f, h - edge, w, h, paint)
            paint.color = Color.MAGENTA
            canvas.drawRect(0f, edge, edge, h - edge, paint)
            ByteArrayOutputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            image.recycle()
        }
        val metadata = ImageMetadata(bytes.size, ImageMime.PNG, width, height, imageDigest(bytes))
        return LocalImageDraft(ImageReference(UUID.randomUUID().toString(), metadata), bytes)
    }
}
