package seeyuer.miuix.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import seeyuer.miuix.foundation.shape.SmoothCapsuleShape
import seeyuer.miuix.foundation.shape.capsuleOutline
import seeyuer.miuix.theme.YuePalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val SegmentIndicatorShadow = Shadow(radius = 2.5.dp, color = YuePalette.Neutral1000.copy(alpha = .18f))
private val SegmentInset = 4.dp

private fun indicatorWidth(innerWidth: Float, count: Int) =
    (innerWidth.coerceAtLeast(0f) / count).roundToInt()

private class SegmentCapsuleOutline(
    val base: SmoothCapsuleShape,
    val count: Int,
    val track: Boolean,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val inset = with(density) { SegmentInset.roundToPx().toFloat() }
        // Derive the same single-cell size as the layout, including its integer pixel rounding.
        val cell = if (track) {
            Size(indicatorWidth(size.width - 2f * inset, count).toFloat(), (size.height - 2f * inset).coerceAtLeast(0f))
        } else {
            size
        }
        val shoulder = base.resolveShoulder(cell, density, inset)
        return capsuleOutline(size, shoulder, if (track) 0f else inset)
    }
}

@Composable
fun <T> SegmentedControl(
    first: T,
    second: T,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (T) -> ImageVector? = { null },
    selectorModifier: Modifier = Modifier,
    indicatorModifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val options = listOf(first, second)
    Column(modifier.fillMaxWidth()) {
        SegmentSelector(options, selected, onSelect, label, selectorModifier, enabled, icon, indicatorModifier)
        SegmentedPageContent(options, selected, Modifier.weight(1f), content)
    }
}

@Composable
fun <T> SegmentedPageContent(
    options: List<T>,
    selected: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    AnimatedContent(
        targetState = selected,
        modifier = modifier.fillMaxWidth().clipToBounds(),
        transitionSpec = {
            val forward = options.indexOf(targetState) > options.indexOf(initialState)
            slideBetweenPages(fromRight = forward != rtl)
        },
    ) { visible ->
        val page = Modifier.fillMaxSize()
        val pageModifier = if (visible == selected) page else page
            .semantics { hideFromAccessibility() }
            .focusProperties { canFocus = false }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Box(pageModifier) {
            content(visible)
        }
    }
}

@Composable
fun <T> SegmentSelector(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (T) -> ImageVector? = { null },
    indicatorModifier: Modifier = Modifier,
    optionModifier: (T) -> Modifier = { Modifier },
    shape: Shape = CircleShape,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val selectedIndex = options.indexOf(selected)
    require(selectedIndex >= 0) { "The selected segment must be present in the options" }
    val selectedPosition = selectedIndex.toFloat()
    val indicatorPosition = remember { Animatable(selectedPosition) }
    LaunchedEffect(selectedPosition) {
        indicatorPosition.animateTo(selectedPosition, tween(durationMillis = 200, easing = LinearEasing))
    }
    val selectedInk = if (dark) lerp(colors.primary, colors.onSurface, .18f) else colors.primary
    val inactiveInk = if (dark) colors.onSurfaceSecondary else YuePalette.Neutral700
    val trackShape = remember(shape, options.size) {
        if (shape is SmoothCapsuleShape) SegmentCapsuleOutline(shape, options.size, track = true) else shape
    }
    val indicatorShape = remember(shape, options.size) {
        if (shape is SmoothCapsuleShape) SegmentCapsuleOutline(shape, options.size, track = false) else shape
    }
    // Draw a centered shadow so the indicator looks the same at any position on screen.
    val indicatorShadow = if (dark) Modifier else Modifier.dropShadow(indicatorShape, SegmentIndicatorShadow)
    Box(
        modifier.fillMaxWidth().selectableGroup()
            .background(if (dark) YuePalette.Neutral800 else YuePalette.Neutral300, trackShape)
            .padding(SegmentInset),
    ) {
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier.layout { measurable, constraints ->
                    val trackWidth = constraints.maxWidth
                    val segmentWidth = trackWidth.toFloat() / options.size
                    val indicator = measurable.measure(Constraints.fixed(indicatorWidth(trackWidth.toFloat(), options.size), constraints.maxHeight))
                    layout(trackWidth, indicator.height) {
                        val position = indicatorPosition.value
                        val maxOffset = trackWidth - indicator.width
                        val offset = if (shape is SmoothCapsuleShape && options.size > 1) {
                            (maxOffset * (position / options.lastIndex)).roundToInt()
                        } else {
                            (segmentWidth * position).roundToInt().coerceAtMost(maxOffset)
                        }
                        indicator.placeRelativeWithLayer(offset, 0)
                    }
                }
                    .then(indicatorModifier)
                    .then(indicatorShadow)
                    .background(if (dark) colors.background else colors.surface, indicatorShape),
            )
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            for ((index, option) in options.withIndex()) {
                Row(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(
                            selected = option == selected,
                            enabled = enabled,
                            role = Role.Tab,
                            interactionSource = null,
                            indication = null,
                            onClick = { onSelect(option) },
                        )
                        .then(optionModifier(option))
                        .heightIn(min = 44.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val ink = if (enabled) {
                        val distance = abs(index - indicatorPosition.value)
                        lerp(inactiveInk, selectedInk, (1f - distance).coerceAtLeast(0f))
                    } else {
                        colors.onSurfaceSecondary
                    }
                    icon(option)?.let { Icon(it, null, Modifier.size(17.dp), tint = ink) }
                    Text(label(option), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ink,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}
