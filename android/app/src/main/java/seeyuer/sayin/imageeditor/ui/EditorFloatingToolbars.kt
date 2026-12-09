package seeyuer.sayin.imageeditor.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.imageeditor.model.CropAspectRatio
import seeyuer.sayin.imageeditor.model.EditorTool
import seeyuer.sayin.imageeditor.model.MosaicMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import top.yukonga.miuix.kmp.basic.Icon
import kotlinx.coroutines.delay

val EditorPaletteArgb = intArrayOf(
    0xFFEF4444.toInt(),
    0xFFFACC15.toInt(),
    0xFF22C55E.toInt(),
    0xFF0EA5E9.toInt(),
    0xFF818CF8.toInt(),
    0xFF121212.toInt(),
    0xFFFFFFFF.toInt(),
)

private val PaletteLabels = intArrayOf(
    R.string.image_editor_red, R.string.image_editor_yellow, R.string.image_editor_green,
    R.string.image_editor_blue, R.string.image_editor_purple, R.string.image_editor_black, R.string.image_editor_white,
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
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(fadeAlpha),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(42.dp)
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
                .align(Alignment.CenterEnd)
                .padding(start = 52.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 9.dp),
        ) {
            BasicText(
                text = hintText,
                style = TextStyle(
                    color = Color(0xFFF2F2F7),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}

@Composable
fun EditorBottomToolbars(
    tool: EditorTool,
    activeColorArgb: Int,
    mosaicMode: MosaicMode,
    mosaicWidthRatio: Float,
    cropAspectRatio: CropAspectRatio,
    canUndo: Boolean,
    canRedo: Boolean,
    canResetCrop: Boolean,
    isFinishing: Boolean,
    fadeAlpha: Float,
    onSelectTool: (EditorTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectMosaicMode: (MosaicMode) -> Unit,
    onMosaicWidthChange: (Float) -> Unit,
    onRotate90: () -> Unit,
    onSelectCropAspectRatio: (CropAspectRatio) -> Unit,
    onResetCrop: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .alpha(fadeAlpha),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = tool,
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(110)) },
                label = "subToolbar",
            ) { activeTool ->
                when (activeTool) {
                    EditorTool.Brush, EditorTool.RedactRect -> {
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
                .height(62.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(CapsuleBg)
                .border(0.5.dp, CapsuleStroke, RoundedCornerShape(999.dp))
                .padding(start = 10.dp, end = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolTabButton(EditorIconType.Brush, tool == EditorTool.Brush) { onSelectTool(EditorTool.Brush) }
                ToolTabButton(EditorIconType.RedactRect, tool == EditorTool.RedactRect) { onSelectTool(EditorTool.RedactRect) }
                ToolTabButton(EditorIconType.Mosaic, tool == EditorTool.Mosaic) { onSelectTool(EditorTool.Mosaic) }
                ToolTabButton(EditorIconType.Crop, tool == EditorTool.Crop) { onSelectTool(EditorTool.Crop) }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(46.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isFinishing) BrandBlue.copy(alpha = 0.65f) else BrandBlue)
                    .clickable(enabled = !isFinishing, onClick = onDone)
                    .testTag("image-editor-done")
                    .padding(horizontal = 24.dp),
            ) {
                BasicText(
                    text = stringResource(if (isFinishing) R.string.image_editor_saving else R.string.image_editor_done),
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            for ((index, colorArgb) in EditorPaletteArgb.withIndex()) {
                val selected = colorArgb == activeColorArgb
                val name = stringResource(PaletteLabels[index])
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .then(
                            if (selected) Modifier.border(2.dp, Color.White, CircleShape)
                            else Modifier.border(0.5.dp, Color(0x33FFFFFF), CircleShape),
                        )
                        .padding(if (selected) 3.dp else 1.dp)
                        .clip(CircleShape)
                        .background(Color(colorArgb))
                        .semantics { contentDescription = name; this.selected = selected }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelectColor(colorArgb) },
                        ),
                ) {}
            }
        }

        UndoRedoPair(canUndo, canRedo, onUndo, onRedo)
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
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val eraserActive = mode == MosaicMode.Eraser
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (eraserActive) ActiveChipBg else Color.Transparent)
                .clickable { onSelectMode(if (eraserActive) MosaicMode.Brush else MosaicMode.Eraser) },
        ) {
            EditorVectorIcon(
                icon = EditorIconType.Eraser,
                tint = if (eraserActive) ActiveBlueTint else Color(0xFFD8D8DE),
                size = 18.dp,
            )
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF16161A))
                .padding(3.dp),
        ) {
            SegmentChip(stringResource(R.string.image_editor_brush), mode == MosaicMode.Brush) { onSelectMode(MosaicMode.Brush) }
            SegmentChip(stringResource(R.string.image_editor_rect), mode == MosaicMode.Rect) { onSelectMode(MosaicMode.Rect) }
        }

        val minW = 0.024f
        val maxW = 0.095f
        val sliderFraction = ((widthRatio - minW) / (maxW - minW)).coerceIn(0f, 1f)
        CompactThicknessSlider(
            value = sliderFraction,
            enabled = mode != MosaicMode.Rect,
            onValueChange = { f -> onWidthChange(minW + (maxW - minW) * f) },
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )

        UndoRedoPair(canUndo, canRedo, onUndo, onRedo)
    }
}

