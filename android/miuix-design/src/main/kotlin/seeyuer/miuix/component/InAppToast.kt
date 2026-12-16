package seeyuer.miuix.component

import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import seeyuer.miuix.design.R
import seeyuer.miuix.foundation.shape.SmoothRoundedCornerShape
import seeyuer.miuix.theme.YuePalette
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

enum class ToastTone(val durationMillis: Long?) {
    Info(3_500), Success(3_500), Warning(4_500), Danger(5_000), Loading(null),
}

enum class ToastPosition { Top, Bottom }

@Immutable
data class ToastAction(val label: String, val invoke: () -> Unit)

@Immutable
data class ToastData(
    val title: String,
    val tone: ToastTone = ToastTone.Info,
    val description: String? = null,
    val action: ToastAction? = null,
    val dedupeKey: String? = null,
    val durationMillis: Long? = tone.durationMillis,
    val id: String = UUID.randomUUID().toString(),
) {
    init {
        require(durationMillis == null || durationMillis in 1..86_400_000)
    }
}

/** Own one instance per window. Call its methods on the main thread. */
@Stable
class ToastHostState {
    internal val entries = mutableStateListOf<ToastEntry>()
    internal var expanded by mutableStateOf(false)
        private set
    internal var departure by mutableStateOf<ToastDeparture?>(null)
        private set

    /** Returns the displayed ID, including when a duplicate merges into an existing message. */
    @MainThread
    fun show(data: ToastData): String {
        val sameId = entries.indexOfFirst { it.data.id == data.id }
        if (sameId >= 0) {
            val entry = entries[sameId]
            entries[sameId] = ToastEntry(data, entry.count, entry.revision + 1)
            return data.id
        }
        if (departure?.entry?.data?.id == data.id) departure = null
        val duplicate = data.dedupeKey?.let { key -> entries.indexOfFirst { it.data.dedupeKey == key } } ?: -1
        val entry = if (duplicate < 0) ToastEntry(data) else {
            val existing = entries.removeAt(duplicate)
            ToastEntry(data.copy(id = existing.data.id), existing.count + 1, existing.revision + 1)
        }
        entries.add(0, entry)
        if (entries.size > MaxQueuedToasts) entries.removeAt(entries.lastIndex)
        return entry.data.id
    }

    /** Updates a live message in place and starts the new message's duration. */
    @MainThread
    fun update(id: String, data: ToastData): Boolean {
        val index = entries.indexOfFirst { it.data.id == id }
        if (index < 0) return false
        val entry = entries[index]
        entries[index] = ToastEntry(data.copy(id = id), entry.count, entry.revision + 1)
        return true
    }

    @MainThread
    fun dismiss(id: String) {
        remove(id)
    }

    @MainThread
    fun clear() {
        entries.firstOrNull()?.let { departure = ToastDeparture(it) }
        entries.clear()
        expanded = false
    }

    internal fun remove(id: String, drag: Float = 0f, flyOut: Boolean = false) {
        val index = entries.indexOfFirst { it.data.id == id }
        if (index < 0) return
        val entry = entries.removeAt(index)
        if (!expanded && index == 0) departure = ToastDeparture(entry, drag, flyOut)
        if (entries.isEmpty()) expanded = false
    }

    internal fun expand(value: Boolean) {
        expanded = value && entries.isNotEmpty()
    }

    internal fun finishExit(finished: ToastDeparture) {
        if (departure === finished) departure = null
    }

    private companion object {
        const val MaxQueuedToasts = 24
    }
}

@Composable
fun rememberToastHostState() = remember { ToastHostState() }

val LocalToastHostState = staticCompositionLocalOf<ToastHostState?> { null }

internal class ToastEntry(val data: ToastData, val count: Int = 1, val revision: Int = 0) {
    val clock = data.durationMillis?.let(::ToastClock)
}

internal class ToastDeparture(val entry: ToastEntry, val drag: Float = 0f, val flyOut: Boolean = false)

internal class ToastClock(durationMillis: Long) {
    private var budget = durationMillis * 1_000_000
    private var remaining = budget
    private var deadline = 0L
    var progress by mutableFloatStateOf(1f)
        private set

