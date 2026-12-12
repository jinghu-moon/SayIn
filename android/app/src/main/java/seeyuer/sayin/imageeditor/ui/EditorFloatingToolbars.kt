package seeyuer.sayin.imageeditor.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.EditorTool
import seeyuer.sayin.imageeditor.model.EditOp
import seeyuer.sayin.imageeditor.model.MosaicMode
import seeyuer.sayin.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay
import kotlin.math.abs

val EditorPaletteArgb = intArrayOf(
    0xFFEF4444.toInt(),
    0xFFFACC15.toInt(),
    0xFF22C55E.toInt(),
    0xFF0EA5E9.toInt(),
    0xFF818CF8.toInt(),
    0xFF121212.toInt(),
    0xFFFFFFFF.toInt(),
)

private val CapsuleBg = Color(0xE6222226)
private val CapsuleStroke = Color(0x26FFFFFF)
private val ActiveChipBg = Color(0xFF3E3E44)
private val BrandBlue = Color(0xFF1F75DB)
private val ActiveBlueTint = Color(0xFF60A5FA)

@Composable
fun rememberToolbarFadeAlpha(isInteracting: Boolean): Float {
    var visualDimmed by remember { mutableStateOf(false) }
    LaunchedEffect(isInteracting) {
        if (isInteracting) {
            visualDimmed = true
        } else {
            delay(100L)
            visualDimmed = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (visualDimmed) 0.16f else 1f,
        animationSpec = tween(durationMillis = if (visualDimmed) 120 else 170),
        label = "toolbarFadeAlpha",
    )
    return alpha
}

@Composable
fun EditorTopBar(
    hintText: String,
    fadeAlpha: Float,
    onClose: () -> Unit,
    textEditing: Boolean,
    isFinishing: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val doneLabel = stringResource(if (isFinishing) R.string.image_editor_finishing else R.string.image_editor_done)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(fadeAlpha),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(42.dp)
                .testTag("image-editor-close")
                .clip(CircleShape)
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, CircleShape)
                .clickable(onClick = onClose),
        ) {
            EditorVectorIcon(EditorIconType.Close, tint = Color.White, size = 18.dp)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 50.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 9.dp),
        ) {
            EditorVectorIcon(EditorIconType.Info, tint = Color(0xFFD0D0D6), size = 15.dp)
            BasicText(
                text = hintText,
                modifier = Modifier.testTag("image-editor-hint"),
                style = TextStyle(
                    color = Color(0xFFF2F2F7),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(42.dp)
                .clip(CircleShape)
                .background(if (isFinishing) BrandBlue.copy(alpha = .65f) else BrandBlue)
                .clickable(enabled = !isFinishing, onClick = onDone)
                .testTag(if (textEditing) "image-editor-confirm-text" else "image-editor-done")
                .semantics { contentDescription = doneLabel },
        ) {
            EditorVectorIcon(EditorIconType.Check, tint = Color.White, size = 22.dp)
        }
    }
}

