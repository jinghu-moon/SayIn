package seeyuer.sayin.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import seeyuer.sayin.R
import seeyuer.miuix.component.SegmentedControl
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.quick.QuickWindowHorizontalMargin
import seeyuer.sayin.ui.DRAFT_TOOL_SIDE_CHOICE_MAX
import seeyuer.sayin.ui.DraftCardCornerRadius
import seeyuer.sayin.ui.DraftCardEndInset
import seeyuer.sayin.ui.DraftCardMargin
import seeyuer.sayin.ui.DraftCardMaxWidth
import seeyuer.sayin.ui.DraftCardStartInset
import seeyuer.sayin.ui.DraftHeaderEntry
import seeyuer.sayin.ui.DraftHeaderItem
import seeyuer.sayin.ui.DraftHeaderSettings
import seeyuer.sayin.ui.DraftLineBreakAlgorithm
import seeyuer.sayin.ui.DraftTextAlignment
import seeyuer.sayin.ui.DraftTextAppearance
import seeyuer.sayin.ui.DraftTextSettings
import seeyuer.sayin.ui.DraftTool
import seeyuer.sayin.ui.DraftToolEntry
import seeyuer.sayin.ui.DraftToolSide
import seeyuer.sayin.ui.DraftToolSurface
import seeyuer.sayin.ui.DraftToolWidth
import seeyuer.sayin.ui.DraftTools
import seeyuer.sayin.ui.SpeakSendMode
import seeyuer.sayin.ui.draftTextStyle
import seeyuer.sayin.ui.moveDraftTool
import seeyuer.sayin.ui.moveHeaderEntry
import seeyuer.sayin.ui.rememberDraftTextFormatting
import seeyuer.sayin.ui.toggleDraftTool
import seeyuer.sayin.ui.toggleHeaderItem
import seeyuer.miuix.component.slideBetweenPages
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableGridItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class DraftSettingsPreviewData(
    val name: String,
    val icon: ImageBitmap?,
    val sendMode: SpeakSendMode,
    val showPolicy: Boolean,
)

@Composable
internal fun DraftSettingsPage(modifier: Modifier, preview: DraftSettingsPreviewData? = null) {
    var surface by rememberSaveable { mutableStateOf(DraftToolSurface.Page) }
    var tab by rememberSaveable { mutableStateOf(DraftSettingsTab.Layout) }
    val homeList = rememberLazyGridState()
    val quickList = rememberLazyGridState()
    SegmentedControl(
        first = DraftToolSurface.Page,
        second = DraftToolSurface.Quick,
        selected = surface,
        onSelect = { surface = it },
        label = { option ->
            stringResource(
                if (option == DraftToolSurface.Page) R.string.settings_surface_page
                else R.string.settings_surface_quick,
            )
        },
        modifier = modifier,
        selectorModifier = Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp)
            .testTag("settings-draft-surface"),
    ) { visibleSurface ->
        val quick = visibleSurface == DraftToolSurface.Quick
        val list = if (quick) quickList else homeList
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val minimumCellWidth = 72.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = ((maxWidth - 32.dp) / (minimumCellWidth + 8.dp)).toInt().coerceIn(1, 4)
            val surfaceWidth = (maxWidth - if (quick) QuickWindowHorizontalMargin * 2 else 0.dp)
                .coerceIn(0.dp, DraftCardMaxWidth)
            DraftSettingsContent(
                visibleSurface, tab, { tab = it }, list,
                columns, surfaceWidth, maxHeight, preview,
            )
        }
    }
}