    fun start(now: Long, recommendedMillis: Long) {
        val recommended = recommendedMillis.coerceAtMost(Long.MAX_VALUE / 1_000_000) * 1_000_000
        if (recommended > budget) {
            remaining += recommended - budget
            budget = recommended
        }
        deadline = now + remaining.coerceAtMost(Long.MAX_VALUE - now)
        tick(now)
    }

    fun remainingMillis(now: Long): Long {
        val nanos = (deadline - now).coerceAtLeast(0L)
        return if (nanos > 0L) (nanos - 1) / 1_000_000 + 1 else 0L
    }

    fun tick(now: Long) {
        progress = ((deadline - now).coerceAtLeast(0L).toDouble() / budget).toFloat()
    }

    fun pause(now: Long) {
        remaining = (deadline - now).coerceAtLeast(0L)
        tick(now)
    }
}

/**
 * Place this above the window's content in the same layout. Insets belong in [contentPadding].
 * The collapsed host handles pointer input only over the front card. The expanded list consumes
 * outside taps to collapse. A caller can pause timers while a higher window obscures this host.
 */
@Composable
fun ToastHost(
    state: ToastHostState,
    modifier: Modifier = Modifier,
    position: ToastPosition = ToastPosition.Bottom,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    active: Boolean = true,
) {
    val front = state.entries.firstOrNull()
    val departure = state.departure
    val expanded = state.expanded
    val accessibility = LocalAccessibilityManager.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var held by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf<String?>(null) }
    val clock = front?.clock
    val running = clock != null && !expanded && active && windowFocused && held != front.data.id &&
        focused != front.data.id
    LaunchedEffect(front, running, accessibility) {
        if (!running || front == null || clock == null) return@LaunchedEffect
        val data = front.data
        val millis = checkNotNull(data.durationMillis)
        val recommended = accessibility?.calculateRecommendedTimeoutMillis(
            millis, containsIcons = true, containsText = true, containsControls = true,
        ) ?: millis
        if (recommended == Long.MAX_VALUE) return@LaunchedEffect
        clock.start(SystemClock.elapsedRealtimeNanos(), recommended)
        val ring = launch {
            while (true) withInfiniteAnimationFrameNanos { clock.tick(SystemClock.elapsedRealtimeNanos()) }
        }
        try {
            var wait = clock.remainingMillis(SystemClock.elapsedRealtimeNanos())
            while (wait > 0L) {
                delay(wait)
                wait = clock.remainingMillis(SystemClock.elapsedRealtimeNanos())
            }
            if (state.entries.firstOrNull() === front && !state.expanded && held != data.id && focused != data.id) {
                state.dismiss(data.id)
            }
        } finally {
            ring.cancel()
            clock.pause(SystemClock.elapsedRealtimeNanos())
        }
    }
    if (front == null && departure == null) return

    val bottom = position == ToastPosition.Bottom
    val dock = if (bottom) Alignment.BottomCenter else Alignment.TopCenter
    val edge = if (bottom) Alignment.Bottom else Alignment.Top
    Box(Modifier.fillMaxSize().then(modifier)) {
        if (expanded) {
            val collapse = stringResource(R.string.miuix_toast_collapse)
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .25f))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = collapse) {
                    state.expand(false)
                })
        }
        BoxWithConstraints(Modifier.matchParentSize().padding(contentPadding).padding(horizontal = 14.dp)) {
            if (!expanded) {
                CollapsedToasts(
                    state, Modifier.align(dock), bottom,
                    onHold = { id, pressed ->
                        if (pressed) held = id else if (held == id) held = null
                    },
                    onFocus = { id, hasFocus ->
                        if (hasFocus) focused = id else if (focused == id) focused = null
                    },
                )
            }
            AnimatedVisibility(
                expanded, Modifier.align(dock),
                enter = fadeIn(tween(160)) + expandVertically(expandFrom = edge),
                exit = fadeOut(tween(120)) + shrinkVertically(shrinkTowards = edge),
            ) {
                ExpandedToasts(state, bottom, Modifier.heightIn(max = maxHeight * .80f))
            }
        }
    }
}

