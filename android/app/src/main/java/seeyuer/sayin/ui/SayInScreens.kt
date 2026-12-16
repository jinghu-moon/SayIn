package seeyuer.sayin.ui

import seeyuer.sayin.config.configForDisplay
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import seeyuer.miuix.theme.YuePalette
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudSettings
import seeyuer.sayin.asr.CloudSettingsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import seeyuer.sayin.data.OutboxKey
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.ImageEvent
import seeyuer.sayin.data.PhraseLibrary
import seeyuer.sayin.data.ImageSelectionChange
import seeyuer.sayin.data.ReceptionScope
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.miuix.component.slideBetweenPages
import seeyuer.miuix.component.LocalToastHostState
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastHost
import seeyuer.miuix.component.ToastPosition
import seeyuer.miuix.component.ToastTone
import seeyuer.miuix.component.rememberToastHostState
import seeyuer.sayin.ui.settings.SettingsHost
import seeyuer.sayin.ui.settings.SettingsRoute
import seeyuer.sayin.ui.settings.ConfigurationRecovery
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost
import java.text.DateFormat
import java.util.Date

private enum class MobilePage(val label: Int, val icon: SayInIcon) {
    Speak(R.string.nav_speak, SayInIcon.Microphone),
    History(R.string.nav_history, SayInIcon.History),
    Connection(R.string.nav_connection, SayInIcon.Computer),
    Settings(R.string.nav_settings, SayInIcon.Settings),
}

