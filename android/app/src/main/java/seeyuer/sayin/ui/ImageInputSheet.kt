package seeyuer.sayin.ui

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.sayin.data.MAX_IMAGE_BATCH_SIZE
import seeyuer.sayin.data.ClientState
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.data.ImageIssue
import seeyuer.sayin.data.ImageSelection
import seeyuer.sayin.data.ImageSelectionItem
import seeyuer.sayin.data.ImageSelectionChange
import seeyuer.sayin.data.EditingImage
import seeyuer.sayin.data.IMAGE_PATH_COPY_METHOD
import seeyuer.sayin.data.IMAGE_FILE_METHOD
import seeyuer.sayin.data.ReceptionScope
import seeyuer.sayin.data.receiptPresentation
import seeyuer.sayin.data.receptionScope
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The sheet owns its pick and preview intents while the repository owns delivery. */
@Composable
internal fun ImageInputSheet(
    show: Boolean, state: ClientState, inputAvailable: Boolean,
    onDismiss: () -> Unit, onSend: (String, ReceptionScope?, Long) -> Unit,
    onCancel: () -> Unit,
    onChangeSelection: (Long, ImageSelectionChange) -> Unit = { _, _ -> },
    loadDraftImage: suspend (String, Int) -> Bitmap? = { _, _ -> null },
    loadEditorImage: suspend (Long) -> Bitmap? = { null },
    onDismissFinished: () -> Unit = {},
) {
    val context = LocalContext.current
    val latestShow by rememberUpdatedState(show)
    val canSelect = show && inputAvailable && state.storageHealthy &&
        state.imageBatch?.active != true && !state.imageBusy && !state.imagePreparing && state.imageSelection.editing == null
    val latestCanSelect by rememberUpdatedState(canSelect)
    val session = remember(show, state.selectedHostId) { Any() }
    val latestSession by rememberUpdatedState(session)
    var picking by remember { mutableStateOf<ImagePick?>(null) }
    val latestChange by rememberUpdatedState(onChangeSelection)
    val latestSelection by rememberUpdatedState(state.imageSelection)
    var fullscreen by remember(session) { mutableStateOf<SheetPreview?>(null) }
    val previewFrames = remember(session) { mutableStateMapOf<PreviewIdentity, PhotoFrame>() }
    fun visibleFrame(): PhotoFrame? = latestSelection.selected?.let { previewFrames[it.previewIdentity] }
    var editorEntry by remember(session) { mutableStateOf<Pair<PreviewIdentity, PhotoFrame>?>(null) }
    var retainedEditor by remember(session) { mutableStateOf<EditingImage?>(null) }
    var closing by remember(session) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGE_BATCH_SIZE)) { images ->
        val requested = picking
        picking = null
        if (requested?.session === latestSession && !closing && latestCanSelect &&
            requested.revision == latestSelection.revision && images.isNotEmpty()) {
            latestChange(requested.revision, ImageSelectionChange.Add(images))
        }
    }
    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val requested = picking
        picking = null
        if (requested?.session === latestSession && !closing && latestCanSelect &&
            requested.revision == latestSelection.revision && uri != null && requested.replaceId != null) {
            latestChange(requested.revision, ImageSelectionChange.Replace(requested.replaceId, uri))
        }
    }
    fun chooseImage(replaceId: Long? = null) {
        if (picking == null && canSelect && !closing) {
            picking = ImagePick(session, state.imageSelection.revision, replaceId)
            try {
                val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                if (replaceId != null) singlePicker.launch(request) else picker.launch(request)
            } catch (_: android.content.ActivityNotFoundException) {
                picking = null
            }
        }
    }
    val dismiss: () -> Unit = {
        if (show && !closing) {
            closing = true
            fullscreen = null
            onCancel()
            onDismiss()
        }
    }
    val stopSheet by rememberUpdatedState {
        if (show && !closing) {
            fullscreen = null
            onCancel()
        }
    }
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> stopped = false
                Lifecycle.Event.ON_STOP -> {
                    stopped = picking?.session !== latestSession
                    if (stopped) stopSheet()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!stopped) stopSheet()
        }
    }
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        show = show, onDismissRequest = dismiss,
        allowDismiss = state.imageBatch?.active != true && !state.imageBusy,
        onDismissFinished = { if (!latestShow) onDismissFinished() },
    ) {
        val sheetState = rememberSheetValue(state, show) ?: state
        val draft = sheetState.imageDraft
        val batch = sheetState.imageBatch
        val selection = sheetState.imageSelection
        val items = selection.items
        val canChangeImage = canSelect && !closing && picking == null
        val change: (ImageSelectionChange) -> Unit = { onChangeSelection(selection.revision, it) }

        BoxWithConstraints(
            Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 640.dp)
                .padding(bottom = 12.dp).testTag("image-input"),
        ) {
            val previewHeight = when {
                maxHeight < 500.dp -> 112.dp
                items.size > 1 && batch?.active != true -> 192.dp
                else -> 216.dp
            }.coerceAtMost(maxHeight)
            Column(Modifier.animateContentSize(spring(dampingRatio = .95f, stiffness = 500f), Alignment.BottomCenter),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.image_title), Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    IconButton(dismiss, Modifier.size(48.dp).testTag("image-close")) {
                        Icon(SayInIcon.Close.vector, stringResource(R.string.image_close), Modifier.size(18.dp))
                    }
                }

                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).testTag("image-sheet-content"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (items.isEmpty() && batch?.active != true) {
                        ImageSourceCards(session, show, canChangeImage, { chooseImage() }) { uri ->
                            if (latestCanSelect && !closing) change(ImageSelectionChange.Add(listOf(uri)))
                        }
                    } else if (items.isNotEmpty()) {
                        SelectedImagePreview(
                            selection = selection,
                            maxPreviewHeight = previewHeight,
                            canChange = canChangeImage,
                            onChange = { chooseImage(it) },
                            onAdd = { chooseImage() },
                            onUpdate = change,
                            onPreview = { if (show && !closing) fullscreen = it },
                            onFrame = { identity, frame ->
                                if (frame == null) previewFrames.remove(identity) else previewFrames[identity] = frame
                            },
                            showActions = batch?.active != true && !sheetState.imageBusy,
                        )
                    }
                    if (selection.undoUntil != null) {
                        ImagePreviewAction(R.string.image_undo_remove, SayInIcon.ArrowsLeftRight, canChangeImage,
                            { change(ImageSelectionChange.Undo) })
                    }

                    if (batch != null && !batch.copyingPaths && !batch.pathsCopied &&
                        (!batch.stopped || batch.savedPaths == 0) && (batch.active || batch.stopped || batch.sent == batch.total)
                    ) {
                        val progress = when {
                            batch.sent == batch.total -> stringResource(R.string.image_batch_complete, batch.total)
                            batch.stopped -> stringResource(R.string.image_batch_stopped, batch.sent + 1, batch.total)
                            else -> stringResource(R.string.image_batch_progress, batch.sent + 1, batch.total)
                        }
                        Text(
                            progress, Modifier.testTag("image-batch-progress").semantics { liveRegion = LiveRegionMode.Polite },
                            fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                    }

                    when {
                        sheetState.imagePreparing -> ImageTransferProgress(stringResource(R.string.image_preparing))
                        sheetState.imageBusy -> {
                            val bytes = draft?.image?.metadata?.bytes ?: 0
                            val fraction = if (bytes > 0) (sheetState.imageProgress.toFloat() / bytes).coerceIn(0f, 1f) else 0f
                            if (sheetState.imageSubmitted) {
                                ImageTransferProgress(stringResource(R.string.image_awaiting_receipt))
                            } else {
                                ImageTransferProgress(stringResource(R.string.image_progress, (fraction * 100).toInt()), fraction)
                            }
                        }
                        batch?.copyingPaths == true -> ImageTransferProgress(stringResource(R.string.image_batch_copying_paths))
                        else -> ImageDeliveryStatus(sheetState)
                    }
                    if (items.isNotEmpty() && !sheetState.imagePreparing && !sheetState.imageBusy && batch?.active != true) {
                        ImageReviewFooter(items.size == 1, canChangeImage, onAdd = { chooseImage() })
                    }
                }

                when {
                    batch?.active == true && !batch.copyingPaths -> ImageSheetButton(
                        stringResource(R.string.image_batch_stop), SayInIcon.Close, show, onCancel, primary = false,
                    )
                    sheetState.imageBusy && !sheetState.imageSubmitted -> ImageSheetButton(
                        stringResource(R.string.image_cancel_upload), SayInIcon.Close, show, onCancel, primary = false,
                    )
                    items.isNotEmpty() && !sheetState.imageBusy && batch?.active != true -> ImageSheetButton(
                        label = if (items.size > 1) stringResource(R.string.image_batch_send, items.size)
                            else stringResource(R.string.image_send),
                        icon = SayInIcon.Send,
                        enabled = sheetState.ready && sheetState.imageSupported && canChangeImage,
                        onClick = { onSend(items.first().sendToken, sheetState.receptionScope, selection.revision) },
                        primary = true,
                        modifier = Modifier.testTag("image-send"),
                    )
                }
            }
        }
    }
    val editor = state.imageSelection.editing
    SideEffect { if (show && !closing && editor != null) retainedEditor = editor }
    val presentedEditor = editor ?: retainedEditor
    if (show && !closing && presentedEditor != null) key(presentedEditor.id) {
        val item = state.imageSelection.selected?.takeIf {
            it.id == presentedEditor.itemId && it.version == presentedEditor.version
        }
        val identity = item?.previewIdentity
        ImageEditorDialog(
            editor = presentedEditor,
            origin = remember {
                editorEntry?.takeIf { (source, _) ->
                    source.id == presentedEditor.itemId && source.version == presentedEditor.version
                }?.second ?: visibleFrame()
            },
            returning = editor == null,
            destination = { identity?.let { previewFrames[it] } },
            expectDestination = identity != null,
            loadWorkBitmap = { loadEditorImage(presentedEditor.id) },
            onClose = { onChangeSelection(latestSelection.revision, ImageSelectionChange.CloseEditor(presentedEditor.id)) },
            onSave = { onChangeSelection(latestSelection.revision, ImageSelectionChange.SaveEdit(presentedEditor.id, it)) },
            onFinished = { retainedEditor = null; editorEntry = null },
        )
    } else if (show) when (val preview = fullscreen) {
        is SheetPreview.Draft -> {
            val available = latestSelection.items.any { it.previewIdentity == preview.identity }
            ImagePreviewDialog(preview.id, loadDraftImage, initial = preview.frame.image,
                onEdit = if (available && canSelect) ({ frame ->
                    editorEntry = preview.identity to frame
                    fullscreen = null
                    onChangeSelection(latestSelection.revision, ImageSelectionChange.Edit(preview.identity.id))
                }) else null,
                origin = preview.frame.bounds, available = available,
                returnBounds = { visibleFrame()?.bounds.takeIf { latestSelection.selected?.previewIdentity == preview.identity } },
                onDismiss = { fullscreen = null })
        }
        is SheetPreview.Source -> {
            val available = latestSelection.items.any { it.previewIdentity == preview.identity }
            val image by produceState(preview.frame.image, preview) {
                value = loadImageSourcePreview(context, preview.uri, 1600)?.bitmap ?: preview.frame.image
            }
            FullscreenImagePreview(image, onEdit = if (available && canSelect) ({ frame ->
                editorEntry = preview.identity to frame
                fullscreen = null
                onChangeSelection(latestSelection.revision, ImageSelectionChange.Edit(preview.identity.id))
            }) else null, origin = preview.frame.bounds, available = available,
                returnBounds = { visibleFrame()?.bounds.takeIf { latestSelection.selected?.previewIdentity == preview.identity } },
                onDismiss = { fullscreen = null })
        }
        null -> Unit
    }
}