@Composable
fun EditorBottomToolbars(
    tool: EditorTool,
    selectedEffect: EditOp?,
    activeColorArgb: Int,
    mosaicMode: MosaicMode,
    mosaicWidthRatio: Float,
    cropAspectRatio: CropAspectRatio,
    canUndo: Boolean,
    canRedo: Boolean,
    canResetCrop: Boolean,
    fadeAlpha: Float,
    onSelectTool: (EditorTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onEditText: (EditOp.Text) -> Unit,
    onEditWidth: (EditOp, Float) -> Unit,
    onDeleteEffect: () -> Unit,
    textEditing: Boolean,
    onSelectMosaicMode: (MosaicMode) -> Unit,
    onMosaicWidthChange: (Float) -> Unit,
    onRotate90: () -> Unit,
    onSelectCropAspectRatio: (CropAspectRatio) -> Unit,
    onResetCrop: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
    landscape: Boolean = false,
) {
    val toolButtons: @Composable () -> Unit = {
        ToolTabButton(EditorIconType.Brush, tool == EditorTool.Brush) { onSelectTool(EditorTool.Brush) }
        ToolTabButton(EditorIconType.RedactRect, tool == EditorTool.RedactRect) { onSelectTool(EditorTool.RedactRect) }
        ToolTabButton(EditorIconType.Mosaic, tool == EditorTool.Mosaic) { onSelectTool(EditorTool.Mosaic) }
        ToolTabButton(EditorIconType.Crop, tool == EditorTool.Crop) { onSelectTool(EditorTool.Crop) }
        ToolTabButton(EditorIconType.Arrow, tool == EditorTool.Arrow) { onSelectTool(EditorTool.Arrow) }
        ToolTabButton(EditorIconType.Text, tool == EditorTool.Text) { onSelectTool(EditorTool.Text) }
    }
    if (landscape) {
        Box(modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 14.dp).alpha(fadeAlpha)) {
            if (!textEditing) {
                Column(
                    Modifier.align(Alignment.CenterStart).width(56.dp).fillMaxHeight()
                        .clip(RoundedCornerShape(28.dp)).background(CapsuleBg)
                        .border(.5.dp, CapsuleStroke, RoundedCornerShape(28.dp))
                        .verticalScroll(rememberScrollState()).padding(vertical = 5.dp)
                        .testTag("image-editor-tool-row"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) { toolButtons() }
            }
            Column(
                Modifier.align(Alignment.CenterEnd).width(80.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp)).background(CapsuleBg)
                    .border(.5.dp, CapsuleStroke, RoundedCornerShape(28.dp))
                    .verticalScroll(rememberScrollState()).padding(vertical = 12.dp)
                    .testTag("image-editor-toolbar"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    textEditing -> ColorSwatches(activeColorArgb, onSelectColor, vertical = true)
                    selectedEffect != null -> SelectedEffectRow(
                        selectedEffect, canUndo, canRedo, onSelectColor,
                        onEditText, onEditWidth, onDeleteEffect, onUndo, onRedo, vertical = true,
                    )
                    tool == EditorTool.Crop -> CropSubRow(
                        cropAspectRatio, canResetCrop, onRotate90, onSelectCropAspectRatio, onResetCrop,
                        vertical = true,
                    )
                    tool == EditorTool.Mosaic -> MosaicSubRow(
                        mosaicMode, mosaicWidthRatio, canUndo, canRedo,
                        onSelectMosaicMode, onMosaicWidthChange, onUndo, onRedo, vertical = true,
                    )
                    else -> {
                        ColorSwatches(activeColorArgb, onSelectColor, vertical = true)
                        UndoRedoPair(canUndo, canRedo, onUndo, onRedo, vertical = true)
                    }
                }
            }
        }
        return
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .alpha(fadeAlpha),
    ) {
        if (textEditing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(CapsuleBg)
                    .border(.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ColorSwatches(activeColorArgb, onSelectColor, Modifier.weight(1f).horizontalScroll(rememberScrollState()))
            }
            return@Column
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag("image-editor-toolbar")
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (selectedEffect != null) {
                SelectedEffectRow(
                    selectedEffect, canUndo, canRedo, onSelectColor,
                    onEditText, onEditWidth, onDeleteEffect, onUndo, onRedo,
                )
            } else AnimatedContent(
                targetState = tool,
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(110)) },
                label = "subToolbar",
            ) { activeTool ->
                when (activeTool) {
                    EditorTool.Brush, EditorTool.RedactRect, EditorTool.Arrow, EditorTool.Text -> {
                        ColorAndHistoryRow(
                            activeColorArgb = activeColorArgb,
                            canUndo = canUndo,
                            canRedo = canRedo,
                            onSelectColor = onSelectColor,
                            onUndo = onUndo,
                            onRedo = onRedo,
                        )
                    }


                    EditorTool.Mosaic -> {
                        MosaicSubRow(
                            mode = mosaicMode,
                            widthRatio = mosaicWidthRatio,
                            canUndo = canUndo,
                            canRedo = canRedo,
                            onSelectMode = onSelectMosaicMode,
                            onWidthChange = onMosaicWidthChange,
                            onUndo = onUndo,
                            onRedo = onRedo,
                        )
                    }

                    EditorTool.Crop -> {
                        CropSubRow(
                            aspectRatio = cropAspectRatio,
                            canReset = canResetCrop,
                            onRotate90 = onRotate90,
                            onSelectAspectRatio = onSelectCropAspectRatio,
                            onReset = onResetCrop,
                        )
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag("image-editor-tool-row")
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(start = 10.dp, end = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            ) {
                toolButtons()
            }

        }
    }
}

@Composable
private fun ColorAndHistoryRow(
    activeColorArgb: Int,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectColor: (Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ColorSwatches(activeColorArgb, onSelectColor, Modifier.weight(1f).horizontalScroll(rememberScrollState()))

        UndoRedoPair(canUndo, canRedo, onUndo, onRedo)
    }
}

@Composable
private fun SelectedEffectRow(
    effect: EditOp,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectColor: (Int) -> Unit,
    onEditText: (EditOp.Text) -> Unit,
    onEditWidth: (EditOp, Float) -> Unit,
    onDelete: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    vertical: Boolean = false,
) {
    val color = when (effect) {
        is EditOp.Arrow -> effect.colorArgb
        is EditOp.BrushStroke -> effect.colorArgb
        is EditOp.RedactRect -> effect.colorArgb
        is EditOp.Text -> effect.colorArgb
        else -> null
    }
    val currentWidth = when (effect) {
        is EditOp.Arrow -> effect.widthRatio
        is EditOp.BrushStroke -> effect.widthRatio
        is EditOp.MosaicOp.Stroke -> effect.widthRatio
        else -> null
    }
    val controls: @Composable (Modifier) -> Unit = { propertiesModifier ->
        ToolbarItems(
            vertical,
            modifier = propertiesModifier,
            spacing = 8.dp,
        ) {
            when (effect) {
                is EditOp.Text -> SegmentChip(
                    stringResource(R.string.image_editor_edit_text), false,
                    modifier = Modifier.testTag("image-editor-edit-text"),
                ) { onEditText(effect) }
                else -> Unit
            }
            if (currentWidth != null) {
                val widths = if (effect is EditOp.MosaicOp.Stroke) listOf(.024f, .055f, .095f) else listOf(.009f, .018f, .036f)
                val active = widths.indices.minBy { abs(widths[it] - currentWidth) }
                ThicknessChoices(active, vertical) { onEditWidth(effect, widths[it]) }
            }
            if (color != null) ColorSwatches(color, onSelectColor, vertical = vertical)
        }
        UndoRedoPair(canUndo, canRedo, onUndo, onRedo, vertical)
        val deleteLabel = stringResource(R.string.image_editor_delete_effect)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .testTag("image-editor-delete-effect")
                .semantics { contentDescription = deleteLabel }
                .clickable(onClick = onDelete),
            contentAlignment = Alignment.Center,
        ) {
            EditorVectorIcon(EditorIconType.Trash, tint = Color(0xFFFF7A85), size = 21.dp)
        }
    }
    if (vertical) {
        ToolbarItems(true, spacing = 10.dp) { controls(Modifier) }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            controls(Modifier.weight(1f).horizontalScroll(rememberScrollState()))
        }
    }
}

