package seeyuer.sayin.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * A circular miuix-style selection indicator with an animated Tabler check.
 *
 * This is a presentation-only control: the caller owns click handling and accessibility
 * semantics, which lets it sit inside a clickable row or card without a nested click target.
 *
 * The stroke follows the SVG path on selection and retracts from its endpoint on deselection.
 */
@Composable
internal fun AnimatedCheckMark(
    checked: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 26.dp,
    enabled: Boolean = true,
) {
    val colors = MiuixTheme.colorScheme
    val fill by animateColorAsState(
        targetValue = when {
            checked && enabled -> colors.primary
            checked -> colors.disabledPrimary
            enabled -> colors.outline
            else -> colors.disabledSecondary.copy(alpha = 0.55f)
        },
        animationSpec = tween(160),
        label = "AnimatedCheckFill",
    )
    val checkColor by animateColorAsState(
        targetValue = if (enabled) colors.onPrimary else colors.disabledOnPrimary,
        animationSpec = tween(160),
        label = "AnimatedCheckColor",
    )
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (checked) 240 else 140,
            easing = FastOutSlowInEasing,
        ),
        label = "AnimatedCheckStroke",
    )

    Box(
        modifier = modifier.size(size).drawWithCache {
            val diameter = this.size.minDimension
            val viewport = diameter * (21f / 26f)
            val scale = viewport / 24f
            val origin = Offset(
                x = (this.size.width - viewport) / 2f,
                y = (this.size.height - viewport) / 2f,
            )
            // Tabler check SVG: M5 12l5 5l10 -10.
            val check = Path().apply {
                moveTo(origin.x + 5f * scale, origin.y + 12f * scale)
                lineTo(origin.x + 10f * scale, origin.y + 17f * scale)
                lineTo(origin.x + 20f * scale, origin.y + 7f * scale)
            }
            val measure = PathMeasure().apply { setPath(check, false) }
            val length = measure.length
            val segment = Path()
            // Match the miuix Checkbox stroke-to-diameter ratio.
            val stroke = Stroke(width = diameter * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)

            onDrawBehind {
                drawCircle(fill, radius = diameter / 2f)
                segment.reset()
                if (measure.getSegment(0f, length * progress, segment, startWithMoveTo = true)) {
                    drawPath(segment, color = checkColor, style = stroke)
                }
            }
        },
    )
}