private data class PreviewIdentity(val id: Long, val version: Long, val resource: String?)

private val ImageSelectionItem.previewIdentity get() = PreviewIdentity(id, version, draft?.image?.resourceId)

private data class ImagePick(val session: Any, val revision: Long, val replaceId: Long?)

private sealed interface SheetPreview {
    val identity: PreviewIdentity
    val frame: PhotoFrame

    data class Draft(override val identity: PreviewIdentity, val id: String, override val frame: PhotoFrame) : SheetPreview
    data class Source(override val identity: PreviewIdentity, val uri: Uri, override val frame: PhotoFrame) : SheetPreview
}

@Composable
private fun ImageSourceCards(
    session: Any,
    show: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
    onSelect: (Uri) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestSession by rememberUpdatedState(session)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()
    var canRead by remember(session) { mutableStateOf(hasImageReadPermission(context)) }
    var permissionRequest by remember { mutableStateOf<Any?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val owner = permissionRequest
        permissionRequest = null
        canRead = granted
        if (granted && owner === latestSession) scope.launch {
            val shot = withContext(Dispatchers.IO) { latestImage(context) }
            if (shot != null && owner === latestSession && latestEnabled) latestSelect(shot)
        }
    }
    val recent by key(session, context) {
        produceState<RecentImagePreview?>(null, show, canRead, lifecycle) {
            if (!show) return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                canRead = hasImageReadPermission(context)
                if (!canRead) {
                    value = null
                    return@repeatOnLifecycle
                }

                val updates = Channel<Unit>(Channel.CONFLATED)
                val observer = object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        updates.trySend(Unit)
                    }
                }
                val resolver = context.contentResolver
                resolver.registerContentObserver(recentImageCollection, true, observer)
                try {
                    updates.trySend(Unit)
                    for (update in updates) {
                        val uri = withContext(Dispatchers.IO) { latestImage(context) }
                        if (uri == value?.uri) continue
                        val image = uri?.let { loadImageSourcePreview(context, it, 384) }
                        value = if (uri != null && image != null) RecentImagePreview(uri, image) else null
                    }
                } finally {
                    resolver.unregisterContentObserver(observer)
                    updates.close()
                }
            }
        }
    }
    ImageSourceLayout(
        thumbnail = recent?.image?.bitmap,
        showRecent = recent != null || !canRead,
        enabled = enabled,
        onChoose = onChoose,
        onRecent = {
            val image = recent
            if (image != null) onSelect(image.uri)
            else if (permissionRequest == null) {
                permissionRequest = session
                request.launch(imageReadPermission())
            }
        },
    )
    var showInfo by remember(session) { mutableStateOf(false) }
    val scheme = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showInfo = !showInfo }.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SayInIcon.InfoCircle.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
        Text(stringResource(R.string.image_empty_hint), fontSize = 12.sp, color = scheme.onSurfaceSecondary,
            textAlign = TextAlign.Center)
    }
    if (showInfo) {
        Text(stringResource(R.string.image_normalization), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
    }
}

