package seeyuer.sayin.imageeditor

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import java.io.FileInputStream
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.model.NormalizedRect
import seeyuer.sayin.imageeditor.ui.EditorPaletteArgb
import seeyuer.sayin.imageeditor.ui.ImageEditorScreen

class AnnotationUiInstrumentedTest {
    @get:Rule(order = 0)
    val foreground = object : ExternalResource() {
        override fun before() {
            val packageName = InstrumentationRegistry.getInstrumentation().targetContext.packageName
            check(packageName.endsWith(".imagetest"))
            automation.executeShellCommand("am start -W -n $packageName/androidx.activity.ComponentActivity").use { output ->
                FileInputStream(output.fileDescriptor).use { it.readBytes() }
            }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun annotationsCanBeCreatedInUnusedImageAreas() = withEditor {
        selectTool("arrow")
        swipeImage(.18f, .23f, .65f, .23f)
        node("tool-magnifier").assertDoesNotExist()
        selectTool("text")
        tapImage(.17f, .49f)
        node("inline-text").assertIsFocused().performTextInput("annotation")
        node("confirm-text").performClick()
        val ops = save().ops
        assertEquals(1, ops.filterIsInstance<EditOp.Arrow>().size)
        assertEquals("annotation", ops.filterIsInstance<EditOp.Text>().single().text)
    }

    @Test fun arrowReselectsAcrossToolsAndDragIsOneHistoryEntry() {
        val arrow = EditOp.Arrow(1, .2f, .25f, .65f, .25f, 0xFFFF0000.toInt(), .018f)
        withEditor(arrow) {
            selectTool("brush")
            tapImage(.43f, .25f)
            node("tool-arrow").assertIsSelected()
            node("undo").assertIsNotEnabled()
            swipeImage(.65f, .25f, .76f, .41f)
            node("undo").performClick().assertIsNotEnabled()
            node("redo").performClick()
            node("width-2").performScrollTo().performClick().assertIsSelected()
            node("color-1").performScrollTo().performClick()
            val updated = save().ops.single() as EditOp.Arrow
            assertEquals(arrow.id, updated.id)
            assertEquals(arrow.startX, updated.startX, .01f)
            assertEquals(.76f, updated.endX, .02f)
            assertEquals(.41f, updated.endY, .02f)
            assertEquals(.036f, updated.widthRatio, .001f)
            assertEquals(EditorPaletteArgb[1], updated.colorArgb)
        }
    }

    @Test fun textCanBeReeditedAndResizedOnTheImage() {
        val text = EditOp.Text(1, .26f, .33f, "Before", 0xFF000000.toInt(), .07f, .38f)
        withEditor(text) {
            tapImage(.31f, .36f)
            node("tool-text").assertIsSelected()
            node("edit-text").performClick()
            val field = node("inline-text")
            field.assertIsFocused().assertTextEquals("Before")
            field.performTextReplacement("After")
            val corners = listOf(
                "top-left" to Offset(-1f, -1f),
                "top-right" to Offset(1f, -1f),
                "bottom-left" to Offset(-1f, 1f),
                "bottom-right" to Offset(1f, 1f),
            )
            val step = 10f * compose.density.density
            for ((corner, direction) in corners) {
                val before = field.fetchSemanticsNode().boundsInRoot
                node("resize-text-" + corner).performTouchInput {
                    down(center)
                    repeat(3) { moveBy(direction * step) }
                    up()
                }
                val after = field.fetchSemanticsNode().boundsInRoot
                assertTrue(corner, after.width > before.width)
                assertTrue(corner, after.height > before.height)
                assertEquals(corner, if (direction.x < 0) before.right else before.left,
                    if (direction.x < 0) after.right else after.left, 2f)
                assertEquals(corner, if (direction.y < 0) before.bottom else before.top,
                    if (direction.y < 0) after.bottom else after.top, 2f)
            }
            node("confirm-text").performClick()
            field.assertDoesNotExist()
            val updated = save().ops.single() as EditOp.Text
            assertEquals("After", updated.text)
            assertTrue(updated.x < text.x)
            assertTrue(updated.y < text.y)
            assertTrue(updated.boxWidthRatio > text.boxWidthRatio)
            assertTrue(updated.boxHeightRatio > 0f)
        }
    }

    @Test fun textRotationCanBeReselectedAndResized() {
        val text = EditOp.Text(1, .30f, .35f, "Before", 0xFF000000.toInt(), .07f, .40f, .12f)
        withEditor(text) {
            tapImage(.35f, .39f)
            node("edit-text").performClick()
            val field = node("inline-text")
            field.assertIsFocused()
            val before = field.fetchSemanticsNode().boundsInRoot
            rotateSelection("text", before.center)
            val rotated = field.fetchSemanticsNode().boundsInRoot
            assertEquals(before.width, rotated.height, 3f)
            assertEquals(before.height, rotated.width, 3f)
            node("confirm-text").performClick()
            node("undo").performClick().assertIsNotEnabled()
            node("redo").performClick()
            tapImage(.15f, .55f)
            node("edit-text").assertDoesNotExist()
            tapImage(.50f, .53f)
            node("edit-text").performClick()
            field.assertIsFocused().assertTextEquals("Before")
            val beforeResize = field.fetchSemanticsNode().boundsInRoot
            node("resize-text-bottom-right").performTouchInput {
                swipe(center, center + Offset(-30f, 50f))
            }
            val resized = field.fetchSemanticsNode().boundsInRoot
            assertTrue(resized.width > beforeResize.width)
            assertTrue(resized.height > beforeResize.height)
            assertEquals(beforeResize.right, resized.right, 3f)
            assertEquals(beforeResize.top, resized.top, 3f)
            node("confirm-text").performClick()
            val updated = save().ops.single() as EditOp.Text
            assertEquals(90f, updated.rotationDegrees, 2f)
            assertTrue(updated.boxWidthRatio > text.boxWidthRatio)
            assertTrue(updated.boxHeightRatio > text.boxHeightRatio)
        }
    }

    @Test fun rectangleRotationCanBeReselectedAndRedone() {
        val redact = EditOp.RedactRect(1, 0xFF000000.toInt(), NormalizedRect(.13f, .25f, .47f, .37f))
        val mosaic = EditOp.MosaicOp.Rect(2, NormalizedRect(.55f, .42f, .89f, .54f))
        withEditor(redact, mosaic) {
            tapImage(.30f, .31f)
            rotateSelection("shape", imagePointInRoot(.30f, .31f))
            node("undo").performClick().assertIsNotEnabled()
            node("redo").performClick()
            tapImage(.05f, .53f)
            node("rotate-shape").assertDoesNotExist()
            tapImage(.30f, .44f)
            node("tool-redactrect").assertIsSelected()
            node("rotate-shape").assertExists()
            tapImage(.72f, .48f)
            node("tool-mosaic").assertIsSelected()
            rotateSelection("shape", imagePointInRoot(.72f, .48f))
            tapImage(.05f, .60f)
            tapImage(.72f, .61f)
            node("rotate-shape").assertExists()
            val ops = save().ops
            val rotatedRedact = ops[0] as EditOp.RedactRect
            val rotatedMosaic = ops[1] as EditOp.MosaicOp.Rect
            assertEquals(redact.rect, rotatedRedact.rect)
            assertEquals(mosaic.rect, rotatedMosaic.rect)
            assertEquals(90f, rotatedRedact.rotationDegrees, 2f)
            assertEquals(90f, rotatedMosaic.rotationDegrees, 2f)
        }
    }

    @Test fun rectanglesAndStrokesCanBeReeditedAndDeletionCanBeUndone() {
        val mosaic = EditOp.MosaicOp.Rect(1, NormalizedRect(.52f, .16f, .78f, .42f))
        val redact = EditOp.RedactRect(2, 0xFF000000.toInt(), NormalizedRect(.16f, .18f, .42f, .42f))
        val brush = EditOp.BrushStroke(3, 0xFF000000.toInt(), .018f, floatArrayOf(.16f, .57f, .42f, .57f))
        val pixelStroke = EditOp.MosaicOp.Stroke(4, .055f, floatArrayOf(.55f, .62f, .81f, .62f))
        withEditor(mosaic, redact, brush, pixelStroke) {
            tapImage(.65f, .29f)
            node("tool-mosaic").assertIsSelected()
            swipeImage(.65f, .29f, .69f, .39f)
            tapImage(.29f, .30f)
            node("tool-redactrect").assertIsSelected()
            swipeImage(.42f, .42f, .46f, .48f)
            tapImage(.28f, .57f)
            node("tool-brush").assertIsSelected()
            node("color-0").performScrollTo().performClick()
            node("delete-effect").performClick().assertDoesNotExist()
            node("undo").performClick()
            tapImage(.67f, .62f)
            node("tool-mosaic").assertIsSelected()
            node("width-0").performScrollTo().performClick().assertIsSelected()
            tapImage(.5f, .83f)
            node("delete-effect").assertDoesNotExist()
            val ops = save().ops
            assertEquals(.56f, (ops[0] as EditOp.MosaicOp.Rect).rect.left, .02f)
            assertEquals(.26f, (ops[0] as EditOp.MosaicOp.Rect).rect.top, .02f)
            assertEquals(.48f, (ops[1] as EditOp.RedactRect).rect.bottom, .02f)
            assertEquals(EditorPaletteArgb[0], (ops[2] as EditOp.BrushStroke).colorArgb)
            assertEquals(.024f, (ops[3] as EditOp.MosaicOp.Stroke).widthRatio, .001f)
        }
    }

    private var result: ImageEditSpec? = null
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun withEditor(vararg ops: EditOp, action: () -> Unit) {
        val source = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        try {
            compose.setContent {
                ImageEditorScreen(
                    "annotations", 200, 200, source, initialSpec = ImageEditSpec(ops = ops.toList()),
                    onDismiss = {}, onDone = { result = it; null }, modifier = Modifier.testTag("editor"),
                )
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("image-editor-done").fetchSemanticsNodes().isNotEmpty() }
            action()
        } finally {
            source.recycle()
        }
    }

    private fun node(tag: String) = compose.onNodeWithTag("image-editor-$tag")

    private fun selectTool(name: String) {
        node("tool-$name").performScrollTo().performClick()
    }

    private fun TouchInjectionScope.imagePoint(x: Float, y: Float): Offset {
        val top = 78f * compose.density.density
        val bottom = height - 164f * compose.density.density
        val side = minOf(width.toFloat(), bottom - top)
        return Offset((width - side) / 2f + side * x, (top + bottom - side) / 2f + side * y)
    }

    private fun tapImage(x: Float, y: Float) {
        compose.onNodeWithTag("editor").performTouchInput { click(imagePoint(x, y)) }
    }

    private fun swipeImage(x: Float, y: Float, endX: Float, endY: Float) {
        compose.onNodeWithTag("editor").performTouchInput { swipe(imagePoint(x, y), imagePoint(endX, endY)) }
    }

    private fun imagePointInRoot(x: Float, y: Float): Offset {
        val editor = compose.onNodeWithTag("editor")
        val origin = editor.fetchSemanticsNode().boundsInRoot.topLeft
        var point = Offset.Zero
        editor.performTouchInput { point = origin + imagePoint(x, y) }
        return point
    }

    private fun rotateSelection(tag: String, pivot: Offset) {
        val handle = node("rotate-" + tag)
        val radius = handle.fetchSemanticsNode().boundsInRoot.center - pivot
        handle.performTouchInput { swipe(center, center + Offset(-radius.y, radius.x) - radius) }
    }

    private fun save(): ImageEditSpec {
        node("done").performClick()
        compose.waitUntil(5_000) { result != null }
        return checkNotNull(result)
    }

}