@Composable
private fun DraftSettingsContent(
    surface: DraftToolSurface,
    tab: DraftSettingsTab,
    onTabSelected: (DraftSettingsTab) -> Unit,
    list: LazyGridState,
    columns: Int,
    surfaceWidth: Dp,
    availableHeight: Dp,
    preview: DraftSettingsPreviewData?,
) {
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val settings by DraftTextAppearance.settingsFor(surface).collectAsStateWithLifecycle()
    var scale by remember(settings.scale) { mutableFloatStateOf(settings.scale) }
    var lineSpacing by remember(settings.lineSpacing) { mutableFloatStateOf(settings.lineSpacing) }
    var paragraphSpacing by remember(settings.paragraphSpacing) { mutableIntStateOf(settings.paragraphSpacing) }
    val currentTextStyle = settings.copy(scale = scale, lineSpacing = lineSpacing, paragraphSpacing = paragraphSpacing)
    val defaultTextStyle = remember { DraftTextSettings() }
    val entries by DraftTools.entriesFor(surface).collectAsStateWithLifecycle()
    var toolPreview by remember(surface) { mutableStateOf<List<DraftToolEntry>?>(null) }
    val side by DraftTools.sideFor(surface).collectAsStateWithLifecycle()
    val header by DraftTools.headerFor(surface).collectAsStateWithLifecycle()
    val alignmentLabels = DraftTextAlignment.entries.map { alignment ->
        stringResource(
            when (alignment) {
                DraftTextAlignment.Left -> R.string.settings_draft_align_left
                DraftTextAlignment.Center -> R.string.settings_draft_align_center
                DraftTextAlignment.Right -> R.string.settings_draft_align_right
                DraftTextAlignment.Justify -> R.string.settings_draft_align_justify
            },
        )
    }
    fun resetText() {
        scale = defaultTextStyle.scale
        lineSpacing = defaultTextStyle.lineSpacing
        paragraphSpacing = defaultTextStyle.paragraphSpacing
        DraftTextAppearance.reset(context, surface)
    }
    Column(Modifier.fillMaxSize()) {
        DraftSettingsPreview(
            tab = tab,
            surface = surface,
            settings = currentTextStyle,
            header = header,
            entries = if (tab == DraftSettingsTab.Toolbar) toolPreview ?: entries else entries,
            availableHeight = availableHeight,
            preview = preview,
            modifier = Modifier.align(Alignment.CenterHorizontally).width(surfaceWidth),
        )
        DraftSettingsTabRow(tab, onTabSelected)
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                slideBetweenPages(fromRight = forward != rtl)
            },
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
        ) { targetTab ->
        if (targetTab == DraftSettingsTab.Layout) LazyVerticalGrid(
            // Two spans per card allow an incomplete row to start half a card inward.
            columns = GridCells.Fixed(columns * 2),
            state = list,
            modifier = Modifier.fillMaxSize().testTag("draft-settings-grid"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            draftSection(DraftSection.TextHeading) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DraftHeading(R.string.settings_draft_text, Modifier.weight(1f))
                    DraftSectionReset("settings-draft-text-reset", currentTextStyle != defaultTextStyle, ::resetText)
                }
            }
            draftSection(DraftSection.TextOptions) {
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    SliderPreference(
                        value = scale,
                        onValueChange = { scale = DraftTextAppearance.normalize(it) },
                        onValueChangeFinished = { DraftTextAppearance.setScale(context, surface, scale) },
                        modifier = Modifier.testTag("settings-draft-text-slider"),
                        title = stringResource(R.string.settings_draft_text_size),
                        valueText = stringResource(R.string.settings_draft_text_value, DraftTextAppearance.label(scale)),
                        valueRange = DraftTextAppearance.MIN..DraftTextAppearance.MAX,
                        steps = DraftTextAppearance.STEPS,
                        showKeyPoints = true,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SliderPreference(
                        value = lineSpacing,
                        onValueChange = { lineSpacing = DraftTextAppearance.normalizeLineSpacing(it) },
                        onValueChangeFinished = { DraftTextAppearance.setLineSpacing(context, surface, lineSpacing) },
                        modifier = Modifier.testTag("settings-draft-line-spacing-slider"),
                        title = stringResource(R.string.settings_draft_line_spacing),
                        valueText = stringResource(
                            R.string.settings_draft_text_value,
                            DraftTextAppearance.label(lineSpacing),
                        ),
                        valueRange = DraftTextAppearance.LINE_SPACING_MIN..DraftTextAppearance.LINE_SPACING_MAX,
                        steps = DraftTextAppearance.LINE_SPACING_STEPS,
                        showKeyPoints = true,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SliderPreference(
                        value = paragraphSpacing.toFloat(),
                        onValueChange = { paragraphSpacing = DraftTextAppearance.normalizeParagraphSpacing(it) },
                        onValueChangeFinished = {
                            DraftTextAppearance.setParagraphSpacing(context, surface, paragraphSpacing)
                        },
                        modifier = Modifier.testTag("settings-draft-paragraph-spacing-slider"),
                        title = stringResource(R.string.settings_draft_paragraph_spacing),
                        valueText = stringResource(R.string.settings_draft_paragraph_spacing_value, paragraphSpacing),
                        valueRange = DraftTextAppearance.PARAGRAPH_SPACING_MIN.toFloat()..
                            DraftTextAppearance.PARAGRAPH_SPACING_MAX.toFloat(),
                        steps = DraftTextAppearance.PARAGRAPH_SPACING_STEPS,
                        showKeyPoints = true,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    WindowDropdownPreference(
                        title = stringResource(R.string.settings_draft_text_alignment),
                        items = alignmentLabels,
                        selectedIndex = settings.alignment.ordinal,
                        onSelectedIndexChange = { index ->
                            DraftTextAppearance.setAlignment(context, surface, DraftTextAlignment.entries[index])
                        },
                        modifier = Modifier.testTag("settings-draft-text-alignment"),
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    WindowDropdownPreference(
                        title = stringResource(R.string.settings_draft_line_break),
                        items = listOf(
                            stringResource(R.string.settings_draft_line_break_default),
                            stringResource(R.string.settings_draft_line_break_high_quality),
                            stringResource(R.string.settings_draft_line_break_knuth_plass),
                        ),
                        selectedIndex = settings.lineBreakAlgorithm.ordinal,
                        onSelectedIndexChange = { index ->
                            DraftTextAppearance.setLineBreakAlgorithm(context, surface, DraftLineBreakAlgorithm.entries[index])
                        },
                        modifier = Modifier.testTag("settings-draft-line-break"),
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SwitchPreference(
                        title = stringResource(R.string.settings_draft_mixed_script_spacing),
                        checked = settings.mixedScriptSpacing,
                        onCheckedChange = { DraftTextAppearance.setMixedScriptSpacing(context, surface, it) },
                        modifier = Modifier.testTag("settings-draft-mixed-script-spacing"),
                    )
                }
            }
        } else DraftToolbarSettings(surface, entries, header, side, Modifier.fillMaxSize()) { toolPreview = it }
        }
    }
}

/**
 * The editable card itself: header toggles, tools (tap to hide, long-press to reorder), the hidden
 * tray and the transient feedback line. Text styling stays below; this card is shared by both
 * surfaces so it always shows the current one.
 */
private enum class DraftSettingsTab(val labelRes: Int, val icon: SayInIcon) {
    Layout(R.string.settings_draft_tab_layout, SayInIcon.LetterCase),
    Toolbar(R.string.settings_draft_tab_toolbar, SayInIcon.LayoutGrid),
}

/** Second-level tabs; the preview below only renders the part this tab configures. */
@Composable
private fun DraftSettingsTabRow(selected: DraftSettingsTab, onSelect: (DraftSettingsTab) -> Unit) {
    val colors = MiuixTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp)
            .selectableGroup().testTag("settings-draft-tabs"),
    ) {
        val spacing = 8.dp
        val tabWidth = (maxWidth - spacing) / 2
        val targetOffset = if (selected == DraftSettingsTab.Layout) 0.dp else tabWidth + spacing
        val offset by animateDpAsState(targetOffset, animationSpec = tween(260))
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                DraftSettingsTab.entries.forEach { tab ->
                    val active = tab == selected
                    val color by animateColorAsState(
                        targetValue = if (active) colors.primary else colors.onSurfaceSecondary,
                        animationSpec = tween(200),
                    )
                    Column(
                        Modifier.weight(1f).height(48.dp)
                            .selectable(
                                selected = active,
                                role = Role.Tab,
                                interactionSource = null,
                                indication = null,
                                onClick = { onSelect(tab) },
                            )
                            .testTag(
                                if (tab == DraftSettingsTab.Layout) "settings-draft-tab-layout"
                                else "settings-draft-tab-toolbar",
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                tab.icon.vector,
                                null,
                                Modifier.size(17.dp),
                                tint = color,
                            )
                            Text(
                                stringResource(tab.labelRes),
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = color,
                            )
                        }
                    }
                }
            }
            Box(
                Modifier.offset(x = offset).width(tabWidth).height(2.dp)
                    .background(colors.primary, RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun DraftSettingsPreview(
    tab: DraftSettingsTab,
    surface: DraftToolSurface,
    settings: DraftTextSettings,
    header: DraftHeaderSettings,
    entries: List<DraftToolEntry>,
    availableHeight: Dp,
    preview: DraftSettingsPreviewData?,
    modifier: Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val ink = colors.onSurfaceSecondary
    val compact = availableHeight < 440.dp
    val iconHeight = if (compact) 32.dp else DraftToolWidth
    val visibleEntries = entries.filter { it.visible }

    Column(modifier.padding(top = 6.dp, bottom = 2.dp)
        .testTag("draft-settings-preview")) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {            Text(
                stringResource(
                    if (tab == DraftSettingsTab.Layout) R.string.settings_draft_text_preview
                    else R.string.settings_draft_card,
                ),
                Modifier.weight(1f).padding(start = 4.dp),
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink,
            )
        }
        Card(
            Modifier.fillMaxWidth().padding(horizontal = DraftCardMargin)
                .animateContentSize(animationSpec = tween(240)),
            cornerRadius = DraftCardCornerRadius,
            insideMargin = PaddingValues(0.dp),
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(
                    start = DraftCardStartInset, end = DraftCardEndInset,
                    top = if (compact) 4.dp else 10.dp, bottom = 6.dp,
                ),
            ) {
                val availableWidth = maxWidth
                val widthPx = constraints.maxWidth
                val capacity = (availableWidth / DraftToolWidth).toInt().coerceAtLeast(1)
                val lines = if (visibleEntries.isEmpty()) 0
                    else (visibleEntries.size + capacity - 1) / capacity
                val perLine = if (lines <= 0) 1
                    else ((visibleEntries.size + lines - 1) / lines).coerceAtLeast(1)
                val rowCount = if (visibleEntries.isEmpty()) 0
                    else (visibleEntries.size + perLine - 1) / perLine
                val gridHeight = if (rowCount == 0) 0.dp
                    else iconHeight * rowCount + 4.dp * (rowCount - 1)
                val headerHeight = maxOf(iconHeight, 40.dp)
                val textBlockHeight = 56.dp
                val previewHeight = headerHeight + textBlockHeight + gridHeight
                val layoutTopHeight = 36.dp
                val layoutBottomHeight = 40.dp
                val layoutTextHeight = (previewHeight - layoutTopHeight - layoutBottomHeight).coerceAtLeast(0.dp)
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        val forward = targetState.ordinal > initialState.ordinal
                        slideBetweenPages(fromRight = forward != rtl)
                            .using(SizeTransform(clip = false, sizeAnimationSpec = { _, _ -> tween(240) }))
                    },
                    modifier = Modifier.fillMaxWidth().clipToBounds(),
                ) { currentTab ->
                Column(Modifier.fillMaxWidth().height(previewHeight)) {
                    if (currentTab == DraftSettingsTab.Toolbar) {
                    val visibleHeader = header.visibleEntries
                    val lastAppInfoIndex = visibleHeader.indexOfLast {
                        it.item == DraftHeaderItem.AppIcon || it.item == DraftHeaderItem.AppName
                    }
                    val appIconVisible = visibleHeader.any { it.item == DraftHeaderItem.AppIcon } &&
                        (preview == null || preview.icon != null)
                    val appNameVisible = visibleHeader.any { it.item == DraftHeaderItem.AppName }
                    val showPolicy = preview == null || preview.showPolicy
                    val nameText = preview?.name ?: stringResource(R.string.settings_draft_preview_target)
                    val pillMode = preview?.sendMode ?: SpeakSendMode.Manual
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val nameWidth = with(density) {
                        measurer.measure(
                            nameText,
                            MiuixTheme.textStyles.main.copy(fontSize = 12.sp),
                        ).size.width.toDp()
                    }.coerceAtMost(160.dp)
                    val pillWidth = with(density) {
                        measurer.measure(
                            stringResource(
                                if (pillMode == SpeakSendMode.Automatic) R.string.speak_policy_auto_short
                                else R.string.speak_policy_manual_short,
                            ),
                            MiuixTheme.textStyles.main.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                        ).size.width.toDp()
                    } + 14.dp
                    val appIconWidth = if (appIconVisible) 24.dp else 0.dp
                    val nameItemWidth = if (appNameVisible) {
                        nameWidth + if (showPolicy) 6.dp + pillWidth else 0.dp
                    } else 0.dp
                    val actionWidth = 48.dp * visibleHeader.count {
                        it.item == DraftHeaderItem.Undo || it.item == DraftHeaderItem.Redo
                    }
                    val gap = (availableWidth - appIconWidth - nameItemWidth - actionWidth)
                        .coerceAtLeast(0.dp)
                    val headerItem: @Composable RowScope.(DraftHeaderEntry) -> Unit = { entry ->
                        when (entry.item) {
                            DraftHeaderItem.AppIcon -> {
                                if (preview == null) {
                                    Icon(
                                        SayInIcon.AppIcon.vector, null,
                                        Modifier.size(18.dp).testTag("draft-preview-app-icon"), tint = ink,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                } else if (preview.icon != null) {
                                    Image(
                                        preview.icon, null,
                                        Modifier.size(18.dp).testTag("draft-preview-app-icon"),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                            }
                            DraftHeaderItem.AppName -> {
                                Text(
                                    nameText,
                                    Modifier.widthIn(max = 160.dp).testTag("draft-preview-app-name"),
                                    fontSize = 12.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (preview == null || preview.showPolicy) {
                                    Spacer(Modifier.width(6.dp))
                                    DraftPreviewPolicyChip(pillMode)
                                }
                            }
                            DraftHeaderItem.Undo -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    SayInIcon.Undo.vector, stringResource(R.string.speak_undo),
                                    Modifier.size(21.dp).testTag("draft-preview-undo"), tint = ink,
                                )
                            }
                            DraftHeaderItem.Redo -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    SayInIcon.Redo.vector, stringResource(R.string.speak_redo),
                                    Modifier.size(21.dp).testTag("draft-preview-redo"), tint = ink,
                                )
                            }
                        }
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().height(iconHeight),
                        userScrollEnabled = false,
                    ) {
                        if (lastAppInfoIndex < 0) {
                            if (gap > 0.dp) item(key = "header-gap") {
                                Spacer(Modifier.width(gap).animateItem())
                            }
                            items(visibleHeader, key = { it.item.id }) { entry ->
                                Row(
                                    Modifier.animateItem().height(iconHeight),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) { headerItem(entry) }
                            }
                        } else {
                            items(visibleHeader.take(lastAppInfoIndex + 1), key = { it.item.id }) { entry ->
                                Row(
                                    Modifier.animateItem().height(iconHeight),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) { headerItem(entry) }
                            }
                            if (gap > 0.dp) item(key = "header-gap") {
                                Spacer(Modifier.width(gap).animateItem())
                            }
                            items(visibleHeader.drop(lastAppInfoIndex + 1), key = { it.item.id }) { entry ->
                                Row(
                                    Modifier.animateItem().height(iconHeight),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) { headerItem(entry) }
                            }
                        }
                    }
                    }
                    if (currentTab == DraftSettingsTab.Layout) {
                    DraftPreviewStrip(
                        label = stringResource(R.string.settings_draft_header),
                        height = layoutTopHeight,
                        tag = "draft-preview-top-strip",
                    )
                    val sample = stringResource(R.string.settings_draft_text_sample)
                    val style = draftTextStyle(surface == DraftToolSurface.Quick, settings)
                    val formatting = rememberDraftTextFormatting(settings, style, widthPx)
                    val previewText = remember(sample, formatting) {
                        formatting.filter(AnnotatedString(sample)).text
                    }
                    Box(
                        Modifier.fillMaxWidth().height(layoutTextHeight)
                            .padding(vertical = if (compact) 2.dp else 6.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(previewText, Modifier.fillMaxWidth().testTag("draft-text-preview"), style = style)
                    }
                    DraftPreviewStrip(
                        label = stringResource(R.string.settings_draft_bottom_bar),
                        height = layoutBottomHeight,
                        tag = "draft-preview-bottom-strip",
                    )
                    }
                    if (currentTab == DraftSettingsTab.Toolbar) {
                    DraftPreviewStrip(
                        label = stringResource(R.string.settings_draft_text_area),
                        height = textBlockHeight,
                        tag = "draft-preview-text-area",
                    )
                    if (visibleEntries.isNotEmpty()) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(perLine),
                            userScrollEnabled = false,
                            modifier = Modifier.fillMaxWidth().height(gridHeight).testTag("draft-preview-tools"),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            itemsIndexed(visibleEntries, key = { _, entry -> entry.tool.id }) { _, entry ->
                                Box(
                                    Modifier.fillMaxWidth().height(iconHeight).animateItem()
                                        .testTag("draft-preview-tool-${entry.tool.id}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        entry.tool.icon(surface).vector,
                                        stringResource(entry.tool.labelRes),
                                        Modifier.size(21.dp),
                                        tint = ink,
                                    )
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}
}

@Composable
private fun DraftSideChoice(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        label,
        Modifier.padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = .12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(tag),
        fontSize = 12.sp,
        color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceSecondary,
    )
}

@Composable
private fun DraftPreviewStrip(
    label: String,
    height: Dp,
    tag: String,
) {
    val ink = MiuixTheme.colorScheme.onSurfaceSecondary
    Box(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = .35f))
            .drawBehind {
                drawRoundRect(
                    color = ink.copy(alpha = .32f),
                    size = size,
                    cornerRadius = CornerRadius(12.dp.toPx()),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                    ),
                )
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 11.5.sp, color = ink.copy(alpha = .9f), maxLines = 1)
    }
}

private val DraftHeaderItem.labelRes: Int
    get() = when (this) {
        DraftHeaderItem.AppIcon -> R.string.settings_draft_app_logo
        DraftHeaderItem.AppName -> R.string.settings_draft_app_name
        DraftHeaderItem.Undo -> R.string.settings_draft_undo_button
        DraftHeaderItem.Redo -> R.string.settings_draft_redo_button
    }

private val DraftHeaderItem.icon: SayInIcon
    get() = when (this) {
        DraftHeaderItem.AppIcon -> SayInIcon.AppIcon
        DraftHeaderItem.AppName -> SayInIcon.Tag
        DraftHeaderItem.Undo -> SayInIcon.Undo
        DraftHeaderItem.Redo -> SayInIcon.Redo
    }

@Composable
private fun DraftPreviewPolicyChip(mode: SpeakSendMode = SpeakSendMode.Manual) {
    val color = MiuixTheme.colorScheme
    val automatic = mode == SpeakSendMode.Automatic
    val background = if (automatic) color.primary.copy(alpha = .11f) else color.surfaceContainerHigh
    val foreground = if (automatic) color.primary else color.onSurfaceSecondary
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(background)
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .testTag("draft-preview-policy"),
    ) {
        Text(
            stringResource(if (automatic) R.string.speak_policy_auto_short else R.string.speak_policy_manual_short),
            fontSize = 10.sp, fontWeight = FontWeight.Medium, color = foreground,
        )
    }
}

@Composable
private fun DraftSectionReset(tag: String, enabled: Boolean, onClick: () -> Unit) {
    val ink = MiuixTheme.colorScheme.onSurfaceSecondary.let { if (enabled) it else it.copy(alpha = .38f) }
    var turns by remember { mutableIntStateOf(0) }
    val rotation by animateFloatAsState(
        targetValue = turns * 360f,
        animationSpec = tween(420),
    )
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(enabled = enabled) {
            turns += 1
            onClick()
        }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            SayInIcon.Retry.vector,
            stringResource(R.string.settings_draft_reset_layout),
            Modifier.size(19.dp).rotate(rotation),
            tint = ink,
        )
    }
}