/** Presentation has no repository ownership: changing tabs never sends or reconnects. */
@Composable
internal fun SayInContent(
    state: ClientState,
    session: SpeakSession,
    phrases: PhraseLibrary,
    onSend: () -> Unit,
    onHistoryAction: (OutboxKey, String) -> Unit,
    connectionActions: @Composable (pairedHelp: @Composable () -> Unit, replace: (() -> Unit) -> Unit) -> Unit,
    onReconnect: () -> Unit = {},
    cloudSettings: CloudSettings = viewModel(),
    quick: Boolean = false,
    onExpand: (SettingsRoute?) -> Unit = {},
    onDismiss: () -> Unit = {},
    openSettings: SettingsRoute? = null,
    entryVersion: Int = 0,
    sharedImage: android.net.Uri? = null,
    sharedText: String? = null,
    shareVersion: Int = 0,
    onSelectImage: (List<android.net.Uri>) -> Unit = {},
    onChangeImageSelection: (Long, ImageSelectionChange) -> Unit = { _, _ -> },
    onSendImage: (String, ReceptionScope?, Long) -> Unit = { _, _, _ -> },
    onCancelImage: () -> Unit = {},
    loadDraftImage: suspend (String, Int) -> android.graphics.Bitmap? = { _, _ -> null },
    loadEditorImage: suspend (Long) -> android.graphics.Bitmap? = { null },
    loadHistoryImage: suspend (OutboxKey, Int) -> android.graphics.Bitmap? = { _, _ -> null },
    onHideHistory: (List<OutboxKey>) -> Unit = {},
    onCleanupHistory: (Long) -> Unit = {},
    autoRecordVersion: Int = 0,
    connectionPage: (@Composable () -> Unit)? = null,
    onSendSelection: (() -> Unit)? = null,
    inputRepository: seeyuer.sayin.data.SayInRepository? = null,
) {
    val toasts = rememberToastHostState()
    var pageName by rememberSaveable { mutableStateOf(MobilePage.Speak.name) }
    val page = MobilePage.valueOf(pageName)
    fun goTo(target: MobilePage) {
        session.cancelAutoSend()
        pageName = target.name
    }
    var showConnection by remember { mutableStateOf(false) }
    var pendingReplacement by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showImage by rememberSaveable { mutableStateOf(false) }
    // Keep the page in the covered state until the image sheet has finished sliding out.
    var imageSheetVisible by remember { mutableStateOf(false) }
    LaunchedEffect(showImage) { if (showImage) imageSheetVisible = true }
    var settingsSubpage by remember { mutableStateOf(false) }
    var historyDetailOpen by remember { mutableStateOf(false) }
    var navigationHeight by remember { mutableIntStateOf(0) }
    var speakControlsHeight by remember { mutableStateOf(0.dp) }
    var settingsEntry by remember { mutableStateOf(SettingsRoute.Root) }
    fun openSettingsPage(route: SettingsRoute) {
        if (quick) {
            onExpand(route)
        } else {
            settingsEntry = route
            goTo(MobilePage.Settings)
        }
    }
    var openPhrases by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val configuration = context.userConfiguration
    val cloudState by cloudSettings.state.collectAsStateWithLifecycle()
    val source = session.source
    val sendMode = session.sendMode
    LaunchedEffect(page) {
        session.cancelAutoSend()
    }
    LaunchedEffect(entryVersion) {
        settingsEntry = openSettings ?: SettingsRoute.Root
        pageName = (if (openSettings != null) MobilePage.Settings else MobilePage.Speak).name
    }
    LaunchedEffect(quick) { session.cancelAutoSend() }
    var handledImageShare by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(sharedImage, shareVersion) {
        val image = sharedImage ?: return@LaunchedEffect
        if (shareVersion == handledImageShare) return@LaunchedEffect
        handledImageShare = shareVersion
        session.cancelAutoSend()
        pendingReplacement = null
        showConnection = false
        onSelectImage(listOf(image))
        showImage = true
    }
    var handledShare by rememberSaveable { mutableIntStateOf(-1) }
    var pendingShareText by remember { mutableStateOf<String?>(null) }
    val shareLocked = stringResource(R.string.share_text_locked)
    val shareLoaded = stringResource(R.string.share_text_loaded)
    LaunchedEffect(sharedText, shareVersion) {
        if (shareVersion == handledShare) return@LaunchedEffect
        val text = sharedText?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        handledShare = shareVersion
        session.cancelAutoSend()
        pendingReplacement = null
        showConnection = false
        if (showImage) onCancelImage()
        showImage = false
        pageName = MobilePage.Speak.name
        when {
            session.requestLocked || session.busy || session.draftRestoring ->
                toasts.show(ToastData(shareLocked, ToastTone.Warning, dedupeKey = "share-locked"))
            session.draft.text.isBlank() -> {
                // A share is explicit text import, not a voice final: it is not eligible for auto-send.
                session.changeDraft(TextFieldValue(text, TextRange(text.length)))
                toasts.show(ToastData(shareLoaded, ToastTone.Success, dedupeKey = "share-loaded"))
            }
            else -> pendingShareText = text
        }
    }
    SideEffect { session.updateReceiver(state) }
    val keepAwake = configuration.configForDisplay()?.core?.ui?.keepAwake ?: false
    val view = LocalView.current
    // Read the raw IME inset before the Scaffold's imePadding consumes it: the input-assist sheet
    // renders in an overlay window that receives no IME insets of its own.
    val density = LocalDensity.current
    val imeBottom = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val safeTop = if (quick) 0.dp else with(density) { WindowInsets.safeDrawing.getTop(this).toDp() }
    val navigationBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val showNavigation = !quick && !settingsSubpage
    val toastAtTop = (page == MobilePage.History && historyDetailOpen) ||
        (page == MobilePage.Settings && settingsSubpage)
    val toastObscured = showConnection || pendingReplacement != null || imageSheetVisible || pendingShareText != null
    DisposableEffect(view, keepAwake) {
        val previous = view.keepScreenOn
        view.keepScreenOn = keepAwake
        onDispose { view.keepScreenOn = previous }
    }
    CompositionLocalProvider(LocalToastHostState provides toasts) { Scaffold(
        modifier = Modifier.fillMaxSize(),
        // A constant background keeps the canvas stable while pages slide; each page paints itself.
        containerColor = MiuixTheme.colorScheme.background,
        popupHost = {
            Box {
                Box { MiuixPopupHost() }
                val bottomBar = if (showNavigation) with(density) { navigationHeight.toDp() } else navigationBottom
                val controls = if (page == MobilePage.Speak) speakControlsHeight else 0.dp
                // History details keep their own bottom actions while copy feedback is visible.
                val aboveSheet = toastAtTop && !toastObscured
                ToastHost(
                    toasts,
                    Modifier.zIndex(if (aboveSheet) 1f else -1f).testTag("sayin-toast-host"),
                    position = if (toastAtTop) ToastPosition.Top else ToastPosition.Bottom,
                    active = !toastObscured,
                    contentPadding = PaddingValues(
                        top = safeTop + 8.dp,
                        bottom = maxOf(imeBottom, navigationBottom, bottomBar) + controls + 8.dp,
                    ),
                )
            }
        },
        topBar = {
            // Same status-bar spacer on every page and while the IME is open: the bar itself lives
            // inside each page, so its height never changes and typing cannot push it away.
            Column {
                if (!quick) Spacer(Modifier.statusBarsPadding())
                ConfigurationRecovery(configuration, session)
            }
        },
        bottomBar = {
            // Keep the bar composed at the window bottom. The IME window slides over it instead of
            // the layout removing it, so the page never has to jump to make room.
            if (showNavigation) {
                val navigationLine = if (MiuixTheme.colorScheme.background == YuePalette.Neutral100) YuePalette.Neutral200 else YuePalette.Neutral850
                Row(Modifier.fillMaxWidth().onSizeChanged { navigationHeight = it.height }.background(MiuixTheme.colorScheme.background)
                    .drawBehind { drawLine(navigationLine, androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) }
                    .navigationBarsPadding().padding(top = 6.dp, bottom = 8.dp)) {
                    MobilePage.entries.forEach { item ->
                        val selected = page == item
                        Column(Modifier.weight(1f).heightIn(min = 52.dp).selectable(selected = selected, role = androidx.compose.ui.semantics.Role.Tab,
                            onClick = { if (item == MobilePage.Settings) settingsEntry = SettingsRoute.Root; goTo(item) }).testTag("nav-${item.name}"),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            val tint = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceSecondary
                            Icon(item.icon.vector, null, Modifier.size(23.dp), tint = tint)
                            Text(stringResource(item.label), fontSize = 11.sp, color = tint, maxLines = 1)
                        }
                    }
                }
            }
        },
    ) { insets ->
        val connectionScroll = rememberScrollState()
        val extraImeBottom = (imeBottom - insets.calculateBottomPadding()).coerceAtLeast(0.dp)
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
            .then(if (extraImeBottom > 0.dp) Modifier.padding(bottom = extraImeBottom) else Modifier)) {
            AnimatedContent(
                targetState = page,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    slideBetweenPages(fromRight = targetState.ordinal > initialState.ordinal)
                },
            ) { currentPage ->
                when (currentPage) {
                    MobilePage.Speak -> SpeakPage(state, session, phrases, onSend,
                        onSendSelection = onSendSelection,
                        inputRepository = inputRepository,
                        autoRecordVersion = autoRecordVersion,
                        cloudConfig = cloudState.config.takeIf { !cloudState.busy && cloudState.issue != seeyuer.sayin.asr.CloudIssue.Storage },
                        onConfigureCloud = { openSettingsPage(SettingsRoute.Cloud) },
                        onRecognitionSettings = { openSettingsPage(SettingsRoute.Recognition) },
                        onSendPolicySettings = { openSettingsPage(SettingsRoute.SendPolicy) },
                        onConfigurePolish = { openSettingsPage(SettingsRoute.Polish) },
                        onConnect = { showConnection = true },
                        connectionOpen = showConnection || pendingReplacement != null || showImage || imageSheetVisible,
                        onImage = { session.cancelAutoSend(); showImage = true },
                        quick = quick, onExpand = { onExpand(null) }, onDismiss = onDismiss,
                        onRequestAction = onHistoryAction, pageActive = currentPage == page,
                        onControlsHeight = { speakControlsHeight = it },
                        openPhrases = openPhrases, onPhrasesOpened = { openPhrases = false })
                    MobilePage.History -> Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface),
                        contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 1000.dp).fillMaxSize().testTag("page-History")) {
                            MobileHistoryPage(state, onHistoryAction, loadHistoryImage,
                                onHideHistory = onHideHistory, onCleanupHistory = onCleanupHistory,
                                onDetailVisibility = { historyDetailOpen = it })
                        }
                    }
                    MobilePage.Connection -> Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
                        PageTopBar(MobilePage.Connection)
                        if (connectionPage != null) connectionPage() else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            Column(Modifier.widthIn(max = 600.dp).fillMaxHeight().verticalScroll(connectionScroll)
                                .padding(horizontal = 20.dp, vertical = 16.dp).testTag("page-Connection"),
                                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                if (!state.paired && state.connectionPresentation == ConnectionPresentation.First) {
                                    ConnectionDetails(state, onReconnect) { connectionActions(it) { replace -> replace() } }
                                } else Panel {
                                    ConnectionDetails(state, onReconnect) { connectionActions(it) { replace -> replace() } }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                    // A new intent can reopen the same destination after navigating within Settings.
                    MobilePage.Settings -> key(entryVersion) {
                        SettingsHost(
                            session = session,
                            cloudSettings = cloudSettings,
                            cloudState = cloudState,
                            clientState = state,
                            keepAwake = keepAwake,
                            onKeepAwake = {
                                configuration.updateCore { core -> core.copy(ui = core.ui.copy(keepAwake = it)) }
                            },
                            onSubpageChange = { settingsSubpage = it },
                            initialRoute = settingsEntry,
                            onOpenDraft = { goTo(MobilePage.Speak) },
                            onOpenPhrases = { openPhrases = true; goTo(MobilePage.Speak) },
                            onOpenConnections = { goTo(MobilePage.Connection) },
                            onHistoryAction = onHistoryAction,
                            loadHistoryImage = loadHistoryImage,
                            onHideHistory = onHideHistory,
                        )
                    }
                }
            }
        }
        ImageInputSheet(showImage, state, !session.busy && !session.requestLocked,
            onDismiss = { showImage = false }, onSendImage, onCancelImage,
            onChangeSelection = onChangeImageSelection,
            loadDraftImage = loadDraftImage,
            loadEditorImage = loadEditorImage,
            onDismissFinished = { imageSheetVisible = false })
        val shownShareText = rememberLastNonNull(pendingShareText)
        OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = pendingShareText != null, onDismissRequest = { pendingShareText = null }) {
            shownShareText?.let { text -> Column(Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.share_text_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.share_text_conflict), fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary)
                Panel {
                    Text(text, maxLines = 6, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 22.sp)
                }
                Action(R.string.share_text_replace, primary = true) {
                    session.changeDraft(TextFieldValue(text, TextRange(text.length)))
                    pendingShareText = null
                }
                Action(R.string.share_text_append) {
                    val base = session.draft.text
                    val joined = if (base.endsWith("\n") || base.isBlank()) base + text else base + "\n" + text
                    session.changeDraft(TextFieldValue(joined, TextRange(joined.length)))
                    pendingShareText = null
                }
                TextButton(stringResource(R.string.assist_cancel), onClick = { pendingShareText = null },
                    modifier = Modifier.fillMaxWidth(), minHeight = 48.dp)
            }
        }
        }
        OverlayBottomSheet(
            insideMargin = AppSheetInsideMargin,
            show = showConnection,
            backgroundColor = MiuixTheme.colorScheme.background,
            onDismissRequest = { showConnection = false },
            onDismissFinished = {
                pendingReplacement?.let { replace ->
                    pendingReplacement = null
                    replace()
                    showConnection = true
                }
            },
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = 16.dp).testTag("connection-sheet")) {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.mobile_connection_title), Modifier.weight(1f),
                        fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    SheetCloseButton(
                        { showConnection = false },
                        stringResource(R.string.connection_close),
                        Modifier.testTag("close-connection"),
                    )
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    ConnectionDetails(state, onReconnect) { pairedHelp ->
                        connectionActions(pairedHelp) { replace ->
                            pendingReplacement = replace
                            showConnection = false
                        }
                    }
                }
            }
        }
    } }
}

@Composable
private fun PageTopBar(page: MobilePage) {
    SmallTopAppBar(
        title = "",
        modifier = Modifier.fillMaxWidth(),
        navigationIcon = {
            Text(stringResource(page.label), style = MiuixTheme.textStyles.title3,
                fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        navigationIconPadding = 20.dp,
        actionIconPadding = 20.dp,
        defaultWindowInsetsPadding = false,
        color = MiuixTheme.colorScheme.surface,
    )
}

@Composable
internal fun Notice(text: String, icon: SayInIcon) {
    Row(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon.vector, null, Modifier.size(18.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        Text(text, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

@Composable
internal fun Panel(
    insideMargin: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(Modifier.fillMaxWidth().border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.55f), RoundedCornerShape(20.dp)), cornerRadius = 20.dp, insideMargin = insideMargin) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun SectionTitle(title: Int, icon: SayInIcon) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon.vector, null, Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        Text(stringResource(title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Caption(text: String) {
    Text(text, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
}

@Composable
private fun EmptyState(icon: SayInIcon, title: Int, help: Int) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon.vector, null, Modifier.size(48.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        Text(stringResource(title), fontWeight = FontWeight.Medium)
        Caption(stringResource(help))
    }
}