private val ToastShape = SmoothRoundedCornerShape(16.dp)
private val ToastWidth = 440.dp
private val ToastSpring = spring<Float>(dampingRatio = .78f, stiffness = 420f)
private val ToastCardShadow = Shadow(radius = 2.5.dp, color = YuePalette.Neutral1000.copy(alpha = .18f))
private val ToastShadowOutsets = LayerOutsets(8.dp)

private fun Modifier.toastShadow(background: Color): Modifier =
    if (background.luminance() < .5f) this else dropShadow(ToastShape, ToastCardShadow)

private fun Modifier.toastLayer(transform: GraphicsLayerScope.() -> Unit): Modifier = graphicsLayer {
    // Fading uses an offscreen layer. Include the shadow outside the card's measured bounds.
    outsets = ToastShadowOutsets
    transform()
}

@Composable
private fun CollapsedToasts(
    state: ToastHostState,
    modifier: Modifier,
    bottom: Boolean,
    onHold: (String, Boolean) -> Unit,
    onFocus: (String, Boolean) -> Unit,
) {
    val entries = state.entries
    val front = entries.firstOrNull()
    val direction = if (bottom) 1f else -1f
    val drag = remember(front?.data?.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val threshold = with(density) { 52.dp.toPx() }
    val peek = with(density) { 7.dp.toPx() }
    val dock = if (bottom) Alignment.BottomCenter else Alignment.TopCenter
    Box(modifier.widthIn(max = ToastWidth).fillMaxWidth().padding(
        top = if (bottom) 16.dp else 0.dp,
        bottom = if (bottom) 0.dp else 16.dp,
    ), contentAlignment = dock) {
        val scheme = MiuixTheme.colorScheme
        for (index in minOf(2, entries.lastIndex) downTo 1) {
            key(entries[index].data.id) {
                Box(Modifier.matchParentSize().toastLayer {
                    val pull = (drag.value * direction / threshold).coerceIn(-1f, 1f)
                    val spread = if (pull < 0) -3.2f * pull else -.6f * pull
                    translationY = -direction * index * peek * (1f + spread)
                    scaleX = 1f - index * .06f + abs(pull) * .035f
                    scaleY = scaleX
                    alpha = 1f - index * .1f
                }.toastShadow(scheme.background).background(scheme.surfaceContainer, ToastShape)
                    .border(1.dp, scheme.dividerLine, ToastShape))
            }
        }
        if (front != null) key(front.data.id) {
            val intro = remember { Animatable(0f) }
            LaunchedEffect(Unit) { intro.animateTo(1f, ToastSpring) }
            val pulse = remember { Animatable(1f) }
            LaunchedEffect(front.revision) {
                if (front.revision > 0) {
                    pulse.snapTo(.97f)
                    pulse.animateTo(1f, spring(dampingRatio = .62f, stiffness = 520f))
                }
            }
            ToastCard(
                front,
                Modifier.toastLayer {
                    translationY = drag.value + (1f - intro.value) * direction * 20.dp.toPx()
                    scaleX = (.94f + .06f * intro.value) * pulse.value
                    scaleY = scaleX
                    alpha = (intro.value * (1f - (drag.value * direction / (threshold * 2)).coerceIn(0f, .65f)))
                        .coerceIn(0f, 1f)
                }.trackToastPress { onHold(front.data.id, it) }
                    .onFocusChanged { onFocus(front.data.id, it.hasFocus) }.focusGroup()
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState {
                            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                drag.snapTo((drag.value + it).coerceIn(-threshold * 2, threshold * 2))
                            }
                        },
                        onDragStopped = { velocity ->
                            val travel = drag.value * direction
                            val momentum = velocity * direction
                            when {
                                travel >= threshold || (travel > threshold / 3 && momentum > threshold * 8) ->
                                    state.remove(front.data.id, drag.value, flyOut = true)
                                entries.size > 1 && (travel <= -threshold ||
                                    (travel < -threshold / 3 && momentum < -threshold * 8)) -> state.expand(true)
                                else -> drag.animateTo(0f, ToastSpring)
                            }
                        },
                    ),
                onDismiss = { state.dismiss(front.data.id) },
                onAction = { performToastAction(state, front) },
                onExpand = if (entries.size > 1) ({ state.expand(true) }) else null,
                extra = entries.lastIndex,
                progress = front.clock?.let { { it.progress } },
            )
        }
        state.departure?.let { exit ->
            key(exit) {
                val animation = remember { Animatable(0f) }
                LaunchedEffect(exit) {
                    animation.animateTo(1f, tween(195))
                    state.finishExit(exit)
                }
                ToastCard(
                    exit.entry,
                    Modifier.zIndex(1f).toastLayer {
                        val fraction = animation.value
                        translationY = exit.drag + direction * fraction * (if (exit.flyOut) 112.dp else 14.dp).toPx()
                        scaleX = 1f - .06f * fraction
                        scaleY = scaleX
                        alpha = (1f - fraction) * if (exit.flyOut) .6f else 1f
                    }.semantics { hideFromAccessibility() },
                    onDismiss = null,
                )
            }
        }
    }
}