@Composable
private fun DraftToolbarSettings(
    surface: DraftToolSurface,
    entries: List<DraftToolEntry>,
    header: DraftHeaderSettings,
    side: DraftToolSide,
    modifier: Modifier,
    onToolPreview: (List<DraftToolEntry>?) -> Unit,
) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val secondary = colors.onSurfaceSecondary
    val haptics = LocalHapticFeedback.current
    val hintPrefs = remember { context.getSharedPreferences("presentation", 0) }
    val showHint = remember { !hintPrefs.getBoolean("draft_settings_hint_seen", false) }
    LaunchedEffect(Unit) {
        if (showHint) hintPrefs.edit().putBoolean("draft_settings_hint_seen", true).apply()
    }
    val storedTools = DraftTools.entriesFor(surface)
    var drag by remember { mutableStateOf<DraftToolDrag?>(null) }
    SideEffect { onToolPreview(drag?.order) }
    DisposableEffect(Unit) { onDispose { onToolPreview(null) } }
    val shown = drag?.order ?: entries
    val visible = shown.filter { it.visible }
    val tileHeight = 82.dp
    val gap = 8.dp
    // Keep every tool label within five glyphs per line; longer names wrap instead of shrinking
    // the shared card grid or truncating at the old two-line limit.
    val toolLabelMaxWidth = with(LocalDensity.current) { (11.sp * 5f).toDp() + 2.dp }
    fun toggleTool(tool: DraftTool) {
        if (drag != null) return
        DraftTools.updateProfile(context, surface) { profile ->
            profile.copy(tools = toggleDraftTool(profile.tools, tool))
        }
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    fun moveBy(tool: DraftTool, delta: Int) {
        if (drag != null) return
        DraftTools.updateProfile(context, surface) { profile ->
            val index = profile.tools.indexOfFirst { it.tool == tool }
            val target = profile.tools.getOrNull(index + delta) ?: return@updateProfile profile
            profile.copy(tools = moveDraftTool(profile.tools, tool, target.tool))
        }
    }
    fun resetTools() {
        if (drag != null) return
        DraftTools.reset(context, surface)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val shownRows = if (shown.isEmpty()) 0 else (shown.size + 3) / 4
    val shownHeight = if (shownRows == 0) 0.dp else tileHeight * shownRows + gap * (shownRows - 1)
    val storedHeader = DraftTools.headerFor(surface)
    var headerDrag by remember { mutableStateOf<DraftHeaderDrag?>(null) }
    val headerShown = headerDrag?.order ?: header.entries
    fun toggleHeader(item: DraftHeaderItem) {
        if (headerDrag != null) return
        DraftTools.updateProfile(context, surface) { profile ->
            profile.copy(header = DraftHeaderSettings(toggleHeaderItem(profile.header.entries, item)))
        }
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    fun moveHeaderBy(item: DraftHeaderItem, delta: Int) {
        if (headerDrag != null) return
        DraftTools.updateProfile(context, surface) { profile ->
            val current = profile.header.entries
            val index = current.indexOfFirst { it.item == item }
            val target = current.getOrNull(index + delta) ?: return@updateProfile profile
            profile.copy(header = DraftHeaderSettings(moveHeaderEntry(current, item, target.item)))
        }
    }
    fun resetHeader() {
        if (headerDrag != null) return
        DraftTools.setHeader(context, surface, DraftHeaderSettings())
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val headerShownRows = if (headerShown.isEmpty()) 0 else (headerShown.size + 3) / 4
    val headerShownHeight =
        if (headerShownRows == 0) 0.dp else tileHeight * headerShownRows + gap * (headerShownRows - 1)

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .testTag("settings-draft-toolbar-content")
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_draft_header),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = secondary,
            )
            Spacer(Modifier.weight(1f))
            if (showHint) {
                Text(
                    stringResource(R.string.settings_draft_hint),
                    fontSize = 11.5.sp, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            } else {
                DraftSectionReset("settings-draft-header-reset", header != DraftHeaderSettings(), ::resetHeader)
            }
        }
        val headerGridState = rememberLazyGridState()
        val headerReorder = rememberReorderableLazyGridState(headerGridState) { from, to ->
            val current = headerDrag ?: return@rememberReorderableLazyGridState
            val source = current.order.firstOrNull { it.item.id == from.key }
                ?: return@rememberReorderableLazyGridState
            val target = current.order.firstOrNull { it.item.id == to.key }
                ?: return@rememberReorderableLazyGridState
            headerDrag = current.copy(order = moveHeaderEntry(current.order, source.item, target.item))
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            state = headerGridState,
            userScrollEnabled = false,
            modifier = Modifier.fillMaxWidth().height(headerShownHeight)
                .testTag("settings-draft-header-visible"),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            itemsIndexed(headerShown, key = { _, entry -> entry.item.id }) { index, entry ->
                val hiddenTile = !entry.visible
                ReorderableGridItem(headerReorder, key = entry.item.id) { dragging ->
                    var released by remember { mutableStateOf(false) }
                    val detector = remember {
                        DragGestureDetector { start, end, cancel, move ->
                            detectDragGesturesAfterLongPress(
                                onDragStart = { released = false; start(it) },
                                onDragEnd = { released = true; end() },
                                onDragCancel = cancel,
                                onDrag = { change, amount -> move(change, amount) },
                            )
                        }
                    }
                    val moveEarlier = stringResource(R.string.settings_draft_tool_move_earlier)
                    val moveLater = stringResource(R.string.settings_draft_tool_move_later)
                    Column(
                        Modifier.fillMaxWidth().height(tileHeight)
                            .draggableHandle(
                                onDragStarted = {
                                    val saved = storedHeader.value.entries
                                    headerDrag = DraftHeaderDrag(saved, saved)
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDragStopped = {
                                    val result = headerDrag
                                    headerDrag = null
                                    if (released && result != null && result.order != result.original) {
                                        DraftTools.updateProfile(context, surface) { profile ->
                                            if (profile.header.entries == result.original) {
                                                profile.copy(header = DraftHeaderSettings(result.order))
                                            } else profile
                                        }
                                    }
                                },
                                dragGestureDetector = detector,
                            )
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                when {
                                    dragging -> colors.primary.copy(alpha = .12f)
                                    hiddenTile -> Color.Transparent
                                    else -> colors.surface
                                },
                            )
                            .then(
                                if (hiddenTile) Modifier.drawBehind {
                                    drawRoundRect(
                                        color = secondary.copy(alpha = .38f),
                                        size = size,
                                        cornerRadius = CornerRadius(16.dp.toPx()),
                                        style = Stroke(
                                            width = 1.dp.toPx(),
                                            pathEffect = PathEffect.dashPathEffect(
                                                floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                            ),
                                        ),
                                    )
                                } else Modifier,
                            )
                            .toggleable(value = entry.visible, role = Role.Checkbox) { toggleHeader(entry.item) }
                            .semantics {
                                customActions = buildList {
                                    if (index > 0) add(
                                        CustomAccessibilityAction(moveEarlier) {
                                            moveHeaderBy(entry.item, -1); true
                                        },
                                    )
                                    if (index < headerShown.lastIndex) add(
                                        CustomAccessibilityAction(moveLater) {
                                            moveHeaderBy(entry.item, 1); true
                                        },
                                    )
                                }
                            }
                            .testTag("draft-header-tile-${entry.item.id}")
                            .padding(horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            entry.item.icon.vector, stringResource(entry.item.labelRes),
                            Modifier.size(22.dp),
                            tint = when {
                                dragging -> colors.primary
                                hiddenTile -> colors.onSurfaceSecondary.copy(alpha = .35f)
                                else -> colors.onSurfaceSecondary
                            },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(entry.item.labelRes),
                            style = MiuixTheme.textStyles.main.copy(fontSize = 11.sp, lineHeight = 13.sp),
                            color = if (hiddenTile) colors.onSurfaceSecondary.copy(alpha = .42f)
                            else colors.onSurface,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Text(
            stringResource(R.string.settings_draft_policy_note),
            Modifier.padding(horizontal = 4.dp),
            fontSize = 12.sp, color = secondary,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_draft_toolbar),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = secondary,
            )
            Spacer(Modifier.weight(1f))
            if (showHint) {
                Text(
                    stringResource(R.string.settings_draft_hint),
                    fontSize = 11.5.sp, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            } else {
                DraftSectionReset(
                    "settings-draft-tools-reset",
                    entries != DraftTools.defaultEntriesFor(surface) || side != DraftToolSide.Start,
                    ::resetTools,
                )
            }
        }
        val gridState = rememberLazyGridState()
        val reorder = rememberReorderableLazyGridState(gridState) { from, to ->
            val current = drag ?: return@rememberReorderableLazyGridState
            val source = current.order.firstOrNull { it.tool.id == from.key }
                ?: return@rememberReorderableLazyGridState
            val target = current.order.firstOrNull { it.tool.id == to.key }
                ?: return@rememberReorderableLazyGridState
            drag = current.copy(order = moveDraftTool(current.order, source.tool, target.tool))
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            state = gridState,
            userScrollEnabled = false,
            modifier = Modifier.fillMaxWidth().height(shownHeight).testTag("settings-draft-visible-tools"),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            itemsIndexed(shown, key = { _, entry -> entry.tool.id }) { index, entry ->
                val hiddenTile = !entry.visible
                ReorderableGridItem(reorder, key = entry.tool.id) { dragging ->
                    var released by remember { mutableStateOf(false) }
                    val detector = remember {
                        DragGestureDetector { start, end, cancel, move ->
                            detectDragGesturesAfterLongPress(
                                onDragStart = { released = false; start(it) },
                                onDragEnd = { released = true; end() },
                                onDragCancel = cancel,
                                onDrag = { change, amount -> move(change, amount) },
                            )
                        }
                    }
                    val moveEarlier = stringResource(R.string.settings_draft_tool_move_earlier)
                    val moveLater = stringResource(R.string.settings_draft_tool_move_later)
                    Column(
                        Modifier.fillMaxWidth().height(tileHeight)
                            .draggableHandle(
                                onDragStarted = {
                                    val saved = storedTools.value
                                    drag = DraftToolDrag(saved, saved)
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDragStopped = {
                                    val result = drag
                                    drag = null
                                    if (released && result != null && result.order != result.original) {
                                        DraftTools.updateProfile(context, surface) { profile ->
                                            if (profile.tools == result.original) profile.copy(tools = result.order) else profile
                                        }
                                    }
                                },
                                dragGestureDetector = detector,
                            )
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                when {
                                    dragging -> colors.primary.copy(alpha = .12f)
                                    hiddenTile -> Color.Transparent
                                    else -> colors.surface
                                },
                            )
                            .then(
                                if (hiddenTile) Modifier.drawBehind {
                                    drawRoundRect(
                                        color = secondary.copy(alpha = .38f),
                                        size = size,
                                        cornerRadius = CornerRadius(16.dp.toPx()),
                                        style = Stroke(
                                            width = 1.dp.toPx(),
                                            pathEffect = PathEffect.dashPathEffect(
                                                floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                            ),
                                        ),
                                    )
                                } else Modifier,
                            )
                            .toggleable(value = entry.visible, role = Role.Checkbox) { toggleTool(entry.tool) }
                            .semantics {
                                customActions = buildList {
                                    if (index > 0) add(
                                        CustomAccessibilityAction(moveEarlier) {
                                            moveBy(entry.tool, -1); true
                                        },
                                    )
                                    if (index < shown.lastIndex) add(
                                        CustomAccessibilityAction(moveLater) {
                                            moveBy(entry.tool, 1); true
                                        },
                                    )
                                }
                            }
                            .testTag("draft-tool-tile-${entry.tool.id}")
                            .padding(horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            entry.tool.icon(surface).vector, stringResource(entry.tool.labelRes),
                            Modifier.size(22.dp),
                            tint = when {
                                dragging -> colors.primary
                                hiddenTile -> colors.onSurfaceSecondary.copy(alpha = .35f)
                                else -> colors.onSurfaceSecondary
                            },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(entry.tool.toolLabelRes),
                            modifier = Modifier.widthIn(max = toolLabelMaxWidth),
                            style = MiuixTheme.textStyles.main.copy(fontSize = 11.sp, lineHeight = 13.sp),
                            color = if (hiddenTile) colors.onSurfaceSecondary.copy(alpha = .42f)
                            else colors.onSurface,
                            textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (visible.size in 1..DRAFT_TOOL_SIDE_CHOICE_MAX) {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.settings_draft_side), Modifier.weight(1f),
                        fontSize = 14.sp, color = colors.onSurface,
                    )
                    DraftSideChoice(
                        label = stringResource(R.string.settings_draft_toolbar_side_left),
                        selected = side == DraftToolSide.Start,
                        tag = "draft-side-left",
                    ) { DraftTools.setSide(context, surface, DraftToolSide.Start) }
                    DraftSideChoice(
                        label = stringResource(R.string.settings_draft_toolbar_side_right),
                        selected = side == DraftToolSide.End,
                        tag = "draft-side-right",
                    ) { DraftTools.setSide(context, surface, DraftToolSide.End) }
                }
            }
        }
    }
}

private data class DraftToolDrag(val original: List<DraftToolEntry>, val order: List<DraftToolEntry>)
private data class DraftHeaderDrag(val original: List<DraftHeaderEntry>, val order: List<DraftHeaderEntry>)

private enum class DraftSection { TextHeading, TextOptions }

private fun LazyGridScope.draftSection(section: DraftSection, content: @Composable LazyGridItemScope.() -> Unit) {
    fullWidthItem(section.name, content)
}

private fun LazyGridScope.fullWidthItem(key: String, content: @Composable LazyGridItemScope.() -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }, content = content)
}

@Composable
private fun DraftHeading(title: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(title),
        modifier.padding(start = 4.dp).semantics { heading() },
        color = MiuixTheme.colorScheme.onSurfaceSecondary,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
    )
}
