package seeyuer.sayin.imageeditor.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.sayin.imageeditor.math.ViewportTransform
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.EditHistory
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.EditorTool
import seeyuer.sayin.imageeditor.model.ImageEditSpec
import seeyuer.sayin.imageeditor.model.MosaicMode
import seeyuer.sayin.imageeditor.model.NormalizedRect
import seeyuer.sayin.imageeditor.render.ActiveInteractionState
import seeyuer.sayin.imageeditor.render.EditorLayerCache
import kotlinx.coroutines.delay

@Composable
internal fun ImageEditorScreen(
    editorId: Long,
    naturalWidth: Int,
    naturalHeight: Int,
    initialPreviewBitmap: ImageBitmap?,
    initialSpec: ImageEditSpec = ImageEditSpec(),
    initialTool: EditorTool = EditorTool.RedactRect,
    saving: Boolean,
    saveFailed: Boolean,
    loadWorkBitmap: suspend () -> Bitmap?,
    onDismiss: () -> Unit,
    onDone: (ImageEditSpec) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val history = remember(editorId) { EditHistory(initialSpec) }
    var spec by remember(editorId) { mutableStateOf(initialSpec) }
    var canUndo by remember(editorId) { mutableStateOf(false) }
    var canRedo by remember(editorId) { mutableStateOf(false) }

    var tool by remember(editorId) { mutableStateOf(initialTool) }
    var mosaicMode by remember(editorId) { mutableStateOf(MosaicMode.Brush) }
    var activeColorArgb by remember(editorId) { mutableIntStateOf(0xFF121212.toInt()) }
    var brushWidthRatio by remember(editorId) { mutableFloatStateOf(0.018f) }
    var mosaicWidthRatio by remember(editorId) { mutableFloatStateOf(0.055f) }
    var cropAspectRatio by remember(editorId) { mutableStateOf(CropAspectRatio.Free) }

    var userScale by remember(editorId) { mutableFloatStateOf(1f) }
    var userPan by remember(editorId) { mutableStateOf(Offset.Zero) }
    var latestTransform by remember { mutableStateOf<ViewportTransform?>(null) }

    var barsRevealed by remember(editorId) { mutableStateOf(false) }
    LaunchedEffect(editorId) {
        delay(60L)
        barsRevealed = true
    }

    var opIdCounter by remember(editorId) {
        mutableLongStateOf((initialSpec.ops.maxOfOrNull { it.id } ?: 0L) + 1L)
    }

    val interaction = remember(editorId) { ActiveInteractionState() }

    var workBitmap by remember(editorId) { mutableStateOf<Bitmap?>(null) }
    var layerCache by remember(editorId) { mutableStateOf<EditorLayerCache?>(null) }
    var loadFailed by remember(editorId) { mutableStateOf(false) }

    LaunchedEffect(editorId) {
        val decoded = loadWorkBitmap()
        if (decoded == null) {
            loadFailed = true
            return@LaunchedEffect
        }
        var cache: EditorLayerCache? = null
        try {
            withContext(Dispatchers.Default) { cache = EditorLayerCache(decoded).apply { rebuildAll(initialSpec) } }
            workBitmap = decoded
            layerCache = checkNotNull(cache)
        } finally {
            if (workBitmap !== decoded) {
                cache?.release()
                decoded.recycle()
            }
        }
    }

    DisposableEffect(editorId) {
        onDispose {
            layerCache?.release()
            workBitmap?.recycle()
        }
    }

    fun syncHistoryFlags() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    fun commitSpec(next: ImageEditSpec) {
        spec = history.commit(next)
        syncHistoryFlags()
    }

    BackHandler(enabled = interactive) {
        if (!saving && interaction.selectedRedactId != null) {
            interaction.selectedRedactId = null
        } else {
            onDismiss()
        }
    }

    val fadeAlpha = rememberToolbarFadeAlpha(interaction.isInteracting)

    val topHint = stringResource(when {
        loadFailed -> R.string.image_editor_load_failed
        saveFailed -> R.string.image_editor_save_failed
        saving -> R.string.image_editor_saving
        workBitmap == null -> R.string.image_preparing
        tool == EditorTool.Crop -> R.string.image_editor_crop_hint
        tool == EditorTool.RedactRect && interaction.selectedRedactId != null -> R.string.image_editor_redact_selected
        tool == EditorTool.Brush -> R.string.image_editor_brush_hint
        tool == EditorTool.Mosaic -> R.string.image_editor_mosaic_hint
        else -> R.string.image_editor_redact_hint
    })

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("image-editor"),
    ) {
        val activeDisplayBitmap = workBitmap
        if (activeDisplayBitmap != null) {
            EditorCanvasView(
                displayBitmap = activeDisplayBitmap,
                naturalWidth = naturalWidth.coerceAtLeast(activeDisplayBitmap.width),
                naturalHeight = naturalHeight.coerceAtLeast(activeDisplayBitmap.height),
                spec = spec,
                tool = tool,
                mosaicMode = mosaicMode,
                activeColorArgb = activeColorArgb,
                brushWidthRatio = brushWidthRatio,
                mosaicWidthRatio = mosaicWidthRatio,
                cropAspectRatio = cropAspectRatio,
                userScale = userScale,
                userPan = userPan,
                interaction = interaction,
                layerCache = layerCache,
                gesturesEnabled = !saving && interactive,
                onNextOpId = { opIdCounter++ },
                onCommitSpec = ::commitSpec,
                onTransformChanged = { nextScale, nextPan ->
                    userScale = nextScale
                    userPan = nextPan
                },
                onDeleteSelectedRedact = {
                    val targetId = interaction.selectedRedactId ?: return@EditorCanvasView
                    interaction.selectedRedactId = null
                    commitSpec(spec.copy(ops = spec.ops.filterNot { it.id == targetId }))
                },
                onViewportTransformReady = { latestTransform = it },
                modifier = Modifier.fillMaxSize().testTag("image-editor-canvas"),
            )
        } else if (initialPreviewBitmap != null) {
            androidx.compose.foundation.Image(
                initialPreviewBitmap, null, Modifier.fillMaxSize().padding(top = EditorCanvasTopInset, bottom = EditorCanvasBottomInset),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
        }

        AnimatedVisibility(
            visible = barsRevealed && interactive,
            enter = slideInVertically(spring(dampingRatio = 0.88f, stiffness = 430f)) { -it / 2 } + fadeIn(tween(180)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            EditorTopBar(
                hintText = topHint,
                fadeAlpha = fadeAlpha,
                onClose = onDismiss,
            )
        }

        AnimatedVisibility(
            visible = barsRevealed && interactive && activeDisplayBitmap != null && !saving,
            enter = slideInVertically(spring(dampingRatio = 0.88f, stiffness = 430f)) { it / 2 } + fadeIn(tween(180)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            EditorBottomToolbars(
                tool = tool,
                activeColorArgb = activeColorArgb,
                mosaicMode = mosaicMode,
                mosaicWidthRatio = mosaicWidthRatio,
                cropAspectRatio = cropAspectRatio,
                canUndo = canUndo,
                canRedo = canRedo,
                canResetCrop = spec.cropRect != NormalizedRect.Full || spec.normalizedTurns != 0,
                isFinishing = saving,
                fadeAlpha = fadeAlpha,
                onSelectTool = { nextTool ->
                    if (tool != nextTool) {
                        tool = nextTool
                        interaction.selectedRedactId = null
                    }
                },
                onSelectColor = { colorArgb ->
                    activeColorArgb = colorArgb
                    val selectedId = interaction.selectedRedactId
                    if (tool == EditorTool.RedactRect && selectedId != null) {
                        val updatedOps = spec.ops.map { op ->
                            if (op.id == selectedId && op is EditOp.RedactRect) op.copy(colorArgb = colorArgb) else op
                        }
                        commitSpec(spec.copy(ops = updatedOps))
                    }
                },
                onSelectMosaicMode = { mosaicMode = it },
                onMosaicWidthChange = { mosaicWidthRatio = it },
                onRotate90 = {
                    val nextTurns = (spec.normalizedTurns + 1) % 4
                    commitSpec(spec.copy(rotationQuarterTurns = nextTurns))
                },
                onSelectCropAspectRatio = { ratio ->
                    cropAspectRatio = ratio
                    if (ratio != CropAspectRatio.Free) {
                        latestTransform?.let { vt ->
                            val fitted = vt.fitCropToAspectRatio(ratio)
                            commitSpec(spec.copy(cropRect = fitted))
                        }
                    }
                },
                onResetCrop = {
                    cropAspectRatio = CropAspectRatio.Free
                    commitSpec(spec.copy(rotationQuarterTurns = 0, cropRect = NormalizedRect.Full))
                },
                onUndo = {
                    history.undo()?.let { prev ->
                        spec = prev
                        syncHistoryFlags()
                        if (spec.ops.none { it.id == interaction.selectedRedactId }) {
                            interaction.selectedRedactId = null
                        }
                        layerCache?.rebuildAll(spec)
                        interaction.invalidateDraw()
                    }
                },
                onRedo = {
                    history.redo()?.let { next ->
                        spec = next
                        syncHistoryFlags()
                        layerCache?.rebuildAll(spec)
                        interaction.invalidateDraw()
                    }
                },
                onDone = { if (!saving) onDone(spec) },
            )
        }
    }
}
