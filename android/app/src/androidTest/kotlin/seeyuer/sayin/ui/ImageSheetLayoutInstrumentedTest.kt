package seeyuer.sayin.ui

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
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
import seeyuer.sayin.data.LocalImageDraft
import seeyuer.sayin.data.QueuedImage
import seeyuer.sayin.data.imageDigest
import seeyuer.sayin.designsystem.SayInTheme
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
        val ready = ClientState(
            paired = true, connection = Connection.ONLINE, paused = false, active = true,
            target = "image-sheet-layout", revision = "1", imageSupported = true,
        )
        var state by mutableStateOf(ready)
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
            val media = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val resolver = context.contentResolver
            val galleryPhoto = checkNotNull(resolver.insert(media, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "SayIn-landscape-${UUID.randomUUID()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SayInTest")
            }))
            try {
                checkNotNull(resolver.openOutputStream(galleryPhoto)).use { it.write(landscape.preview) }
                assertEquals(ContentUris.parseId(galleryPhoto), ContentUris.parseId(checkNotNull(latestImage(context))))
            } finally {
                resolver.delete(galleryPhoto, null, null)
            }
            compose.setContent {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(true, state, true, {}, {}, {}, {}, {})
                    }
                }
            }
            compose.onNodeWithTag("image-input").assertIsDisplayed()
            samples.put(capture(output, "picker"))
            val layouts = listOf(
                "portrait" to portrait, "landscape" to landscape, "square" to square,
                "long" to long, "wide" to wide,
            ).map { (label, image) ->
                compose.runOnIdle { state = ready.copy(imageDraft = image) }
                awaitDimensions(image)
                compose.onNodeWithTag("image-preview-open").assertIsDisplayed()
                samples.put(capture(output, label))
                compose.onNodeWithTag("image-send").assertIsDisplayed()
                listOf("image-input", "image-preview-pager", "image-preview-metadata", "image-preview-actions", "image-send")
                    .map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
            }
            layouts.drop(1).forEach { assertEquals(layouts.first(), it) }
            compose.runOnIdle {
                state = ready.copy(imageDraft = portrait, imageBatch = ImageBatchProgress(3, queued = items.map { QueuedImage(it) }))
            }
            compose.onNodeWithTag("image-preview-pager").assertIsDisplayed()
            samples.put(capture(output, "three-images"))
            compose.runOnIdle {
                state = ready.copy(
                    imageDraft = portrait, imageBatch = ImageBatchProgress(3, active = true),
                    imageBusy = true, imageProgress = portrait.preview.size / 2,
                )
            }
            compose.onNodeWithTag("image-upload-progress").performScrollTo().assertIsDisplayed()
            samples.put(capture(output, "upload"))
            File(output, "layout.json").writeText(samples.toString(2))
        } finally {
            files.forEach { it.delete() }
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