@Composable
private fun CropSubRow(
    aspectRatio: CropAspectRatio,
    canReset: Boolean,
    onRotate90: () -> Unit,
    onSelectAspectRatio: (CropAspectRatio) -> Unit,
    onReset: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onRotate90),
        ) {
            EditorVectorIcon(EditorIconType.RotateCw, tint = Color.White, size = 19.dp)
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF16161A))
                .padding(3.dp),
        ) {
            SegmentChip(stringResource(R.string.image_editor_free), aspectRatio == CropAspectRatio.Free) { onSelectAspectRatio(CropAspectRatio.Free) }
            SegmentChip("1:1", aspectRatio == CropAspectRatio.Square) { onSelectAspectRatio(CropAspectRatio.Square) }
            SegmentChip("4:3", aspectRatio == CropAspectRatio.FourThree) { onSelectAspectRatio(CropAspectRatio.FourThree) }
            SegmentChip("16:9", aspectRatio == CropAspectRatio.SixteenNine) { onSelectAspectRatio(CropAspectRatio.SixteenNine) }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(enabled = canReset, onClick = onReset),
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
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = canUndo, onClick = onUndo),
        ) {
            EditorVectorIcon(EditorIconType.Undo, tint = if (canUndo) Color.White else Color(0x4DFFFFFF), size = 18.dp)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = canRedo, onClick = onRedo),
        ) {
            EditorVectorIcon(EditorIconType.Redo, tint = if (canRedo) Color.White else Color(0x4DFFFFFF), size = 18.dp)
        }
    }
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ActiveChipBg else Color.Transparent)
            .semantics { this.selected = selected }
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
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(if (selected) ActiveChipBg else Color.Transparent)
            .semantics { this.selected = selected }
            .clickable(onClick = onClick),
    ) {
        EditorVectorIcon(
            icon = icon,
            tint = if (selected) ActiveBlueTint else Color(0xFFE5E5EA),
            size = 21.dp,
        )
    }
}

@Composable
private fun CompactThicknessSlider(
    value: Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .height(28.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    onValueChange((offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onValueChange((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
            },
    ) {
        val trackH = 4.dp.toPx()
        val thumbR = 8.dp.toPx()
        val cy = size.height * 0.5f
        val startX = thumbR
        val endX = (size.width - thumbR).coerceAtLeast(startX + 1f)
        val thumbX = startX + (endX - startX) * value.coerceIn(0f, 1f)

        drawLine(
            color = Color(0x40FFFFFF),
            start = Offset(startX, cy),
            end = Offset(endX, cy),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = ActiveBlueTint,
            start = Offset(startX, cy),
            end = Offset(thumbX, cy),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )
        drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, cy))
    }
}

internal enum class EditorIconType(val label: Int) {
    Close(R.string.image_close),
    Brush(R.string.image_editor_brush),
    RedactRect(R.string.image_editor_redact),
    Mosaic(R.string.image_editor_mosaic),
    Crop(R.string.image_editor_crop),
    Eraser(R.string.image_editor_eraser),
    RotateCw(R.string.image_editor_rotate),
    Undo(R.string.image_editor_undo),
    Redo(R.string.image_editor_redo),
    Trash(R.string.image_editor_delete_cover),
}

@Composable
internal fun EditorVectorIcon(
    icon: EditorIconType,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val vector = when (icon) {
        EditorIconType.Close -> VoiceLinkIcon.Close
        EditorIconType.Brush -> VoiceLinkIcon.Brush
        EditorIconType.RedactRect -> VoiceLinkIcon.Rectangle
        EditorIconType.Mosaic -> VoiceLinkIcon.LayoutGrid
        EditorIconType.Crop -> VoiceLinkIcon.Crop
        EditorIconType.Eraser -> VoiceLinkIcon.Eraser
        EditorIconType.RotateCw -> VoiceLinkIcon.RotateClockwise
        EditorIconType.Undo -> VoiceLinkIcon.Undo
        EditorIconType.Redo -> VoiceLinkIcon.Redo
        EditorIconType.Trash -> VoiceLinkIcon.Clear
    }
    Icon(vector.vector, stringResource(icon.label), modifier.size(size), tint)
}
