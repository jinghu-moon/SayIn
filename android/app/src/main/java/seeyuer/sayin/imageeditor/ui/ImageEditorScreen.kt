package seeyuer.sayin.imageeditor.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import seeyuer.sayin.imageeditor.math.RotationMath
import seeyuer.sayin.imageeditor.gesture.editorTool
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
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import seeyuer.sayin.R

@Composable
internal fun ImageEditorScreen(
    imageKey: String,
    naturalWidth: Int,
    naturalHeight: Int,
    loadWorkBitmap: suspend () -> Bitmap?,
    initialSpec: ImageEditSpec = ImageEditSpec(),
    initialTool: EditorTool = EditorTool.RedactRect,
    onDismiss: () -> Unit,
    onDone: (spec: ImageEditSpec) -> Unit,
    modifier: Modifier = Modifier,
    saving: Boolean = false,
    saveFailed: Boolean = false,
    interactive: Boolean = true,
) {
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val history = remember(imageKey) { EditHistory(initialSpec) }
    var spec by remember(imageKey) { mutableStateOf(initialSpec) }
    var canUndo by remember(imageKey) { mutableStateOf(false) }
    var canRedo by remember(imageKey) { mutableStateOf(false) }

    var tool by remember(imageKey) { mutableStateOf(initialTool) }
    var mosaicMode by remember(imageKey) { mutableStateOf(MosaicMode.Brush) }
    var activeColorArgb by remember(imageKey) { mutableIntStateOf(0xFF121212.toInt()) }
    var brushWidthRatio by remember(imageKey) { mutableFloatStateOf(0.018f) }
    var mosaicWidthRatio by remember(imageKey) { mutableFloatStateOf(0.055f) }
    var cropAspectRatio by remember(imageKey) { mutableStateOf(CropAspectRatio.Free) }

    var userScale by remember(imageKey) { mutableFloatStateOf(1f) }
    var userPan by remember(imageKey) { mutableStateOf(Offset.Zero) }
    var latestTransform by remember { mutableStateOf<ViewportTransform?>(null) }
    val isFinishing = saving || !interactive

    var barsRevealed by remember(imageKey) { mutableStateOf(false) }
    LaunchedEffect(imageKey) {
        delay(60L)
        barsRevealed = true
    }

    var opIdCounter by remember(imageKey) {
        mutableLongStateOf((initialSpec.ops.maxOfOrNull { it.id } ?: 0L) + 1L)
    }

    val interaction = remember(imageKey) { ActiveInteractionState() }

    var workBitmap by remember(imageKey) { mutableStateOf<Bitmap?>(null) }
    var layerCache by remember(imageKey) { mutableStateOf<EditorLayerCache?>(null) }

    var loadFailed by remember(imageKey) { mutableStateOf(false) }
    LaunchedEffect(imageKey) {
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

    DisposableEffect(imageKey) {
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

    fun editEffect(id: Long, change: (EditOp) -> EditOp?) {
        val previous = spec.ops.firstOrNull { it.id == id } ?: return
        val updated = change(previous)
        if (updated == previous) return
        commitSpec(spec.copy(ops = spec.ops.mapNotNull { if (it.id == id) updated else it }))
        when (previous) {
            is EditOp.MosaicOp -> layerCache?.rebuildMosaic(spec.ops)
            is EditOp.BrushStroke -> layerCache?.rebuildInk(spec)
            else -> Unit
        }
        interaction.invalidateDraw()
    }

    fun selectEffect(op: EditOp?) {
        interaction.selectedEffectId = op?.id
        if (op != null) tool = op.editorTool
        when (op) {
            is EditOp.MosaicOp.Rect -> mosaicMode = MosaicMode.Rect
            is EditOp.MosaicOp.Stroke -> mosaicMode = if (op.isEraser) MosaicMode.Eraser else MosaicMode.Brush
            else -> Unit
        }
    }

    var textDraft by remember(imageKey) { mutableStateOf<EditOp.Text?>(null) }

    fun beginText(position: Offset, original: EditOp.Text?) {
        val transform = latestTransform ?: return
        val imageWidth = transform.srcWidth * transform.effectiveScale
        if (imageWidth <= 0f) return
        val available = spec.cropRect.width
        val minimumWidth = minOf(available, with(density) { 56.dp.toPx() } / imageWidth)
        val x = position.x.coerceIn(spec.cropRect.left, (spec.cropRect.right - minimumWidth).coerceAtLeast(spec.cropRect.left))
        val defaultWidth = with(density) { 160.dp.toPx() } / imageWidth
        val width = minOf(defaultWidth, spec.cropRect.right - x).coerceAtLeast(minimumWidth)
        textDraft = original ?: EditOp.Text(
            id = opIdCounter++, x = x, y = position.y, text = "",
            colorArgb = activeColorArgb, sizeRatio = .06f, boxWidthRatio = width,
        )
    }

    fun finishText() {
        val draft = textDraft ?: return
        textDraft = null
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        if (draft.text.isBlank()) return
        if (spec.ops.any { it.id == draft.id }) {
            editEffect(draft.id) { draft }
        } else {
            commitSpec(spec.copy(ops = spec.ops + draft))
        }
        selectEffect(draft)
    }

    fun restoreSpec(restored: ImageEditSpec) {
        spec = restored
        syncHistoryFlags()
        if (restored.ops.none { it.id == interaction.selectedEffectId }) selectEffect(null)
        layerCache?.rebuildAll(restored)
        interaction.invalidateDraw()
    }

    BackHandler(enabled = interactive) {
        if (isFinishing) {
            return@BackHandler
        } else if (textDraft != null) {
            finishText()
        } else if (interaction.selectedEffectId != null) {
            interaction.selectedEffectId = null
        } else {
            onDismiss()
        }
    }

    val selectedEffect = spec.ops.firstOrNull { it.id == interaction.selectedEffectId }
    val activeDisplayBitmap = workBitmap
    val fadeAlpha = rememberToolbarFadeAlpha(interaction.isInteracting)

    val topHint = when {
        loadFailed -> stringResource(R.string.image_editor_load_failed)
        saving -> stringResource(R.string.image_editor_saving)
        saveFailed -> stringResource(R.string.image_editor_save_failed)
        activeDisplayBitmap == null -> stringResource(R.string.image_preparing)
        tool == EditorTool.Crop -> stringResource(R.string.image_editor_hint_crop)
        selectedEffect is EditOp.BrushStroke || selectedEffect is EditOp.MosaicOp.Stroke ->
            stringResource(R.string.image_editor_hint_stroke_selected)
        textDraft != null -> stringResource(R.string.image_editor_hint_resize_text)
        selectedEffect is EditOp.Text -> stringResource(R.string.image_editor_hint_text_selected)
        selectedEffect != null -> stringResource(R.string.image_editor_hint_effect_selected)
        tool == EditorTool.Arrow -> stringResource(R.string.image_editor_hint_arrow)
        tool == EditorTool.Text -> stringResource(R.string.image_editor_hint_text)
        tool == EditorTool.Brush -> stringResource(R.string.image_editor_hint_brush)
        else -> stringResource(R.string.image_editor_hint_redact)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("image-editor")
            .background(Color(0xFF0B0B0D)),
    ) {
        val configuration = LocalConfiguration.current
        val landscape = configuration.screenWidthDp > configuration.screenHeightDp
        val layoutDirection = LocalLayoutDirection.current
        val screenWidth = with(density) { maxWidth.toPx() }
        val screenHeight = with(density) { maxHeight.toPx() }
        val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val safeLeft = insets.getLeft(density, LayoutDirection.Ltr).toFloat()
        val safeRight = insets.getRight(density, LayoutDirection.Ltr).toFloat()
        val safeTop = insets.getTop(density).toFloat()
        val safeBottom = insets.getBottom(density).toFloat()
        val imeBottom = WindowInsets.ime.getBottom(density).toFloat()
        var topBarHeight by remember(density, safeTop, landscape) {
            mutableFloatStateOf(safeTop + with(density) { 66.dp.toPx() })
        }
        var bottomBarHeight by remember(density, safeBottom, textDraft != null) {
            mutableFloatStateOf(safeBottom + with(density) { (if (textDraft != null) 84.dp else 150.dp).toPx() })
        }
        val leftRailWidth = with(density) { (if (layoutDirection == LayoutDirection.Ltr) 84.dp else 108.dp).toPx() }
        val rightRailWidth = with(density) { (if (layoutDirection == LayoutDirection.Ltr) 108.dp else 84.dp).toPx() }
        val contentLeft = safeLeft + if (landscape) leftRailWidth else 0f
        val contentRight = screenWidth - safeRight - if (landscape) rightRailWidth else 0f
        val contentBottom = if (landscape) {
            screenHeight - maxOf(safeBottom, if (textDraft != null) imeBottom else 0f) - with(density) { 14.dp.toPx() }
        } else {
            screenHeight - bottomBarHeight - if (textDraft != null) imeBottom else 0f
        }
        val safeViewport = Rect(
            contentLeft, topBarHeight,
            contentRight.coerceAtLeast(contentLeft + 1f),
            contentBottom.coerceAtLeast(topBarHeight + 1f),
        )
        val displayViewport = if (landscape) safeViewport else Rect(0f, 0f, screenWidth, screenHeight)
        val rotatedCrop = RotationMath.srcRectToRotRect(spec.cropRect, spec.normalizedTurns)
        val srcWidth = naturalWidth.coerceAtLeast(activeDisplayBitmap?.width ?: 1)
        val srcHeight = naturalHeight.coerceAtLeast(activeDisplayBitmap?.height ?: 1)
        val imageWidth = rotatedCrop.width * if (spec.normalizedTurns % 2 == 0) srcWidth else srcHeight
        val imageHeight = rotatedCrop.height * if (spec.normalizedTurns % 2 == 0) srcHeight else srcWidth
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
                displayViewportRect = displayViewport,
                safeViewportRect = safeViewport,
                fillViewport = !landscape && imageHeight > imageWidth,
                interaction = interaction,
                layerCache = layerCache,
                editingTextId = textDraft?.id,
                onNextOpId = { opIdCounter++ },
                onTextRequested = ::beginText,
                onCommitSpec = { commitSpec(it) },
                onTransformChanged = { nextScale, nextPan ->
                    userScale = nextScale
                    userPan = nextPan
                },
                onEffectSelected = { selectEffect(it) },
                onViewportTransformReady = { latestTransform = it },
                modifier = Modifier.fillMaxSize().testTag("image-editor-canvas"),
            )
        }

        val draft = textDraft
        val transform = latestTransform
        if (draft != null && transform != null && transform.viewportRect.width > 0f) {
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = ::finishText,
            ))
            InlineImageTextEditor(
                draft = draft,
                transform = transform,
                onChangeText = { text -> textDraft = textDraft?.copy(text = text) },
                onTransform = { updated ->
                    textDraft = textDraft?.copy(
                        x = updated.x, y = updated.y,
                        boxWidthRatio = updated.boxWidthRatio, boxHeightRatio = updated.boxHeightRatio,
                        rotationDegrees = updated.rotationDegrees,
                    )
                },
            )
        }

        AnimatedVisibility(
            visible = barsRevealed,
            enter = slideInVertically(spring(dampingRatio = 0.88f, stiffness = 430f)) { -it / 2 } + fadeIn(tween(180)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            EditorTopBar(
                hintText = topHint,
                fadeAlpha = fadeAlpha,
                onClose = onDismiss,
                textEditing = textDraft != null,
                isFinishing = isFinishing,
                onDone = {
                    if (isFinishing || interaction.isInteracting) return@EditorTopBar
                    if (textDraft != null) {
                        finishText()
                        return@EditorTopBar
                    }
                    if (workBitmap != null) onDone(spec)
                },
                modifier = Modifier.onSizeChanged { topBarHeight = it.height.toFloat() },
            )
        }

        AnimatedVisibility(
            visible = barsRevealed,
            enter = slideInVertically(spring(dampingRatio = 0.88f, stiffness = 430f)) { it / 2 } + fadeIn(tween(180)),
            modifier = Modifier.align(Alignment.BottomCenter)
                .then(if (landscape) Modifier.fillMaxSize() else Modifier)
                .then(if (textDraft != null) Modifier.imePadding() else Modifier),
        ) {
            EditorBottomToolbars(
                landscape = landscape,
                modifier = if (landscape) {
                    Modifier.padding(
                        start = with(density) { (if (layoutDirection == LayoutDirection.Ltr) safeLeft else safeRight).toDp() },
                        end = with(density) { (if (layoutDirection == LayoutDirection.Ltr) safeRight else safeLeft).toDp() },
                        top = with(density) { topBarHeight.toDp() },
                        bottom = with(density) { safeBottom.toDp() },
                    )
                } else Modifier.onSizeChanged { bottomBarHeight = it.height.toFloat() },
                tool = tool,
                selectedEffect = selectedEffect,
                activeColorArgb = textDraft?.colorArgb ?: activeColorArgb,
                mosaicMode = mosaicMode,
                mosaicWidthRatio = mosaicWidthRatio,
                cropAspectRatio = cropAspectRatio,
                canUndo = canUndo,
                canRedo = canRedo,
                canResetCrop = spec.cropRect != NormalizedRect.Full || spec.normalizedTurns != 0,
                fadeAlpha = fadeAlpha,
                onSelectTool = { nextTool ->
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    selectEffect(null)
                    tool = nextTool
                },
                onSelectColor = { color ->
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    val editing = textDraft
                    if (editing != null) {
                        textDraft = editing.copy(colorArgb = color)
                        return@EditorBottomToolbars
                    }
                    val id = interaction.selectedEffectId
                    if (id == null) {
                        activeColorArgb = color
                    } else {
                        editEffect(id) {
                            when (it) {
                                is EditOp.Arrow -> it.copy(colorArgb = color)
                                is EditOp.Text -> it.copy(colorArgb = color)
                                is EditOp.BrushStroke -> it.copy(colorArgb = color)
                                is EditOp.RedactRect -> it.copy(colorArgb = color)
                                else -> it
                            }
                        }
                    }
                },
                onEditText = { op ->
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    beginText(Offset(op.x, op.y), op)
                },
                onEditWidth = { op, width ->
                    if (interaction.isInteracting || interaction.selectedEffectId != op.id) return@EditorBottomToolbars
                    editEffect(op.id) {
                        when (it) {
                            is EditOp.Arrow -> it.copy(widthRatio = width)
                            is EditOp.BrushStroke -> it.copy(widthRatio = width)
                            is EditOp.MosaicOp.Stroke -> it.copy(widthRatio = width)
                            else -> it
                        }
                    }
                },
                textEditing = textDraft != null,
                onDeleteEffect = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    interaction.selectedEffectId?.let { id -> editEffect(id) { null } }
                    selectEffect(null)
                },
                onSelectMosaicMode = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    mosaicMode = it
                },
                onMosaicWidthChange = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    mosaicWidthRatio = it
                },
                onRotate90 = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    val nextTurns = (spec.normalizedTurns + 1) % 4
                    commitSpec(spec.copy(rotationQuarterTurns = nextTurns))
                },
                onSelectCropAspectRatio = { ratio ->
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    cropAspectRatio = ratio
                    if (ratio != CropAspectRatio.Free) {
                        latestTransform?.let { vt ->
                            val fitted = vt.fitCropToAspectRatio(ratio)
                            commitSpec(spec.copy(cropRect = fitted))
                        }
                    }
                },
                onResetCrop = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    cropAspectRatio = CropAspectRatio.Free
                    commitSpec(spec.copy(rotationQuarterTurns = 0, cropRect = NormalizedRect.Full))
                },
                onUndo = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    history.undo()?.let(::restoreSpec)
                },
                onRedo = {
                    if (interaction.isInteracting) return@EditorBottomToolbars
                    history.redo()?.let(::restoreSpec)
                },
            )
        }
        if (isFinishing) {
            Box(Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {},
            ))
        }
    }
}
