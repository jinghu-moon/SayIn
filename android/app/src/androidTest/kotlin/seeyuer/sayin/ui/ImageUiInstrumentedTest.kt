package seeyuer.sayin.ui

import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.ExternalResource
import seeyuer.sayin.R
import seeyuer.sayin.data.*
import seeyuer.sayin.designsystem.SayInTheme
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.util.UUID
import android.graphics.Bitmap
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import java.io.File
import kotlin.math.abs

class ImageUiInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule(order=0) val foreground = object:ExternalResource() {
        override fun before() {
            check(context.packageName.endsWith(".imagetest"))
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "am start -W -n ${context.packageName}/androidx.activity.ComponentActivity"
            ).use { d -> FileInputStream(d.fileDescriptor).use { it.readBytes() } }
        }
    }
    @get:Rule(order=1) val compose=createAndroidComposeRule<ComponentActivity>()

    @Test fun fullImagePreviewZoomsFromFitAndDismissesOnlyAfterLongDragAtFit() {
        val bitmap = Bitmap.createBitmap(120, 320, Bitmap.Config.ARGB_8888)
        val bytes = try {
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
        val draft = LocalImageDraft(
            ImageReference(UUID.randomUUID().toString(), ImageMetadata(bytes.size, ImageMime.PNG, 120, 320, imageDigest(bytes))),
            bytes,
        )
        var state by mutableStateOf(ClientState(
            connection = Connection.ONLINE, active = true, paused = false, target = "scope",
            imageSupported = true, imageDraft = draft,
        ))
        compose.setContent { SayInTheme { Scaffold {
            ImageInputSheet(true, state, true, {}, {}, { fail("Preview must not send") }, {}, {})
        } } }
        val open = compose.onNodeWithTag("image-preview-open")
        val viewer = compose.onNodeWithTag("image-preview-dialog")
        val photo = compose.onNode(
            hasContentDescription(context.getString(R.string.image_preview)) and
                hasAnyAncestor(hasTestTag("image-preview-dialog")),
        )
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-preview-open").fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.autoAdvance = false
        val enteringWidth = try {
            open.performClick()
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            viewer.assertIsDisplayed()
            compose.mainClock.advanceTimeBy(64)
            photo.fetchSemanticsNode().boundsInRoot.width
        } finally {
            compose.mainClock.autoAdvance = true
        }
        viewer.assertIsDisplayed()
        val fit = photo.fetchSemanticsNode().boundsInRoot
        assertTrue(enteringWidth < fit.width)
        viewer.performTouchInput { doubleClick(center) }
        assertTrue(photo.fetchSemanticsNode().boundsInRoot.width > fit.width)
        viewer.performTouchInput { swipe(center, center + Offset(0f, height * .38f)) }
        viewer.assertIsDisplayed()
        viewer.performTouchInput { doubleClick(center) }
        assertEquals(fit, photo.fetchSemanticsNode().boundsInRoot)

        viewer.performTouchInput {
            down(0, center - Offset(40f, 0f))
            down(1, center + Offset(40f, 0f))
            updatePointerTo(0, center - Offset(72f, 0f))
            updatePointerTo(1, center + Offset(72f, 0f))
            move()
            up(1)
            up(0)
        }
        assertTrue(photo.fetchSemanticsNode().boundsInRoot.width > fit.width)
        viewer.performTouchInput { doubleClick(center) }
        viewer.performTouchInput { swipe(center, center + Offset(0f, height * .06f)) }
        assertEquals(fit, photo.fetchSemanticsNode().boundsInRoot)
        viewer.performTouchInput { swipe(center, center + Offset(0f, height * .38f)) }
        viewer.assertDoesNotExist()
        open.assertIsDisplayed()

        val cardPhoto = compose.onNode(
            hasContentDescription(context.getString(R.string.image_preview)) and
                hasAnyAncestor(hasTestTag("image-preview-pager")),
        )
        fun screenCenterY(node: SemanticsNodeInteraction): Float {
            val coordinates = node.fetchSemanticsNode().layoutInfo.coordinates
            return compose.runOnUiThread { requireNotNull(coordinates.photoBounds()).center.y }
        }
        val start = screenCenterY(cardPhoto)
        open.performClick()
        viewer.assertIsDisplayed()
        val viewerCoordinates = viewer.fetchSemanticsNode().layoutInfo.coordinates
        val cardCoordinates = cardPhoto.fetchSemanticsNode().layoutInfo.coordinates
        compose.runOnUiThread {
            assertSame(cardCoordinates.findRootCoordinates(), viewerCoordinates.findRootCoordinates())
        }
        compose.runOnIdle { state = state.copy(imageBatch = ImageBatchProgress(total = 2, stopped = true)) }
        val destination = screenCenterY(cardPhoto)
        assertTrue(abs(destination - start) > 10f)

        val close = compose.onNode(
            hasContentDescription(context.getString(R.string.image_close)) and
                hasAnyAncestor(hasTestTag("image-preview-dialog")),
        )
        compose.mainClock.autoAdvance = false
        try {
            close.performClick()
            var lastCenter = screenCenterY(photo)
            for (frame in 1..40) {
                compose.mainClock.advanceTimeByFrame()
                if (compose.onAllNodesWithTag("image-preview-dialog").fetchSemanticsNodes().isEmpty()) break
                lastCenter = screenCenterY(photo)
            }
            viewer.assertDoesNotExist()
            assertEquals("The photo should land on the card's current center", destination, lastCenter, 3f)
        } finally {
            compose.mainClock.autoAdvance = true
        }

        open.performClick()
        viewer.assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").use {
            FileInputStream(it.fileDescriptor).use { input -> input.readBytes() }
        }
        compose.waitUntil(2_000) { compose.onAllNodesWithTag("image-preview-dialog").fetchSemanticsNodes().isEmpty() }
        open.assertIsDisplayed()
    }

    @Test fun imageRequiresExplicitSendAndDismissCancelsWithoutEditingText() {
        val bitmap=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888)
        val png=try { ByteArrayOutputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray() } } finally {bitmap.recycle()}
        val id=UUID.randomUUID().toString()
        val image=ImageReference(id,ImageMetadata(png.size,ImageMime.PNG,3,2,imageDigest(png)))
        var shown by mutableStateOf(true)
        var state by mutableStateOf(ClientState(paired=true,connection=Connection.ONLINE,paused=false,active=true,target="scope",revision="2",
            imageSupported=true,imageDraft=LocalImageDraft(image,png)))
        var sends=0;var cancels=0
        compose.setContent { SayInTheme { Scaffold { ImageInputSheet(shown,state,true,{cancels++;shown=false},{fail("Picker was not invoked")},{assertEquals(id,it);sends++},{cancels++},{}) } } }
        val send = hasText(context.getString(R.string.image_send)) and hasClickAction()
        compose.onNode(send).performScrollTo().assertIsEnabled()
        assertEquals(0,sends)
        compose.onNode(send).performClick()
        assertEquals(1,sends)
        compose.runOnIdle { state=state.copy(paused=true) }
        compose.onNode(send).assertIsNotEnabled()
        compose.runOnIdle { state=state.copy(paused=false, imageBatch=ImageBatchProgress(total=3, sent=1, active=true)) }
        compose.onNodeWithText(context.getString(R.string.image_batch_progress, 2, 3)).assertExists()
        compose.onNodeWithTag("image-send").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.image_batch_stop)).performScrollTo().performClick()
        assertEquals(1,cancels)
        compose.runOnIdle { state=state.copy(imageBatch=ImageBatchProgress(total=3, sent=1, stopped=true)) }
        compose.onNodeWithText(context.getString(R.string.image_batch_stopped, 2, 3)).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.image_close)).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(cancels>=1);assertEquals(1,sends)
        assertEquals(image,state.imageDraft!!.image)
    }

    @Test fun batchPreviewSwipesAcrossRatiosWithoutChangingSendOrder() {
        fun png(width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            return try {
                ByteArrayOutputStream().use { stream ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        }

        val portrait = png(108, 240)
        val fixtureDir = File(context.filesDir, "test-images").apply { mkdirs() }
        val landscape = File.createTempFile("preview-", ".png", fixtureDir)
        try {
            landscape.writeBytes(png(320, 180))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fixtures", landscape)
            val id = UUID.randomUUID().toString()
            val draft = LocalImageDraft(
                ImageReference(id, ImageMetadata(portrait.size, ImageMime.PNG, 108, 240, imageDigest(portrait))),
                portrait,
            )
            var state by mutableStateOf(
                ClientState(
                    connection = Connection.ONLINE, active = true, paused = false, target = "scope", imageSupported = true,
                    imageDraft = draft, imageBatch = ImageBatchProgress(total = 2, queued = listOf(QueuedImage(uri))),
                )
            )
            var sent: String? = null
            var cancelled = false
            var change: ImageEvent.ChangeSelection? = null
            compose.setContent {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(true, state, true, {}, {}, { sent = it }, { cancelled = true }, {
                            change = it
                            it.completion?.complete(null)
                        })
                    }
                }
            }

            val preview = compose.onNodeWithTag("image-preview-pager")
            val actions = compose.onNodeWithTag("image-preview-actions")
            val previewBounds = preview.fetchSemanticsNode().boundsInRoot
            val actionBounds = actions.fetchSemanticsNode().boundsInRoot
            compose.onNodeWithTag("image-thumb-0").assertIsSelected()
            compose.onNodeWithTag("image-preview-pager").performTouchInput { swipeLeft() }
            val dimensions = context.getString(R.string.image_dimensions, 320, 180)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(dimensions).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(previewBounds, preview.fetchSemanticsNode().boundsInRoot)
            assertEquals(actionBounds, actions.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("image-thumb-1").assertIsSelected()
            compose.onNodeWithText(context.getString(R.string.image_edit)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-tool-crop").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("image-editor-tool-crop").performClick()
            compose.onNodeWithText("1:1").performClick()
            compose.onNodeWithTag("image-editor-done").performClick()
            val edit = change?.change as? ImageSelectionChange.Edit
            assertEquals(1, edit?.page)
            assertTrue(edit?.spec?.isModified == true)
            assertNull(change?.queued?.firstOrNull()?.editSpec)
            compose.runOnIdle {
                val queued = checkNotNull(change).queued.toMutableList()
                queued[0] = queued[0].copy(editSpec = checkNotNull(edit).spec)
                state = state.copy(imageBatch = state.imageBatch?.copy(queued = queued))
            }
            compose.onNodeWithText(context.getString(R.string.image_edit)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-done").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("image-editor-done").performClick()
            assertEquals(edit?.spec, (change?.change as? ImageSelectionChange.Edit)?.spec)
            assertNull(sent)
            compose.onNodeWithTag("image-thumb-0").performClick().assertIsSelected()
            compose.onNodeWithTag("image-preview-open").performClick()
            val fullscreen = compose.onNodeWithTag("image-preview-dialog")
            fullscreen.assertIsDisplayed()
            fullscreen.performTouchInput { swipeLeft() }
            compose.waitUntil(3_000) {
                runCatching { compose.onNodeWithTag("image-thumb-1").assertIsSelected() }.isSuccess
            }
            compose.onNodeWithTag("image-preview-close").performClick()
            compose.onNodeWithTag("image-thumb-1").performClick().assertIsSelected()
            compose.onNodeWithTag("image-send").performScrollTo().performClick()
            assertEquals(id, sent)

            compose.runOnIdle {
                state = state.copy(
                    imageBatch = ImageBatchProgress(total = 2, active = true),
                    imageBusy = true, imageProgress = portrait.size / 2,
                )
            }
            compose.onNodeWithTag("image-filmstrip").assertDoesNotExist()
            compose.onNodeWithTag("image-preview-actions").assertDoesNotExist()
            compose.onNodeWithTag("image-upload-progress").assertExists()
            compose.onNodeWithText(context.getString(R.string.image_batch_stop)).performScrollTo().performClick()
            assertTrue(cancelled)
        } finally {
            landscape.delete()
        }
    }

    @Test fun editorRetainsChangesAfterPreparationFailsAndCanRetry() {
        val bitmap = Bitmap.createBitmap(120, 240, Bitmap.Config.ARGB_8888)
        val bytes = try {
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
        val draft = LocalImageDraft(
            ImageReference(UUID.randomUUID().toString(), ImageMetadata(bytes.size, ImageMime.PNG, 120, 240, imageDigest(bytes))),
            bytes,
        )
        val state = ClientState(connection = Connection.ONLINE, active = true, paused = false, target = "scope",
            imageSupported = true, imageDraft = draft)
        val attempts = mutableListOf<ImageSelectionChange.Edit>()
        compose.setContent {
            SayInTheme { Scaffold {
                ImageInputSheet(true, state, true, {}, {}, {}, {}, { event ->
                    attempts.add(event.change as ImageSelectionChange.Edit)
                    event.completion?.complete(if (attempts.size == 1) ImageIssue.INVALID else null)
                }, loadDraftImage = { _, _ -> android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) })
            } }
        }
        compose.onNodeWithText(context.getString(R.string.image_edit)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-tool-crop").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("image-editor-hint")
            .assertTextEquals(context.getString(R.string.image_editor_hint_redact))
            .assertIsDisplayed()
        val subToolbarHeight = compose.onNodeWithTag("image-editor-toolbar").fetchSemanticsNode().boundsInRoot.height
        val toolRowHeight = compose.onNodeWithTag("image-editor-tool-row").fetchSemanticsNode().boundsInRoot.height
        assertEquals(subToolbarHeight, toolRowHeight, 0.1f)
        assertEquals(56f, subToolbarHeight / compose.density.density, 0.1f)
        compose.onNodeWithTag("image-editor-tool-crop").performClick()
        val selectedBackgroundHeight = compose.onNodeWithTag(
            "image-editor-tool-selected-bg-crop",
            useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot.height
        assertEquals(40f, selectedBackgroundHeight / compose.density.density, 0.1f)
        compose.onNodeWithText("1:1").performClick()
        compose.onNodeWithTag("image-editor-done").performClick()
        compose.waitUntil(5_000) { attempts.size == 1 }
        compose.onNodeWithTag("image-editor-done").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { attempts.size == 2 }
        assertTrue(attempts[0].spec.isModified)
        assertEquals(attempts[0].spec, attempts[1].spec)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-done").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun imageHistoryNeverOffersReleaseAndShowsPasteSemantics() {
        val item=OutboxItem(UUID.randomUUID().toString(),"host","device","scope",null,0,"held","1",null,System.currentTimeMillis(),kind="image")
        var state by mutableStateOf(ClientState(history=listOf(item),connection=Connection.ONLINE,active=true,paused=false,target="scope"))
        compose.setContent { SayInTheme { Scaffold { androidx.compose.foundation.layout.Column { MobileHistoryPage(state, action = { _,action -> assertNotEquals("release",action) }) } } } }
        compose.onNodeWithText(context.getString(R.string.image_history)).assertExists()
        compose.onNodeWithText(context.getString(R.string.release_request)).assertDoesNotExist()
        compose.onNodeWithTag("history-image-${item.id}").performClick()
        compose.onNodeWithText(context.getString(R.string.image_held)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.history_close_details)).performClick()
        compose.runOnIdle { state=state.copy(history=listOf(item.copy(state="injected"))) }
        compose.onNodeWithTag("history-more-${item.id}").performClick()
        compose.onNodeWithText(context.getString(R.string.history_details)).performClick()
        compose.onNodeWithText(context.getString(R.string.history_image_submitted_help)).assertExists()
    }

    @Test fun imageSheetSupportsLanguagesThemesAndLargeText() {
        var language by mutableStateOf("en")
        var dark by mutableStateOf(false)
        var fontScale by mutableFloatStateOf(1f)
        val state=ClientState(imageIssue=ImageIssue.INVALID)
        compose.setContent {
            val configuration=Configuration(LocalConfiguration.current).apply { setLocales(LocaleList.forLanguageTags(language)) }
            val localized=LocalContext.current.createConfigurationContext(configuration)
            val density=LocalDensity.current
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides compose.activity,
                LocalContext provides localized, LocalConfiguration provides configuration,
                LocalDensity provides Density(density.density,fontScale)) {
                SayInTheme(dark) { Scaffold { ImageInputSheet(true,state,true,{}, {}, {}, {}, {}) } }
            }
        }
        for ((locale,night,scale) in listOf(Triple("en",false,1f),Triple("zh-Hans",true,1.5f))) {
            compose.runOnIdle {language=locale;dark=night;fontScale=scale}
            val resources=context.createConfigurationContext(Configuration(context.resources.configuration).apply {setLocales(LocaleList.forLanguageTags(locale))})
            compose.onNode(hasText(resources.getString(R.string.image_choose)) and hasClickAction()).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(resources.getString(R.string.image_invalid)).assertExists()
            compose.onNode(hasContentDescription(resources.getString(R.string.image_close)) and hasClickAction()).performScrollTo().assertIsDisplayed()
            val screenshot=compose.onRoot().captureToImage().asAndroidBitmap()
            File(context.getExternalFilesDir(null),"image-sheet-$locale.png").outputStream().use {assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG,100,it))}
        }
    }
}
