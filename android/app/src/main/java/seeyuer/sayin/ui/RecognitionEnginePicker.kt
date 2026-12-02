package seeyuer.sayin.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun RecognitionEngineShortcut(
    current: SpeakInputSource,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val cloud = current == SpeakInputSource.Cloud
    val scheme = MiuixTheme.colorScheme
    val label = stringResource(if (cloud) R.string.speak_source_cloud else R.string.speak_source_local_short)
    val description = stringResource(R.string.draft_tool_engine_current, label)
    val shape = RoundedCornerShape(14.dp)
    val tint = if (enabled) scheme.onSurfaceSecondary else scheme.disabledOnSurface
    Box(
        Modifier.size(48.dp).clip(shape).testTag(tag)
            .semantics { contentDescription = description }
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLongClick, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(engineIcon(current).vector, null, Modifier.size(21.dp), tint = tint)
    }
}

@Composable
internal fun RecognitionEngineBottomSheet(
    show: Boolean,
    current: SpeakInputSource,
    localModel: String?,
    cloudProvider: CloudProvider?,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onChoose: (SpeakInputSource) -> Unit,
    onSettings: () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        insideMargin = AppSheetInsideMargin,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            RecognitionEngineOptions(current, localModel, cloudProvider, onChoose, onSettings)
        }
    }
}

@Composable
private fun RecognitionEngineOptions(
    current: SpeakInputSource,
    localModel: String?,
    cloudProvider: CloudProvider?,
    onChoose: (SpeakInputSource) -> Unit,
    onSettings: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val note = if (current == SpeakInputSource.Local) {
        R.string.settings_local_private_note
    } else if (cloudProvider == null) {
        R.string.settings_cloud_need_config
    } else {
        R.string.settings_cloud_upload_note
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("engine-picker"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.draft_tool_engine), style = MiuixTheme.textStyles.title3)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EngineOption(
                SpeakInputSource.Local,
                selected = current == SpeakInputSource.Local,
                detail = localModel ?: stringResource(R.string.draft_tool_engine_model_missing),
                action = R.string.draft_tool_engine_import.takeIf { localModel == null },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onChoose(SpeakInputSource.Local) },
            )
            EngineOption(
                SpeakInputSource.Cloud,
                selected = current == SpeakInputSource.Cloud,
                detail = cloudProvider?.let { stringResource(it.titleRes()) }
                    ?: stringResource(R.string.settings_engine_cloud_missing_short),
                action = R.string.draft_tool_engine_configure.takeIf { cloudProvider == null },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onChoose(SpeakInputSource.Cloud) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon((if (current == SpeakInputSource.Local) VoiceLinkIcon.Shield else VoiceLinkIcon.Upload).vector,
                null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
            Text(stringResource(note), fontSize = 13.sp, color = scheme.onSurfaceSecondary)
        }
        TextButton(
            stringResource(R.string.draft_tool_engine_more), onSettings,
            Modifier.fillMaxWidth().testTag("engine-settings"),
            minHeight = 48.dp, colors = plainTextButtonColors(),
        )
    }
}

@Composable
private fun EngineOption(
    source: SpeakInputSource,
    selected: Boolean,
    detail: String,
    action: Int?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val corner = 14.dp
    val shape = RoundedCornerShape(corner)
    val strokeColor = when {
        selected -> scheme.primary
        action != null -> scheme.onSurfaceSecondary.copy(alpha = .55f)
        else -> scheme.outline
    }
    val outline = if (action == null) Modifier.border(1.dp, strokeColor, shape) else Modifier.drawBehind {
        val stroke = 1.dp.toPx()
        val inset = stroke / 2f
        drawRoundRect(
            color = strokeColor,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(corner.toPx() - inset),
            style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
        )
    }
    val local = source == SpeakInputSource.Local
    Card(
        modifier.clip(shape).testTag(if (local) "engine-local" else "engine-cloud")
            .selectable(selected, role = Role.Button, onClick = onClick).then(outline),
        cornerRadius = corner,
        colors = CardDefaults.defaultColors(
            color = if (selected) scheme.primary.copy(alpha = .10f) else scheme.surfaceContainerHigh,
        ),
        insideMargin = PaddingValues(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(engineIcon(source).vector, null, Modifier.size(20.dp),
                    tint = if (selected || !local) scheme.primary else scheme.onSurfaceSecondary)
                Spacer(Modifier.weight(1f))
                EngineSelectionCheck(selected, scheme.primary)
            }
            Text(stringResource(if (local) R.string.settings_engine_local else R.string.settings_engine_cloud),
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 12.sp, lineHeight = 15.sp, color = scheme.onSurfaceSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (action != null) Text(stringResource(action), fontSize = 12.sp, color = scheme.primary,
                fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun EngineSelectionCheck(selected: Boolean, color: Color) {
    val transition = updateTransition(selected)
    val progress = transition.animateFloat(
        transitionSpec = {
            if (targetState) keyframes {
                durationMillis = 300
                0f at 0 using FastOutSlowInEasing
                1.06f at 200 using FastOutSlowInEasing
                1f at 300
            } else tween(300, easing = FastOutSlowInEasing)
        },
    ) { if (it) 1f else 0f }
    val alpha = transition.animateFloat(
        transitionSpec = {
            tween(if (targetState) 10 else 150, easing = FastOutSlowInEasing)
        },
    ) { if (it) 1f else 0f }
    Box(
        Modifier.size(22.dp).drawWithCache {
            val unit = size.width / 24f
            val check = Path().apply {
                moveTo(5 * unit, 12 * unit)
                lineTo(9 * unit, 16 * unit)
                lineTo(19 * unit, 6 * unit)
            }
            val measure = PathMeasure().apply { setPath(check, forceClosed = false) }
            val visibleStroke = Path()
            val stroke = Stroke(2.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                visibleStroke.rewind()
                val drawnFraction = progress.value.coerceIn(0f, 1f)
                if (alpha.value > 0f && measure.getSegment(0f, measure.length * drawnFraction, visibleStroke)) {
                    scale(progress.value.coerceAtLeast(1f)) {
                        drawPath(visibleStroke, color, alpha = alpha.value, style = stroke)
                    }
                }
            }
        },
    )
}

private fun engineIcon(source: SpeakInputSource) =
    if (source == SpeakInputSource.Cloud) VoiceLinkIcon.Cloud else VoiceLinkIcon.CloudOff