@Composable
private fun ToolbarItems(
    vertical: Boolean,
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    if (vertical) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing)) { content() }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (spacing == 0.dp) Arrangement.SpaceBetween else Arrangement.spacedBy(spacing)) {
            content()
        }
    }
}

@Composable
private fun ThicknessChoices(active: Int, vertical: Boolean = false, onSelect: (Int) -> Unit) {
    val labels = listOf(R.string.image_editor_width_thin, R.string.image_editor_width_medium, R.string.image_editor_width_thick)
    ToolbarItems(
        vertical,
        Modifier.clip(RoundedCornerShape(999.dp)).background(Color(0xFF16161A)),
    ) {
        labels.forEachIndexed { index, label ->
            val description = stringResource(label)
            val isActive = index == active
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 44.dp)
                    .testTag("image-editor-width-$index")
                    .semantics {
                        contentDescription = description
                        selected = isActive
                    }
                    .clickable { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape)
                        .background(if (isActive) ActiveChipBg else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(width = 17.dp, height = (2 + index * 2).dp)
                            .clip(CircleShape)
                            .background(if (isActive) ActiveBlueTint else Color.White),
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorSwatches(
    activeColorArgb: Int,
    onSelectColor: (Int) -> Unit,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
) {
    val names = listOf(
        R.string.image_editor_color_red, R.string.image_editor_color_yellow, R.string.image_editor_color_green,
        R.string.image_editor_color_blue, R.string.image_editor_color_purple, R.string.image_editor_color_black,
        R.string.image_editor_color_white,
    )
    ToolbarItems(
        vertical = vertical,
        modifier = modifier,
        spacing = 7.dp,
    ) {
        for ((index, color) in EditorPaletteArgb.withIndex()) {
            val isActive = color == activeColorArgb
            val name = stringResource(names[index])
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .border(if (isActive) 2.dp else .5.dp, if (isActive) Color.White else Color(0x33FFFFFF), CircleShape)
                    .padding(if (isActive) 3.dp else 1.dp)
                    .clip(CircleShape)
                    .background(Color(color))
                    .testTag("image-editor-color-$index")
                    .semantics { contentDescription = name; selected = isActive }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelectColor(color) },
                    ),
            )
        }
    }
}