private data class RecentImagePreview(val uri: Uri, val image: ImageSourcePreview)

@Composable
internal fun ImageSourceLayout(
    thumbnail: ImageBitmap?,
    showRecent: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
    onRecent: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showRecent) {
            val interaction = remember { MutableInteractionSource() }
            Surface(
                onClick = onRecent, enabled = enabled,
                modifier = Modifier.weight(1f).fillMaxHeight().imagePressFeedback(interaction).testTag("image-source-recent"),
                interactionSource = interaction,
                shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh,
            ) {
                if (thumbnail == null) {
                    ImageSourceLabel(SayInIcon.History, R.string.image_use_recent, scheme.onSurface, 168.dp)
                } else {
                    Box(Modifier.defaultMinSize(minHeight = 168.dp)) {
                        ImagePreviewBackdrop(thumbnail)
                        Image(thumbnail, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
                        Row(
                            Modifier.align(Alignment.BottomStart).padding(8.dp)
                                .background(Color.Black.copy(alpha = .72f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(SayInIcon.History.vector, null, Modifier.size(14.dp), tint = Color.White)
                            Text(stringResource(R.string.image_use_recent), color = Color.White, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        val interaction = remember { MutableInteractionSource() }
        Surface(
            onClick = onChoose, enabled = enabled,
            modifier = Modifier.weight(1f).fillMaxHeight().imagePressFeedback(interaction).testTag("image-source-album"),
            interactionSource = interaction,
            shape = RoundedCornerShape(18.dp),
            color = scheme.primary.copy(alpha = .12f).compositeOver(scheme.surface),
        ) {
            ImageSourceLabel(SayInIcon.Plus, R.string.image_choose,
                if (enabled) scheme.primary else scheme.onSurfaceSecondary, if (showRecent) 168.dp else 104.dp)
        }
    }
}

@Composable
private fun ImageSourceLabel(icon: SayInIcon, label: Int, color: Color, minHeight: Dp) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = minHeight).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon.vector, null, Modifier.size(24.dp), tint = color)
        Text(stringResource(label), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SelectedImagePreview(
    selection: ImageSelection,
    maxPreviewHeight: Dp,
    canChange: Boolean,
    onChange: (Long) -> Unit,
    onAdd: () -> Unit,
    onUpdate: (ImageSelectionChange) -> Unit,
    onPreview: (SheetPreview) -> Unit,
    onFrame: (PreviewIdentity, PhotoFrame?) -> Unit,
    showActions: Boolean,
) {
    val items = selection.items
    val current = selection.selected ?: items.first()
    val selectedPage = items.indexOfFirst { it.id == current.id }
    val canPage = items.size > 1 && showActions
    val displayed = if (showActions) current else items.first()
    val preview = rememberSelectionPreview(displayed, 480)
    val scheme = MiuixTheme.colorScheme
    val cardShape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(cardShape).background(scheme.surfaceContainer)
            .border(.5.dp, scheme.dividerLine, cardShape).padding(vertical = 12.dp).testTag("image-review-card"),
    ) {
        if (!canPage) {
            Box(Modifier.fillMaxWidth().height(maxPreviewHeight).padding(horizontal = 12.dp)) {
                ImageSelectionPage(displayed, preview, onPreview, onFrame, active = true)
            }
        } else key(selection.revision) {
            val pager = rememberPagerState(initialPage = selectedPage) { items.size }
            LaunchedEffect(selectedPage) {
                if (pager.targetPage != selectedPage) pager.animateScrollToPage(selectedPage)
            }
            val update by rememberUpdatedState(onUpdate)
            LaunchedEffect(pager) {
                snapshotFlow { pager.settledPage }.collect { page ->
                    items.getOrNull(page)?.let { update(ImageSelectionChange.Select(it.id)) }
                }
            }
            HorizontalPager(
                state = pager, modifier = Modifier.fillMaxWidth().height(maxPreviewHeight).testTag("image-preview-pager"),
                contentPadding = PaddingValues(horizontal = 24.dp), pageSpacing = 8.dp,
                userScrollEnabled = canChange, key = { items[it].id },
            ) { page ->
                val item = items[page]
                val loaded = rememberSelectionPreview(item, 480)
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val distance = kotlin.math.abs(page - pager.currentPage - pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                    scaleX = 1f - .045f * distance
                    scaleY = scaleX
                    alpha = 1f - .28f * distance
                }) {
                    ImageSelectionPage(item, loaded, onPreview, onFrame, active = page == pager.settledPage)
                }
            }
        }
        val metadata = displayed.draft?.image?.metadata
        val width = metadata?.width ?: preview.preview?.width ?: 0
        val height = metadata?.height ?: preview.preview?.height ?: 0
        val details = when {
            metadata != null -> stringResource(R.string.image_size_mime, (metadata.bytes + 1023) / 1024,
                metadata.mime.wire.substringAfter('/').uppercase())
            preview.failed -> stringResource(R.string.image_preview_failed)
            else -> null
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(horizontal = 14.dp).testTag("image-preview-metadata"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val dimensions = if (width > 0 && height > 0) stringResource(R.string.image_dimensions, width, height) else "—"
                Text(dimensions, Modifier.alignByBaseline(), fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                if (details != null) Text(details, Modifier.alignByBaseline(), color = scheme.onSurfaceSecondary,
                    fontSize = 12.sp, maxLines = 1)
            }
        }
        if (showActions) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("image-preview-actions"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ImageReviewAction(SayInIcon.Pencil, R.string.image_editor_edit, Modifier.weight(1f),
                    canChange && preview.preview != null, { onUpdate(ImageSelectionChange.Edit(current.id)) })
                ImageReviewAction(SayInIcon.ArrowsLeftRight, R.string.image_change, Modifier.weight(1f),
                    canChange, { onChange(current.id) })
                ImageReviewAction(SayInIcon.Clear, R.string.image_remove, Modifier.width(48.dp),
                    canChange, { onUpdate(ImageSelectionChange.Remove(current.id)) }, destructive = true)
            }
        }
    }
    if (canPage) {
        Spacer(Modifier.height(8.dp))
        ImageFilmstrip(selection, canChange, onAdd, onUpdate)
    }
}

@Composable
private fun ImageSelectionPage(
    item: ImageSelectionItem,
    image: LoadedSelectionPreview,
    onPreview: (SheetPreview) -> Unit,
    onFrame: (PreviewIdentity, PhotoFrame?) -> Unit,
    active: Boolean,
) {
    val identity = item.previewIdentity
    val frame = remember(identity) { arrayOfNulls<PhotoFrame>(1) }
    DisposableEffect(identity) { onDispose { onFrame(identity, null) } }
    val bitmap = image.preview?.bitmap
    fun open() {
        if (bitmap == null) return
        val photo = frame[0] ?: PhotoFrame(bitmap, null)
        val full = item.draft?.let { SheetPreview.Draft(identity, it.image.resourceId, photo) }
            ?: item.source?.let { SheetPreview.Source(identity, it, photo) }
        if (full != null) onPreview(full)
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val preview = image.preview
        if (preview != null) {
            ImagePreviewBackdrop(preview.bitmap)
            val ratio = preview.ratio
            val heightLimit = maxHeight * when {
                ratio < .83f -> .91f
                ratio > 1.20f -> .73f
                else -> .85f
            }
            val width = minOf(maxWidth * .92f, heightLimit * ratio)
            val shape = RoundedCornerShape(10.dp)
            Image(preview.bitmap, stringResource(R.string.image_preview),
                Modifier.size(width, width / ratio).clip(shape)
                    .onGloballyPositioned { coordinates ->
                        val origin = coordinates.positionOnScreen()
                        val size = Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())
                        val clipped = coordinates.boundsInWindow()
                        val visible = clipped.width >= size.width - 1f && clipped.height >= size.height - 1f
                        val photo = if (visible && origin.x.isFinite() && origin.y.isFinite()) {
                            PhotoFrame(preview.bitmap, fittedImageRect(Rect(origin, size), preview.bitmap))
                        } else null
                        frame[0] = photo
                        onFrame(identity, photo)
                    }
                    .then(if (active) Modifier.clickable(onClick = ::open).testTag("image-preview-open") else Modifier)
                    .border(.5.dp, Color.White.copy(alpha = .28f), shape),
                contentScale = ContentScale.Fit)
            if (active) IconButton(::open, Modifier.align(Alignment.BottomEnd).padding(4.dp).size(48.dp)) {
                Box(Modifier.size(32.dp).background(Color.Black.copy(alpha = .65f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(SayInIcon.ArrowsDiagonal.vector, stringResource(R.string.image_zoom), Modifier.size(16.dp), tint = Color.White)
                }
            }
        } else if (image.failed) {
            Icon(SayInIcon.Photo.vector, stringResource(R.string.image_preview_failed), Modifier.size(24.dp))
        } else {
            CircularProgressIndicator(size = 24.dp, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun BoxScope.ImagePreviewBackdrop(image: ImageBitmap) {
    Image(
        image, null,
        Modifier.matchParentSize().graphicsLayer {
            scaleX = 1.15f
            scaleY = 1.15f
        }.blur(18.dp),
        contentScale = ContentScale.Crop,
    )
    Spacer(Modifier.matchParentSize().background(Color.Black.copy(alpha = .30f)))
}

private data class LoadedSelectionPreview(val preview: ImageSourcePreview? = null, val failed: Boolean = false)

@Composable
private fun rememberSelectionPreview(item: ImageSelectionItem, edge: Int): LoadedSelectionPreview {
    val context = LocalContext.current
    val draft = item.draft
    val source = item.source
    val loaded by key(item.id, item.version, draft?.image?.resourceId, edge) {
        produceState(LoadedSelectionPreview(), context) {
            val preview = if (draft != null) withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(draft.preview, 0, draft.preview.size)?.asImageBitmap()?.let { bitmap ->
                    val metadata = draft.image.metadata
                    ImageSourcePreview(bitmap, metadata.width, metadata.height)
                }
            } else source?.let { loadImageSourcePreview(context, it, edge) }
            value = if (preview == null) LoadedSelectionPreview(failed = true) else LoadedSelectionPreview(preview)
        }
    }
    return loaded
}

@Composable
private fun ImageFilmstrip(
    selection: ImageSelection,
    enabled: Boolean,
    onAdd: () -> Unit,
    onUpdate: (ImageSelectionChange) -> Unit,
) {
    val items = selection.items
    val scheme = MiuixTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val update by rememberUpdatedState(onUpdate)
    val scroll = rememberScrollState()
    val earlier = stringResource(R.string.image_move_earlier)
    val later = stringResource(R.string.image_move_later)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(scroll).testTag("image-filmstrip"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items.forEachIndexed { index, item -> key(item.id) {
                var drag by remember(selection.revision) { mutableFloatStateOf(0f) }
                val image = rememberSelectionPreview(item, 96).preview?.bitmap
                val isSelected = item.id == selection.selectedId
                fun moveTo(destination: Int): Boolean {
                    if (destination !in items.indices || destination == index) return false
                    val before = items.getOrNull(if (destination > index) destination + 1 else destination)?.id
                    update(ImageSelectionChange.Move(item.id, before))
                    return true
                }
                val label = stringResource(R.string.image_preview_position, index + 1, items.size)
                Box(
                    Modifier.size(52.dp).graphicsLayer { translationX = drag }
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) scheme.primary else scheme.surfaceContainerHigh)
                        .clickable(enabled = enabled) { onUpdate(ImageSelectionChange.Select(item.id)) }
                        .semantics {
                            selected = isSelected
                            if (enabled) customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(earlier) { moveTo(index - 1) })
                                if (index < items.lastIndex) add(CustomAccessibilityAction(later) { moveTo(index + 1) })
                            }
                        }
                        .testTag("image-thumbnail-${item.id}")
                        .pointerInput(selection.revision, enabled, rtl) {
                            if (enabled) detectDragGesturesAfterLongPress(
                                onDragStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onDragCancel = { drag = 0f },
                                onDragEnd = {
                                    val slots = kotlin.math.round(drag / 58.dp.toPx()).toInt() * if (rtl) -1 else 1
                                    if (moveTo((index + slots).coerceIn(items.indices))) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    drag = 0f
                                },
                                onDrag = { change, amount -> change.consume(); drag += amount.x },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (image != null) Image(image, label, Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(10.dp)),
                        contentScale = ContentScale.Crop)
                    else Icon(SayInIcon.Photo.vector, label, Modifier.size(20.dp), tint = scheme.onSurfaceSecondary)
                }
            } }
        }
        IconButton(onAdd, Modifier.size(48.dp).testTag("image-add"), enabled = enabled && items.size < MAX_IMAGE_BATCH_SIZE) {
            Icon(SayInIcon.Plus.vector, stringResource(
                if (items.size < MAX_IMAGE_BATCH_SIZE) R.string.image_add else R.string.image_selection_full,
            ), Modifier.size(20.dp))
        }
    }
}

private data class ImageSourcePreview(val bitmap: ImageBitmap, val width: Int, val height: Int) {
    val ratio: Float get() = width.toFloat() / height
}

private suspend fun loadImageSourcePreview(context: Context, uri: Uri, edge: Int): ImageSourcePreview? =
    withContext(Dispatchers.IO) {
        runCatching {
            var width = 0
            var height = 0
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                width = info.size.width
                height = info.size.height
                val scale = (edge.toFloat() / maxOf(width, height)).coerceAtMost(1f)
                decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            ImageSourcePreview(bitmap.asImageBitmap(), width, height)
        }.getOrNull()
    }

@Composable
private fun ImageReviewAction(
    icon: SayInIcon, label: Int, modifier: Modifier, enabled: Boolean, onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val tint = if (destructive) scheme.error else scheme.onSurface
    val interaction = remember { MutableInteractionSource() }
    val text = stringResource(label)
    Button(onClick, modifier.imagePressFeedback(interaction), enabled = enabled,
        minHeight = 48.dp, cornerRadius = 14.dp, interactionSource = interaction,
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            color = tint.copy(alpha = if (destructive) .10f else .08f).compositeOver(scheme.surfaceContainer),
            contentColor = tint,
        )) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon.vector, if (destructive) text else null, Modifier.size(18.dp))
            if (!destructive) Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ImageReviewFooter(single: Boolean, canAdd: Boolean, onAdd: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(SayInIcon.ClipboardPlain.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
        Text(stringResource(if (single) R.string.image_ready_sub else R.string.image_batch_clipboard),
            Modifier.weight(1f), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
        if (single) {
            IconButton(onAdd, Modifier.heightIn(min = 48.dp).testTag("image-add"), enabled = canAdd) {
                val tint = if (canAdd) scheme.primary else scheme.disabledOnSurface
                Row(Modifier.background(tint.copy(alpha = .09f), CircleShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(SayInIcon.Plus.vector, null, Modifier.size(16.dp), tint = tint)
                    Text(stringResource(R.string.image_add), color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ImagePreviewAction(label: Int, icon: SayInIcon, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = CircleShape, color = scheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val tint = if (enabled) scheme.onSurface else scheme.disabledOnSurface
            Icon(icon.vector, null, Modifier.size(16.dp), tint = tint)
            Text(stringResource(label), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}

@Composable
private fun Modifier.imagePressFeedback(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .97f else 1f)
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
private fun ImageTransferProgress(label: String, fraction: Float? = null) {
    val scheme = MiuixTheme.colorScheme
    if (fraction == null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(size = 18.dp, strokeWidth = 2.dp)
            Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = scheme.onSurfaceSecondary)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
            LinearProgressIndicator(Modifier.fillMaxWidth().testTag("image-upload-progress"), fraction, height = 4.dp)
        }
    }
}

@Composable
private fun ImageSheetButton(
    label: String,
    icon: SayInIcon,
    enabled: Boolean,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    Button(
        onClick = onClick, modifier = modifier.fillMaxWidth().imagePressFeedback(press), enabled = enabled,
        interactionSource = press,
        minHeight = 56.dp, cornerRadius = 24.dp,
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(
            color = scheme.outline, contentColor = scheme.onSurface,
        ),
    ) {
        Icon(icon.vector, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ImageDeliveryStatus(state: ClientState) {
    val receipt = state.history.firstOrNull { it.key == state.imageRequest }
    val issue = state.imageIssue
    val batch = state.imageBatch
    when {
        batch?.pathsCopied == true -> ImageStatus(
            SayInIcon.Check, pluralStringResource(R.plurals.image_batch_paths_copied, batch.savedPaths, batch.savedPaths),
            successColor(), Modifier.testTag("image-receipt"), sub = stringResource(R.string.image_path_paste_help),
        )
        batch != null && batch.stopped && batch.savedPaths > 0 -> ImageStatus(
            SayInIcon.Alert, pluralStringResource(R.plurals.image_batch_paths_unconfirmed, batch.savedPaths, batch.savedPaths),
            warningColor(),
        )
        receipt != null && receipt.state == "injected" -> ImageStatus(
            SayInIcon.Check, stringResource(when (receipt.method) {
                IMAGE_PATH_COPY_METHOD -> R.string.image_path_paste_help
                IMAGE_FILE_METHOD -> R.string.history_image_saved
                else -> R.string.image_paste_submitted
            }),
            successColor(), Modifier.testTag("image-receipt"),
        )
        receipt != null && receipt.state == "uncertain" -> ImageStatus(
            SayInIcon.Alert, stringResource(receiptPresentation(receipt).titleRes), errorColor(),
        )
        receipt != null && receipt.state == "held" -> ImageStatus(
            SayInIcon.Alert, stringResource(R.string.image_held), warningColor(),
        )
        receipt != null && receipt.state in setOf("cancelled", "expired", "review") -> ImageStatus(
            SayInIcon.Alert, stringResource(receiptPresentation(receipt).titleRes), warningColor(),
        )
        receipt != null && receipt.state == "failed" -> ImageStatus(
            SayInIcon.Alert, stringResource(imageDeliveryFailure(receipt.reason)
                ?: receiptPresentation(receipt).titleRes), errorColor(),
        )
        issue != null -> ImageStatus(SayInIcon.Alert, stringResource(when (issue) {
            ImageIssue.INVALID -> R.string.image_invalid
            ImageIssue.NOT_READY -> R.string.image_not_ready
            ImageIssue.NOT_SUPPORTED -> R.string.image_unsupported
            ImageIssue.CONNECTION -> R.string.image_connection_error
            ImageIssue.STORAGE -> R.string.error_storage
            ImageIssue.QUOTA -> R.string.image_quota
            ImageIssue.UPLOAD_LIMIT -> R.string.image_upload_limit
            ImageIssue.CANCELLED -> R.string.image_cancelled
            ImageIssue.BATCH_NOT_SUPPORTED -> R.string.image_batch_not_supported
            ImageIssue.SELECTION_LIMIT -> R.string.image_selection_limit
        }, MAX_IMAGE_BATCH_SIZE), errorColor())
        !state.storageHealthy -> ImageStatus(SayInIcon.Alert, stringResource(R.string.error_storage), errorColor())
        !state.ready -> ImageStatus(SayInIcon.Alert, stringResource(R.string.image_not_ready), warningColor())
        !state.imageSupported -> ImageStatus(SayInIcon.Alert, stringResource(R.string.image_unsupported), warningColor())
    }
}

@Composable
internal fun ImagePreviewDialog(
    imageId: String,
    loadImage: suspend (String, Int) -> android.graphics.Bitmap?,
    initial: ImageBitmap? = null,
    onEdit: ((PhotoFrame) -> Unit)? = null,
    origin: Rect? = null,
    returnBounds: () -> Rect? = { null },
    available: Boolean = true,
    onDismiss: () -> Unit,
) {
    var image by remember(imageId) { mutableStateOf(initial) }
    var failed by remember(imageId) { mutableStateOf(false) }
    LaunchedEffect(imageId) {
        val loaded = withContext(Dispatchers.Default) { loadImage(imageId, 1600) }
        image = loaded?.asImageBitmap() ?: initial
        failed = loaded == null
    }
    FullscreenImagePreview(image, failed, onEdit, origin, returnBounds, available, onDismiss)
}

@Composable
internal fun FullscreenImagePreview(
    image: ImageBitmap?,
    failed: Boolean = false,
    onEdit: ((PhotoFrame) -> Unit)? = null,
    origin: Rect? = null,
    returnBounds: () -> Rect? = { null },
    available: Boolean = true,
    onDismiss: () -> Unit,
) {
    ImageLightbox(image, failed, onDismiss, onEdit, origin, returnBounds, available)
}

private fun hasImageReadPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(context, imageReadPermission()) == PackageManager.PERMISSION_GRANTED
}

private fun imageReadPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        android.Manifest.permission.READ_MEDIA_IMAGES
    } else android.Manifest.permission.READ_EXTERNAL_STORAGE

private val recentImageCollection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

internal fun latestImage(context: Context): Uri? = runCatching {
    val id = MediaStore.Images.Media._ID
    val query = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Images.Media.DATE_ADDED} DESC, $id DESC")
        putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
    }
    context.contentResolver.query(recentImageCollection, arrayOf(id), query, null)?.use { cursor ->
        if (cursor.moveToFirst()) ContentUris.withAppendedId(recentImageCollection, cursor.getLong(0)) else null
    }
}.getOrNull()

@Composable
private fun ImageStatus(icon: SayInIcon, text: String, color: Color, modifier: Modifier = Modifier, sub: String? = null) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = .12f))
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Icon(icon.vector, null, Modifier.size(16.dp), tint = color)
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = color)
            sub?.let { Text(it, fontSize = 11.5.sp, color = color.copy(alpha = .82f)) }
        }
    }
}

@Composable
private fun successColor(): Color = if (MiuixTheme.colorScheme.background.luminance() < .5f) YuePalette.SuccessDark else YuePalette.SuccessLight

@Composable
private fun warningColor(): Color = if (MiuixTheme.colorScheme.background.luminance() < .5f) YuePalette.WarningDark else YuePalette.WarningLight

@Composable
private fun errorColor(): Color = if (MiuixTheme.colorScheme.background.luminance() < .5f) YuePalette.ErrorDark else YuePalette.ErrorLight