@Composable
private fun ExpandedToasts(state: ToastHostState, bottom: Boolean, modifier: Modifier) {
    val scheme = MiuixTheme.colorScheme
    val entries = state.entries.toList()
    Column(modifier.widthIn(max = ToastWidth).fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(ToastShape).background(scheme.surfaceContainer)
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ToastTextButton(stringResource(R.string.miuix_toast_collapse)) { state.expand(false) }
            ToastTextButton(stringResource(R.string.miuix_toast_clear), onClick = state::clear)
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            reverseLayout = bottom,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(entries, key = { it.data.id }) { entry ->
                ExpandedToast(entry, state, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun ExpandedToast(entry: ToastEntry, state: ToastHostState, modifier: Modifier) {
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 68.dp.toPx() }
    ToastCard(
        entry,
        modifier.toastLayer {
            translationX = drag.value
            alpha = (1f - abs(drag.value) / (threshold * 4)).coerceIn(0f, 1f)
        }.draggable(
            orientation = Orientation.Horizontal,
            state = rememberDraggableState {
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    drag.snapTo(drag.value + it)
                }
            },
            onDragStopped = { velocity ->
                val offset = drag.value
                if (abs(offset) >= threshold || (abs(offset) > threshold / 3 && offset * velocity > 0 &&
                        abs(velocity) > threshold * 8)
                ) {
                    val sign = if (offset < 0) -1 else 1
                    drag.animateTo(sign * maxOf(abs(offset), threshold * 4), tween(175))
                    state.dismiss(entry.data.id)
                } else drag.animateTo(0f, ToastSpring)
            },
        ),
        onDismiss = { state.dismiss(entry.data.id) },
        onAction = { performToastAction(state, entry) },
    )
}

private fun performToastAction(state: ToastHostState, entry: ToastEntry) {
    val action = entry.data.action ?: return
    state.dismiss(entry.data.id)
    action.invoke()
}

@Composable
private fun Modifier.trackToastPress(onChange: (Boolean) -> Unit): Modifier {
    val change by rememberUpdatedState(onChange)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            change(true)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                change(false)
            }
        }
    }
}

