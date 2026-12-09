package seeyuer.sayin.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import seeyuer.sayin.data.EditingImage
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.ui.EditorCanvasBottomInset
import seeyuer.sayin.imageeditor.ui.EditorCanvasTopInset
import seeyuer.sayin.imageeditor.ui.ImageEditorScreen

@Composable
internal fun ImageEditorDialog(
    editor: EditingImage,
    origin: PhotoFrame?,
    returning: Boolean,
    destination: () -> PhotoFrame?,
    expectDestination: Boolean,
    loadWorkBitmap: suspend () -> Bitmap?,
    onClose: () -> Unit,
    onSave: (ImageEditSpec) -> Unit,
    onFinished: () -> Unit,
) {
    val motion = remember { Animatable(0f) }
    var window by remember { mutableStateOf(Rect.Zero) }
    var outgoing by remember { mutableStateOf<PhotoFrame?>(null) }
    val currentDestination by rememberUpdatedState(destination)
    val currentFinished by rememberUpdatedState(onFinished)
    val density = LocalDensity.current
    val viewport = with(density) {
        val top = window.top + EditorCanvasTopInset.toPx()
        Rect(window.left, top, window.right, (window.bottom - EditorCanvasBottomInset.toPx()).coerceAtLeast(top + 1f))
    }
    val photo = if (returning) outgoing else origin
    val sheetBounds = photo?.bounds

    LaunchedEffect(returning, window.isEmpty) {
        if (!returning && !window.isEmpty) motion.animateTo(1f, spring(dampingRatio = .95f, stiffness = 480f))
    }
    LaunchedEffect(returning) {
        if (!returning) return@LaunchedEffect
        if (expectDestination) {
            outgoing = currentDestination() ?: withTimeoutOrNull(240) {
                snapshotFlow { currentDestination() }.filterNotNull().first()
            }
        }
        motion.animateTo(0f, spring(dampingRatio = .95f, stiffness = 480f))
        currentFinished()
    }

    FullscreenPhotoDialog(onDismiss = { if (!returning) onClose() }) {
        Box(Modifier.fillMaxSize().onPhotoScreenBounds { window = it }.testTag("image-editor-window")) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = motion.value.coerceIn(0f, 1f) }
                .background(Color(0xFF0B0B0D)))
            ImageEditorScreen(
                editor.id, editor.source.metadata.width, editor.source.metadata.height, origin?.image, editor.spec,
                saving = editor.saving, saveFailed = editor.failed, loadWorkBitmap = loadWorkBitmap,
                onDismiss = { if (!returning) onClose() }, onDone = { if (!returning) onSave(it) },
                interactive = !returning,
                modifier = Modifier.graphicsLayer {
                    val progress = motion.value.coerceIn(0f, 1f)
                    alpha = if (sheetBounds == null) progress else ((progress - .55f) / .45f).coerceIn(0f, 1f)
                },
            )
            if (photo != null && sheetBounds != null && !window.isEmpty) {
                val base = fittedImageRect(window, photo.image)
                val canvas = fittedImageRect(viewport, photo.image)
                Image(photo.image, null, Modifier.fillMaxSize().graphicsLayer {
                    val progress = motion.value.coerceIn(0f, 1f)
                    val bounds = interpolateImageRect(sheetBounds, canvas, progress)
                    scaleX = bounds.width / base.width
                    scaleY = bounds.height / base.height
                    translationX = bounds.center.x - base.center.x
                    translationY = bounds.center.y - base.center.y
                    alpha = ((1f - progress) / .35f).coerceIn(0f, 1f)
                }, contentScale = ContentScale.Fit)
            }
        }
    }
}