@Composable
private fun MosaicSubRow(
    mode: MosaicMode,
    widthRatio: Float,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectMode: (MosaicMode) -> Unit,
    onWidthChange: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    vertical: Boolean = false,
) {
    val controls: @Composable (Modifier) -> Unit = { sliderModifier ->
        val eraserActive = mode == MosaicMode.Eraser
        val eraserLabel = stringResource(R.string.image_editor_eraser)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (eraserActive) ActiveChipBg else Color.Transparent)
                .clickable { onSelectMode(if (eraserActive) MosaicMode.Brush else MosaicMode.Eraser) }
                .semantics { contentDescription = eraserLabel; selected = eraserActive },
        ) {
            EditorVectorIcon(
                icon = EditorIconType.Eraser,
                tint = if (eraserActive) ActiveBlueTint else Color(0xFFD8D8DE),
                size = 18.dp,
            )
        }

        ToolbarItems(
            vertical,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF16161A))
                .padding(3.dp),
        ) {
            SegmentChip(stringResource(R.string.image_editor_mosaic_brush), mode == MosaicMode.Brush) { onSelectMode(MosaicMode.Brush) }
            SegmentChip(stringResource(R.string.image_editor_mosaic_rect), mode == MosaicMode.Rect) { onSelectMode(MosaicMode.Rect) }
        }

        val minW = 0.024f
        val maxW = 0.095f
        val sliderFraction = ((widthRatio - minW) / (maxW - minW)).coerceIn(0f, 1f)
        CompactThicknessSlider(
            value = sliderFraction,
            enabled = mode != MosaicMode.Rect,
            onValueChange = { f -> onWidthChange(minW + (maxW - minW) * f) },
            modifier = sliderModifier,
            vertical = vertical,
        )

        UndoRedoPair(canUndo, canRedo, onUndo, onRedo, vertical)
    }
    if (vertical) {
        ToolbarItems(true, spacing = 10.dp) { controls(Modifier.width(28.dp).height(112.dp)) }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            controls(Modifier.weight(1f).padding(horizontal = 8.dp))
        }
    }
}

