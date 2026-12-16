package seeyuer.sayin.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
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
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.LocaleList
import android.provider.MediaStore
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import java.io.File
import androidx.compose.ui.geometry.Offset
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.ui.ImageEditorScreen
import seeyuer.sayin.quick.QuickActivity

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

    @Test fun lightboxCanZoomFromRestAndOnlyDismissesAtOneTimesScale() {
        if (InstrumentationRegistry.getArguments().getString("imageLandscape") == "true") {
            compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        }
        var dismissed by mutableStateOf(false)
        val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).asImageBitmap()
        compose.setContent {
            SayInTheme {
                if (!dismissed) FullscreenImagePreview(image, onDismiss = { dismissed = true })
            }
        }
        val gestures = compose.onNodeWithTag("image-lightbox-gestures")
        gestures.assertIsDisplayed()
        fun assertZoom(expected: Float) = assertEquals(expected, gestures.fetchSemanticsNode().config[ImageZoomSemantics], .01f)
        gestures.performTouchInput { doubleClick() }
        assertZoom(2.2f)
        gestures.performTouchInput { swipeDown() }
        gestures.assertIsDisplayed()
        gestures.performTouchInput { doubleClick() }
        assertZoom(1f)
        gestures.performTouchInput {
            pinch(
                start0 = center - Offset(40f, 0f), end0 = center - Offset(130f, 0f),
                start1 = center + Offset(40f, 0f), end1 = center + Offset(130f, 0f),
            )
        }
        assertTrue(gestures.fetchSemanticsNode().config[ImageZoomSemantics] > 1f)
        gestures.performTouchInput { doubleClick() }
        gestures.performTouchInput { swipe(center, center + Offset(0f, 100f)) }
        gestures.assertIsDisplayed()
        gestures.performTouchInput { swipeDown() }
        compose.waitUntil(5_000) { dismissed }
        gestures.assertDoesNotExist()
    }

    @Test fun editorReturnUsesUpdatedAspectAndKeepsTheSelection() {
        fun draft(width: Int, height: Int): LocalImageDraft {
            val bytes = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).let { bitmap ->
                try {
                    bitmap.eraseColor(0xff3989d0.toInt())
                    ByteArrayOutputStream().use { stream ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                        stream.toByteArray()
                    }
                } finally { bitmap.recycle() }
            }
            return LocalImageDraft(ImageReference(UUID.randomUUID().toString(),
                ImageMetadata(bytes.size, ImageMime.PNG, width, height, imageDigest(bytes))), bytes)
        }
        val source = draft(480, 360)
        val edited = draft(360, 480)
        val item = ImageSelectionItem(1, null, draft = source)
        var state by mutableStateOf(ClientState(connection = Connection.ONLINE, active = true,
            paused = false, target = "editor", imageSupported = true,
            imageSelection = ImageSelection(items = listOf(item), selectedId = item.id)))
        var nextEditor = 0L
        compose.setContent {
            SayInTheme {
                Scaffold {
                    ImageInputSheet(true, state, true, {}, { _, _, _ -> error("Editing cannot send") }, {},
                        loadEditorImage = { Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888) },
                        onChangeSelection = { _, change ->
                            val selection = state.imageSelection
                            state = state.copy(imageSelection = when (change) {
                                is ImageSelectionChange.Edit -> {
                                    assertEquals(item.id, change.id)
                                    val spec = selection.selected?.edit?.spec ?: ImageEditSpec()
                                    selection.copy(editing = EditingImage(++nextEditor, item.id, item.version, source.image, spec))
                                }
                                is ImageSelectionChange.SaveEdit -> {
                                    assertEquals(nextEditor, change.editorId)
                                    assertEquals(1, change.spec.normalizedTurns)
                                    selection.copy(revision = selection.revision + 1,
                                        items = listOf(item.copy(draft = edited, edit = SavedImageEdit(source.image, change.spec))),
                                        editing = null)
                                }
                                is ImageSelectionChange.CloseEditor -> selection.copy(editing = null)
                                else -> error("Unexpected selection action: $change")
                            })
                        })
                }
            }
        }
        val preview = compose.onNodeWithTag("image-preview-open")
        val editor = compose.onNodeWithTag("image-editor-window")
        fun waitForPreview(width: Int, height: Int) {
            val dimensions = context.getString(R.string.image_dimensions, width, height)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(dimensions).fetchSemanticsNodes().isNotEmpty() }
        }
        waitForPreview(480, 360)
        fun previewRatio(): Float = preview.fetchSemanticsNode().boundsInRoot.let { it.width / it.height }
        assertEquals(4f / 3f, previewRatio(), .03f)
        compose.onNodeWithText(context.getString(R.string.image_editor_edit)).performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithTag("image-editor-done").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(context.getString(R.string.image_editor_crop)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.image_editor_rotate)).performClick()
        compose.onNodeWithTag("image-editor-done").performClick()
        waitForPreview(360, 480)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-window").fetchSemanticsNodes().isEmpty() }
        assertEquals(.75f, previewRatio(), .03f)
        val timings = mutableListOf<Long>()
        repeat(3) {
            val start = SystemClock.elapsedRealtime()
            preview.performClick()
            compose.onNode(hasContentDescription(context.getString(R.string.image_editor_edit)) and
                hasAnyAncestor(hasTestTag("image-preview-dialog"))).assertIsDisplayed().performClick()
            val close = hasTestTag("image-editor-close") and
                hasAnyAncestor(hasTestTag("image-editor-window"))
            compose.waitUntil(8_000) { compose.onAllNodes(close).fetchSemanticsNodes().isNotEmpty() }
            editor.assertIsDisplayed()
            compose.onNode(close).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-window").fetchSemanticsNodes().isEmpty() }
            timings += SystemClock.elapsedRealtime() - start
            assertEquals(.75f, previewRatio(), .03f)
        }
        compose.runOnIdle {
            assertEquals(item.id, state.imageSelection.selectedId)
            assertEquals(edited.image, state.imageSelection.selected?.draft?.image)
        }
        android.util.Log.i("SayInImageMotion", "lightbox to editor and back, observed ms: $timings")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun restoredImageShareReopensItsSheetWithoutImportingAgain() {
        val image = Uri.parse("content://${context.packageName}.fixtures/shared-image")
        var version by mutableIntStateOf(4)
        val imports = mutableListOf<Uri>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val session = remember { SpeakSession(context) }
            DisposableEffect(session) { onDispose { session.close() } }
            SayInTheme {
                SayInContent(ClientState(), session, rememberTestPhraseLibrary(),
                    { error("Sharing cannot send") }, { _, _ -> }, { _, _ -> },
                    sharedImage = image, shareVersion = version,
                    onSelectImage = { imports.addAll(it) },
                    onSendImage = { _, _, _ -> error("Sharing cannot send") })
            }
        }
        compose.onNodeWithTag("image-input").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(image), imports) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("image-input").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(image), imports); version++ }
        compose.runOnIdle { assertEquals(listOf(image, image), imports) }
    }

    @Test fun imagePickerSheetOpensInTheNativeQuickWindow() {
        ActivityScenario.launch<QuickActivity>(QuickActivity.intent(context)).use { quick ->
            quick.onActivity { activity ->
                assertTrue(activity.window.attributes.width < activity.resources.displayMetrics.widthPixels)
                val ready = ClientState(paired = true, connection = Connection.ONLINE, active = true,
                    paused = false, target = "quick", imageSupported = true)
                activity.setContent {
                    val session = remember { SpeakSession(activity) }
                    DisposableEffect(session) { onDispose { session.close() } }
                    SayInTheme {
                        Box(Modifier.fillMaxSize()) {
                            SayInContent(ready, session, rememberTestPhraseLibrary(),
                                { error("The quick window probe cannot send") }, { _, _ -> }, { _, _ -> }, quick = true)
                        }
                    }
                }
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithTag("choose-image").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("choose-image").performClick()
            compose.onNodeWithTag("image-input").assertIsDisplayed()
            compose.onNode(hasText(context.getString(R.string.image_choose)) and hasClickAction()).assertIsDisplayed()
            compose.onNodeWithTag("image-close").performClick()
            compose.onNodeWithTag("image-input").assertDoesNotExist()
            compose.onNodeWithTag("choose-image").assertIsDisplayed()
        }
    }

    @Test fun fullScreenEditorCommitsToolsAndUndoWithoutSending() {
        var result: ImageEditSpec? = null
        compose.setContent {
            SayInTheme(dark = true) {
                ImageEditorScreen("tools", 480, 360, saving = false, saveFailed = false,
                    loadWorkBitmap = { Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888) },
                    onDismiss = { error("Unexpected dismissal") }, onDone = { result = it })
            }
        }
        compose.waitUntil(8_000) {
            compose.onAllNodesWithTag("image-editor-done").fetchSemanticsNodes().isNotEmpty()
        }
        fun tool(label: Int) = compose.onNodeWithContentDescription(context.getString(label)).performClick()
        fun stroke(y: Float) = compose.onNodeWithTag("image-editor-canvas").performTouchInput {
            swipe(Offset(width * .30f, center.y + y), Offset(width * .58f, center.y + y + 64))
        }

        stroke(-135f)
        tool(R.string.image_editor_tool_brush)
        stroke(-55f)
        compose.onNodeWithTag("image-editor-undo").performClick()
        compose.onNodeWithTag("image-editor-redo").performClick()
        tool(R.string.image_editor_tool_mosaic)
        stroke(20f)
        tool(R.string.image_editor_eraser)
        stroke(25f)
        compose.onNodeWithText(context.getString(R.string.image_editor_mosaic_rect)).performClick()
        stroke(95f)
        tool(R.string.image_editor_tool_crop)
        compose.onNodeWithText("1:1").performClick()
        tool(R.string.image_editor_rotate)
        compose.onNodeWithTag("image-editor-done").performClick()
        compose.runOnIdle {
            val spec = checkNotNull(result)
            assertEquals(1, spec.normalizedTurns)
            assertEquals(1f, spec.cropRect.width * 480f / (spec.cropRect.height * 360f), .01f)
            assertEquals(1, spec.ops.count { it is EditOp.RedactRect })
            assertEquals(1, spec.ops.count { it is EditOp.BrushStroke })
            assertEquals(1, spec.ops.count { it is EditOp.MosaicOp.Stroke && !it.isEraser })
            assertEquals(1, spec.ops.count { it is EditOp.MosaicOp.Stroke && it.isEraser })
            assertEquals(1, spec.ops.count { it is EditOp.MosaicOp.Rect })
        }
    }

    @Test fun pickerCancellationAndLateResultDoNotChangeTheSelection() {
        var shown by mutableStateOf(true)
        val state = ClientState(paired = true, connection = Connection.ONLINE, paused = false,
            active = true, target = "picker", revision = "1", imageSupported = true)
        val selected = mutableListOf<List<Uri>>()
        var cancels = 0
        val registry = object : ActivityResultRegistry() {
            var request = -1

            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                assertEquals(-1, request)
                request = requestCode
            }

            fun complete(result: List<Uri>) {
                val pending = request
                assertTrue(pending >= 0)
                request = -1
                assertTrue(dispatchResult(pending, result))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val photo = Uri.parse("content://${context.packageName}.fixtures/picker-result")
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(shown, state, true, { shown = false },
                            { _, _, _ -> error("Selection cannot send") }, { cancels++ },
                            onChangeSelection = { _, change -> selected += (change as ImageSelectionChange.Add).images })
                    }
                }
            }
        }
        val album = compose.onNodeWithTag("image-source-album")
        album.performClick()
        compose.runOnIdle { registry.complete(emptyList()); assertTrue(selected.isEmpty()) }
        album.performClick()
        compose.onNodeWithTag("image-close").performClick()
        compose.runOnIdle { shown = true }
        compose.runOnIdle { registry.complete(listOf(photo)); assertTrue(selected.isEmpty()) }
        album.performClick()
        compose.runOnIdle {
            registry.complete(listOf(photo))
            assertEquals(listOf(listOf(photo)), selected)
            assertEquals(1, cancels)
        }
    }

    @Test fun imageRequiresExplicitSendAndDismissCancelsWithoutEditingText() {
        val bitmap=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888)
        val png=try { ByteArrayOutputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray() } } finally {bitmap.recycle()}
        val id=UUID.randomUUID().toString()
        val image=ImageReference(id,ImageMetadata(png.size,ImageMime.PNG,3,2,imageDigest(png)))
        var shown by mutableStateOf(true)
        var state by mutableStateOf(ClientState(paired=true,connection=Connection.ONLINE,paused=false,active=true,target="scope",revision="2",
            imageSupported=true,imageSelection=ImageSelection(items=listOf(ImageSelectionItem(1, null, draft=LocalImageDraft(image,png))), selectedId=1)))
        var sends=0;var cancels=0
        compose.setContent { SayInTheme { Scaffold { ImageInputSheet(shown,state,true,{shown=false},
            { token, _, _ -> assertEquals(id,token);sends++ },{cancels++}) } } }
        val send = hasText(context.getString(R.string.image_send)) and hasClickAction()
        compose.onNode(send).assertIsDisplayed().assertIsEnabled()
        assertEquals(0,sends)
        compose.onNode(send).performClick()
        assertEquals(1,sends)
        compose.runOnIdle { state=state.copy(paused=true) }
        compose.onNode(send).assertIsNotEnabled()
        compose.runOnIdle { state=state.copy(paused=false, imageBatch=ImageBatchProgress(total=3, sent=1, active=true)) }
        compose.onNodeWithText(context.getString(R.string.image_batch_progress, 2, 3)).assertExists()
        compose.onNodeWithTag("image-send").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.image_batch_stop)).assertIsDisplayed().performClick()
        assertEquals(1,cancels)
        compose.runOnIdle { state=state.copy(imageBatch=ImageBatchProgress(total=3, sent=1, stopped=true)) }
        compose.onNodeWithText(context.getString(R.string.image_batch_stopped, 2, 3)).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.image_close)).performClick()
        compose.waitForIdle()
        assertEquals(2,cancels);assertEquals(1,sends)
        assertEquals(image,state.imageDraft!!.image)
    }

    @Test fun recentImageUpdatesWhenAnotherImageIsPublishedWhileOpen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_IMAGES
        } else android.Manifest.permission.READ_EXTERNAL_STORAGE
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        val resolver = context.contentResolver
        val fixtures = mutableListOf<Uri>()
        fun publishImage(color: Int): Uri {
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "sayin-test-${UUID.randomUUID()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            fixtures.add(uri)
            val bitmap = Bitmap.createBitmap(48, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                checkNotNull(resolver.openOutputStream(uri)).use { stream ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                }
            } finally {
                bitmap.recycle()
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            return uri
        }

        try {
            publishImage(Color.RED)
            val firstPublishedSecond = System.currentTimeMillis() / 1_000
            var selected: Uri? = null
            compose.setContent {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(true, ClientState(), true, {}, { _, _, _ -> }, {},
                            onChangeSelection = { _, change -> selected = (change as ImageSelectionChange.Add).images.single() },
                        )
                    }
                }
            }
            val recentCard = compose.onNodeWithTag("image-source-recent")
            fun awaitThumbnail(color: Int) {
                compose.waitUntil(5_000) {
                    if (!recentCard.isDisplayed()) return@waitUntil false
                    val thumbnail = recentCard.captureToImage().asAndroidBitmap()
                    thumbnail.getPixel(thumbnail.width / 2, thumbnail.height / 2) == color
                }
            }
            awaitThumbnail(Color.RED)
            compose.waitUntil(5_000) { System.currentTimeMillis() / 1_000 > firstPublishedSecond }
            val latest = publishImage(Color.BLUE)
            compose.waitUntil(5_000) {
                latestImage(context)?.let(ContentUris::parseId) == ContentUris.parseId(latest)
            }
            awaitThumbnail(Color.BLUE)
            recentCard.performClick()
            compose.runOnIdle { assertEquals(ContentUris.parseId(latest), ContentUris.parseId(checkNotNull(selected))) }
        } finally {
            fixtures.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun recentPortraitAndLandscapeKeepTheSameSourceCardBounds() {
        val portrait = Bitmap.createBitmap(40, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val landscape = Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        var recent by mutableStateOf(portrait.asImageBitmap())
        compose.setContent {
            SayInTheme {
                ImageSourceLayout(recent, showRecent = true, enabled = true, onChoose = {}, onRecent = {})
            }
        }
        val recentCard = compose.onNodeWithTag("image-source-recent")
        val albumCard = compose.onNodeWithTag("image-source-album")
        val portraitBounds = recentCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val albumBounds = albumCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(portraitBounds.width, albumBounds.width, 1f)
        assertEquals(portraitBounds.height, albumBounds.height, 1f)
        assertEquals(portraitBounds.top, albumBounds.top, 1f)
        fun assertBackdrop(label: String, pixel: Int, imageChannel: (Int) -> Int) {
            val tint = imageChannel(pixel)
            assertTrue(label, tint in 1..254 && tint > Color.green(pixel) * 2)
        }
        val portraitCard = recentCard.captureToImage().asAndroidBitmap()
        assertEquals(Color.RED, portraitCard.getPixel(portraitCard.width / 2, portraitCard.height / 2))
        assertBackdrop("Portrait left margin uses the image", portraitCard.getPixel(2, portraitCard.height / 2), Color::red)
        assertBackdrop("Portrait right margin uses the image",
            portraitCard.getPixel(portraitCard.width - 3, portraitCard.height / 2), Color::red)

        compose.runOnIdle { recent = landscape.asImageBitmap() }
        assertEquals(portraitBounds, recentCard.fetchSemanticsNode().boundsInRoot)
        assertEquals(albumBounds, albumCard.fetchSemanticsNode().boundsInRoot)
        val landscapeCard = recentCard.captureToImage().asAndroidBitmap()
        assertEquals(Color.BLUE, landscapeCard.getPixel(landscapeCard.width / 2, landscapeCard.height / 2))
        assertBackdrop("Landscape top margin uses the image", landscapeCard.getPixel(landscapeCard.width / 2, 2), Color::blue)
        assertBackdrop("Landscape bottom margin uses the image",
            landscapeCard.getPixel(landscapeCard.width / 2, landscapeCard.height - 3), Color::blue)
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
                    imageSelection = ImageSelection(items = listOf(ImageSelectionItem(1, null, draft = draft),
                        ImageSelectionItem(2, uri)), selectedId = 1),
                    imageBatch = ImageBatchProgress(total = 2),
                )
            )
            var sent: String? = null
            var cancelled = false
            compose.setContent {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(true, state, true, {}, { token, _, _ -> sent = token }, { cancelled = true },
                            onChangeSelection = { _, change ->
                                if (change is ImageSelectionChange.Select) {
                                    state = state.copy(imageSelection = state.imageSelection.copy(selectedId = change.id))
                                }
                            })
                    }
                }
            }

            val pager = compose.onNodeWithTag("image-preview-pager")
            val actions = compose.onNodeWithTag("image-preview-actions")
            compose.onNodeWithTag("image-review-card").assertIsDisplayed()
            compose.onNodeWithTag("image-thumbnail-1").assertIsSelected()
            val stageBounds = pager.fetchSemanticsNode().boundsInRoot
            val actionBounds = actions.fetchSemanticsNode().boundsInRoot
            pager.performTouchInput { swipeLeft() }
            val dimensions = context.getString(R.string.image_dimensions, 320, 180)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(dimensions).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("image-thumbnail-2").assertIsSelected()
            assertEquals(stageBounds, pager.fetchSemanticsNode().boundsInRoot)
            assertEquals(actionBounds, actions.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("image-preview-open").assertIsDisplayed().performClick()
            compose.onNodeWithTag("image-preview-dialog").assertIsDisplayed()
            compose.onAllNodesWithContentDescription(context.getString(R.string.image_close))
                .filterToOne(hasAnyAncestor(hasTestTag("image-preview-dialog"))).performClick()
            compose.onNodeWithTag("image-send").assertIsDisplayed().performClick()
            assertEquals(id, sent)

            compose.runOnIdle {
                state = state.copy(
                    imageBatch = ImageBatchProgress(total = 2, active = true),
                    imageBusy = true, imageProgress = portrait.size / 2,
                )
            }
            compose.onNodeWithTag("image-preview-pager").assertDoesNotExist()
            compose.onNodeWithTag("image-review-card").assertIsDisplayed()
            compose.onNodeWithTag("image-upload-progress").assertExists()
            compose.onNodeWithText(context.getString(R.string.image_batch_stop)).assertIsDisplayed().performClick()
            assertTrue(cancelled)
        } finally {
            landscape.delete()
        }
    }

    @Test fun tenImagesCanPageInRtlWithoutChangingOrderOrDismissingTheSheet() {
        val items = (1L..10L).map { id ->
            val width = if (id % 2 == 0L) 64 else 32
            val height = if (id % 2 == 0L) 32 else 64
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val bytes = try {
                ByteArrayOutputStream().use { stream ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    stream.toByteArray()
                }
            } finally { bitmap.recycle() }
            val resource = ImageReference(UUID.randomUUID().toString(),
                ImageMetadata(bytes.size, ImageMime.PNG, width, height, imageDigest(bytes)))
            ImageSelectionItem(id, null, draft = LocalImageDraft(resource, bytes))
        }
        var selection by mutableStateOf(ImageSelection(items = items, selectedId = 1))
        var shown by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                SayInTheme {
                    Scaffold {
                        ImageInputSheet(shown, ClientState(imageSelection = selection), true,
                            { shown = false }, { _, _, _ -> error("Paging cannot send") }, {},
                            onChangeSelection = { _, change ->
                                if (change is ImageSelectionChange.Select) selection = selection.copy(selectedId = change.id)
                                else error("Unexpected selection action: $change")
                            })
                    }
                }
            }
        }
        val pager = compose.onNodeWithTag("image-preview-pager")
        pager.assertIsDisplayed()
        val first = compose.onNodeWithTag("image-thumbnail-1").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("image-thumbnail-2").fetchSemanticsNode().boundsInRoot
        assertTrue("RTL thumbnails place the first item on the right", first.center.x > second.center.x)
        for (page in 2..10) {
            pager.performTouchInput { swipe(Offset(width * .25f, center.y), Offset(width * .84f, center.y), 380) }
            compose.runOnIdle { assertEquals("RTL page after swiping", page.toLong(), selection.selectedId) }
            compose.onNodeWithTag("image-thumbnail-$page").assertIsSelected()
            compose.onNodeWithTag("image-input").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(10L, selection.selectedId); assertEquals(items, selection.items) }
        compose.onNodeWithTag("image-add").assertHasNoClickAction()
        compose.onNodeWithContentDescription(context.getString(R.string.image_selection_full)).assertIsDisplayed()
        compose.onNodeWithTag("image-close").performClick()
        compose.onNodeWithTag("image-input").assertDoesNotExist()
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
                SayInTheme(dark) { Scaffold { ImageInputSheet(true,state,true,{}, { _, _, _ -> }, {}) } }
            }
        }
        for ((locale,night,scale) in listOf(Triple("en",false,1f),Triple("zh-Hans",true,1.5f))) {
            compose.runOnIdle {language=locale;dark=night;fontScale=scale}
            val resources=context.createConfigurationContext(Configuration(context.resources.configuration).apply {setLocales(LocaleList.forLanguageTags(locale))})
            compose.onNode(hasText(resources.getString(R.string.image_choose)) and hasClickAction()).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(resources.getString(R.string.image_invalid)).assertExists()
            compose.onNode(hasContentDescription(resources.getString(R.string.image_close)) and hasClickAction()).assertIsDisplayed()
            val screenshot=compose.onRoot().captureToImage().asAndroidBitmap()
            File(context.getExternalFilesDir(null),"image-sheet-$locale.png").outputStream().use {assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG,100,it))}
        }
    }
}