@Composable
private fun ToastCard(
    entry: ToastEntry,
    modifier: Modifier,
    onDismiss: (() -> Unit)?,
    onAction: (() -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
    extra: Int = 0,
    progress: (() -> Float)? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val tone = entry.data.tone
    val background = when (tone) {
        ToastTone.Info -> scheme.primary.copy(alpha = .13f)
        ToastTone.Success -> if (dark) YuePalette.SuccessContainerDark else YuePalette.SuccessContainerLight
        ToastTone.Warning -> if (dark) YuePalette.WarningContainerDark else YuePalette.WarningContainerLight
        ToastTone.Danger -> scheme.errorContainer
        ToastTone.Loading -> scheme.surfaceContainerHigh
    }
    val accent = when (tone) {
        ToastTone.Info -> scheme.primary
        ToastTone.Success -> if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight
        ToastTone.Warning -> if (dark) YuePalette.WarningDark else YuePalette.WarningLight
        ToastTone.Danger -> scheme.error
        ToastTone.Loading -> scheme.onSurfaceSecondary
    }
    Row(
        modifier.fillMaxWidth().toastShadow(scheme.background).clip(ToastShape)
            .background(scheme.surfaceContainer).border(1.dp, scheme.dividerLine, ToastShape)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).background(background, SmoothRoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            if (tone == ToastTone.Loading) CircularProgressIndicator(
                size = 16.dp, strokeWidth = 2.dp,
                colors = ProgressIndicatorDefaults.progressIndicatorColors(
                    foregroundColor = accent, backgroundColor = Color.Transparent,
                ),
            )
            else ToastGlyph(tone, accent, Modifier.size(17.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            AnimatedContent(
                entry,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                transitionSpec = {
                    (fadeIn(tween(140)) togetherWith fadeOut(tween(90))).using(SizeTransform(clip = true))
                },
                label = "toast-message",
            ) { message ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val data = message.data
                    val title = if (message.count > 1) {
                        data.title + " " + stringResource(R.string.miuix_toast_repeat_count, message.count)
                    } else data.title
                    Text(title, color = scheme.onSurface, style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.SemiBold)
                    data.description?.let {
                        Text(it, color = scheme.onSurfaceSecondary, style = MiuixTheme.textStyles.footnote2)
                    }
                }
            }
            if (entry.data.action != null && onAction != null) {
                ToastTextButton(entry.data.action.label, onClick = onAction)
            }
        }
        if (onExpand != null) {
            val label = pluralStringResource(R.plurals.miuix_toast_expand, extra, extra)
            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = label }.clickable(role = Role.Button, onClick = onExpand),
                contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.miuix_toast_stack_count, extra),
                    Modifier.background(scheme.surfaceContainerHigh, CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
                    color = scheme.onSurfaceSecondary, style = MiuixTheme.textStyles.footnote2)
            }
        }
        ToastCloseButton(accent, progress, onDismiss)
    }
}

@Composable
private fun ToastTextButton(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = MiuixTheme.colorScheme.primary, style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ToastCloseButton(accent: Color, progress: (() -> Float)?, onDismiss: (() -> Unit)?) {
    val scheme = MiuixTheme.colorScheme
    val close = stringResource(R.string.miuix_toast_close)
    Box(
        Modifier.size(48.dp).then(if (onDismiss != null) Modifier
            .semantics { contentDescription = close }.clickable(role = Role.Button, onClick = onDismiss) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(26.dp)) {
            if (progress != null) {
                val line = 1.5.dp.toPx()
                drawCircle(scheme.dividerLine, radius = (size.minDimension - line) / 2, style = Stroke(line))
                val remaining = progress()
                if (remaining > 0f) {
                    drawArc(accent, -90f, 360f * remaining, false, topLeft = Offset(line / 2, line / 2),
                        size = size.copy(width = size.width - line, height = size.height - line),
                        style = Stroke(line, cap = StrokeCap.Round))
                }
            }
            val side = 3.5.dp.toPx()
            drawLine(scheme.onSurfaceSecondary, center + Offset(-side, -side), center + Offset(side, side),
                1.5.dp.toPx(), StrokeCap.Round)
            drawLine(scheme.onSurfaceSecondary, center + Offset(side, -side), center + Offset(-side, side),
                1.5.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun ToastGlyph(tone: ToastTone, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val line = 1.7.dp.toPx()
        val radius = (size.minDimension - line) / 2
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun stroke(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, point(x1, y1), point(x2, y2), line, StrokeCap.Round)
        }
        if (tone == ToastTone.Warning) {
            stroke(.5f, .08f, .94f, .87f)
            stroke(.94f, .87f, .06f, .87f)
            stroke(.06f, .87f, .5f, .08f)
        } else drawCircle(color, radius = radius, style = Stroke(line))
        when (tone) {
            ToastTone.Success -> {
                stroke(.27f, .51f, .43f, .66f)
                stroke(.43f, .66f, .73f, .36f)
            }
            ToastTone.Info -> {
                drawCircle(color, radius = line / 2, center = point(.5f, .3f))
                stroke(.5f, .46f, .5f, .7f)
            }
            else -> {
                stroke(.5f, .35f, .5f, .55f)
                drawCircle(color, radius = line / 2, center = point(.5f, .72f))
            }
        }
    }
}