@Composable
private fun CropSubRow(
    aspectRatio: CropAspectRatio,
    canReset: Boolean,
    onRotate90: () -> Unit,
    onSelectAspectRatio: (CropAspectRatio) -> Unit,
    onReset: () -> Unit,
    vertical: Boolean = false,
) {
    val rotateLabel = stringResource(R.string.image_editor_rotate)
    val resetLabel = stringResource(R.string.image_editor_reset)
    ToolbarItems(
        vertical,
        modifier = Modifier.fillMaxWidth(),
        spacing = if (vertical) 8.dp else 0.dp,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onRotate90)
                .semantics { contentDescription = rotateLabel },
        ) {
            EditorVectorIcon(EditorIconType.RotateCw, tint = Color.White, size = 19.dp)
        }

        ToolbarItems(
            vertical,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF16161A))
                .padding(3.dp),
        ) {
            SegmentChip(stringResource(R.string.image_editor_crop_free), aspectRatio == CropAspectRatio.Free) { onSelectAspectRatio(CropAspectRatio.Free) }
            SegmentChip("1:1", aspectRatio == CropAspectRatio.Square) { onSelectAspectRatio(CropAspectRatio.Square) }
            SegmentChip("4:3", aspectRatio == CropAspectRatio.FourThree) { onSelectAspectRatio(CropAspectRatio.FourThree) }
            SegmentChip("16:9", aspectRatio == CropAspectRatio.SixteenNine) { onSelectAspectRatio(CropAspectRatio.SixteenNine) }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(enabled = canReset, onClick = onReset)
                .semantics { contentDescription = resetLabel },
        ) {
            EditorVectorIcon(
                icon = EditorIconType.Undo,
                tint = if (canReset) Color.White else Color(0x55FFFFFF),
                size = 19.dp,
            )
        }
    }
}

@Composable
private fun UndoRedoPair(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    vertical: Boolean = false,
) {
    val undoLabel = stringResource(R.string.speak_undo)
    val redoLabel = stringResource(R.string.speak_redo)
    ToolbarItems(vertical) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .testTag("image-editor-undo")
                .semantics { contentDescription = undoLabel }
                .clickable(enabled = canUndo, onClick = onUndo),
        ) {
            EditorVectorIcon(EditorIconType.Undo, tint = if (canUndo) Color.White else Color(0x4DFFFFFF), size = 21.dp)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .testTag("image-editor-redo")
                .semantics { contentDescription = redoLabel }
                .clickable(enabled = canRedo, onClick = onRedo),
        ) {
            EditorVectorIcon(EditorIconType.Redo, tint = if (canRedo) Color.White else Color(0x4DFFFFFF), size = 21.dp)
        }
    }
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ActiveChipBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = if (selected) ActiveBlueTint else Color(0xFFD0D0D6),
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun ToolTabButton(
    icon: EditorIconType,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
    val description = stringResource(when (icon) {
        EditorIconType.Brush -> R.string.image_editor_tool_brush
        EditorIconType.RedactRect -> R.string.image_editor_tool_redact
        EditorIconType.Mosaic -> R.string.image_editor_tool_mosaic
        EditorIconType.Crop -> R.string.image_editor_tool_crop
        EditorIconType.Arrow -> R.string.image_editor_tool_arrow
        EditorIconType.Text -> R.string.image_editor_tool_text
        else -> error("Unexpected editor tool")
    })
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(46.dp)
            .bringIntoViewRequester(requester)
            .semantics { contentDescription = description; this.selected = selected }
            .testTag("image-editor-tool-${icon.name.lowercase()}")
            .clickable(onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .testTag("image-editor-tool-selected-bg-${icon.name.lowercase()}")
                .clip(CircleShape)
                .background(if (selected) ActiveChipBg else Color.Transparent),
        ) {
            EditorVectorIcon(
                icon = icon,
                tint = if (selected) ActiveBlueTint else Color(0xFFE5E5EA),
                size = 21.dp,
            )
        }
    }
}

@Composable
private fun CompactThicknessSlider(
    value: Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
) {
    Canvas(
        modifier = modifier
            .then(if (vertical) Modifier else Modifier.height(28.dp))
            .alpha(if (enabled) 1f else 0.35f)
            .pointerInput(enabled, vertical) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    onValueChange((if (vertical) 1f - offset.y / size.height.coerceAtLeast(1)
                        else offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
            }
            .pointerInput(enabled, vertical) {
                if (!enabled) return@pointerInput
                detectDragGestures { change, _ ->
                    change.consume()
                    onValueChange((if (vertical) 1f - change.position.y / size.height.coerceAtLeast(1)
                        else change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
            },
    ) {
        val trackH = 4.dp.toPx()
        val thumbR = 8.dp.toPx()
        val trackLength = if (vertical) size.height else size.width
        val cy = if (vertical) size.width * 0.5f else size.height * 0.5f
        val startX = thumbR
        val endX = (trackLength - thumbR).coerceAtLeast(startX + 1f)
        val thumbX = startX + (endX - startX) * value.coerceIn(0f, 1f)
        fun point(position: Float) = if (vertical) Offset(cy, size.height - position) else Offset(position, cy)

        drawLine(
            color = Color(0x40FFFFFF),
            start = point(startX),
            end = point(endX),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = ActiveBlueTint,
            start = point(startX),
            end = point(thumbX),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )
        drawCircle(color = Color.White, radius = thumbR, center = point(thumbX))
    }
}

enum class EditorIconType {
    Close, Check, Info, Brush, RedactRect, Mosaic, Crop, Arrow, Text, Eraser, Rotate, RotateCw, Undo, Redo, Trash
}

private val RotatePath = PathParser().parsePathString("M19.95 11a8 8 0 1 0 -.5 4m.5 5v-5h-5").toPath()

@Composable
fun EditorVectorIcon(
    icon: EditorIconType,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val u = this.size.width / 24f
        val stroke = Stroke(width = 1.9f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (icon) {
            EditorIconType.Check -> {
                val path = Path().apply {
                    moveTo(5 * u, 12 * u)
                    lineTo(10 * u, 17 * u)
                    lineTo(20 * u, 7 * u)
                }
                drawPath(path, tint, style = stroke)
            }
            EditorIconType.Arrow -> {
                drawLine(tint, Offset(5 * u, 19 * u), Offset(19 * u, 5 * u), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(12 * u, 5 * u), Offset(19 * u, 5 * u), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(19 * u, 5 * u), Offset(19 * u, 12 * u), stroke.width, StrokeCap.Round)
            }
            EditorIconType.Text -> {
                val path = Path().apply {
                    moveTo(3 * u, 7 * u)
                    lineTo(3 * u, 5 * u)
                    lineTo(16 * u, 5 * u)
                    lineTo(16 * u, 7 * u)
                    moveTo(10 * u, 5 * u)
                    lineTo(10 * u, 19 * u)
                    moveTo(12 * u, 19 * u)
                    lineTo(8 * u, 19 * u)
                    moveTo(15 * u, 13 * u)
                    lineTo(15 * u, 12 * u)
                    lineTo(21 * u, 12 * u)
                    lineTo(21 * u, 13 * u)
                    moveTo(18 * u, 12 * u)
                    lineTo(18 * u, 19 * u)
                    moveTo(17 * u, 19 * u)
                    lineTo(19 * u, 19 * u)
                }
                drawPath(path, tint, style = stroke)
            }
            EditorIconType.Close -> {
                drawLine(tint, Offset(6 * u, 6 * u), Offset(18 * u, 18 * u), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(18 * u, 6 * u), Offset(6 * u, 18 * u), stroke.width, StrokeCap.Round)
            }
            EditorIconType.Info -> {
                drawCircle(tint, radius = 9 * u, style = stroke)
                drawLine(tint, Offset(12 * u, 11 * u), Offset(12 * u, 16 * u), stroke.width, StrokeCap.Round)
                drawCircle(tint, radius = 1f * u, center = Offset(12 * u, 8 * u))
            }
            EditorIconType.Brush -> {
                val p = Path().apply {
                    moveTo(4 * u, 20 * u)
                    lineTo(8.5f * u, 18.8f * u)
                    lineTo(19.2f * u, 8.1f * u)
                    lineTo(15.9f * u, 4.8f * u)
                    lineTo(5.2f * u, 15.5f * u)
                    close()
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.RedactRect -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.5f * u, 6 * u),
                    size = Size(17 * u, 12 * u),
                    cornerRadius = CornerRadius(3 * u, 3 * u),
                    style = stroke,
                )
            }
            EditorIconType.Mosaic -> {
                drawRoundRect(tint, Offset(3.5f * u, 3.5f * u), Size(17 * u, 17 * u), CornerRadius(3 * u, 3 * u), style = stroke)
                drawRect(tint, Offset(4 * u, 4 * u), Size(8 * u, 8 * u))
                drawRect(tint, Offset(12 * u, 12 * u), Size(8 * u, 8 * u))
            }
            EditorIconType.Crop -> {
                val p = Path().apply {
                    moveTo(6 * u, 3 * u); lineTo(6 * u, 18 * u); lineTo(21 * u, 18 * u)
                    moveTo(3 * u, 6 * u); lineTo(18 * u, 6 * u); lineTo(18 * u, 21 * u)
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.Eraser -> {
                val p = Path().apply {
                    moveTo(7 * u, 20 * u); lineTo(20 * u, 20 * u)
                    moveTo(5 * u, 15 * u); lineTo(14 * u, 6 * u); lineTo(19 * u, 11 * u); lineTo(12 * u, 18 * u); lineTo(7 * u, 18 * u); close()
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.Rotate -> {
                scale(u, pivot = Offset.Zero) {
                    drawPath(RotatePath, tint, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            EditorIconType.RotateCw -> {
                drawArc(tint, startAngle = -60f, sweepAngle = 290f, useCenter = false, topLeft = Offset(4.5f * u, 4.5f * u), size = Size(15 * u, 15 * u), style = stroke)
                val p = Path().apply {
                    moveTo(15.5f * u, 4.5f * u); lineTo(19.5f * u, 7 * u); lineTo(16.5f * u, 10.5f * u)
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.Undo -> {
                val p = Path().apply {
                    moveTo(9 * u, 7 * u); lineTo(4 * u, 11 * u); lineTo(9 * u, 15 * u)
                    moveTo(5 * u, 11 * u); lineTo(14.5f * u, 11 * u)
                    cubicTo(18.5f * u, 11 * u, 19.5f * u, 17 * u, 14.5f * u, 17.5f * u)
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.Redo -> {
                val p = Path().apply {
                    moveTo(15 * u, 7 * u); lineTo(20 * u, 11 * u); lineTo(15 * u, 15 * u)
                    moveTo(19 * u, 11 * u); lineTo(9.5f * u, 11 * u)
                    cubicTo(5.5f * u, 11 * u, 4.5f * u, 17 * u, 9.5f * u, 17.5f * u)
                }
                drawPath(p, tint, style = stroke)
            }
            EditorIconType.Trash -> {
                drawLine(tint, Offset(4.5f * u, 6.5f * u), Offset(19.5f * u, 6.5f * u), stroke.width, StrokeCap.Round)
                drawRoundRect(tint, Offset(6.5f * u, 6.5f * u), Size(11 * u, 13.5f * u), CornerRadius(2 * u, 2 * u), style = stroke)
                drawLine(tint, Offset(9.5f * u, 4 * u), Offset(14.5f * u, 4 * u), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(10 * u, 10.5f * u), Offset(10 * u, 16.5f * u), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(14 * u, 10.5f * u), Offset(14 * u, 16.5f * u), stroke.width, StrokeCap.Round)
            }
        }
    }
}
