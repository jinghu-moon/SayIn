package seeyuer.sayin.ui

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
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
import kotlinx.coroutines.Dispatchers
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
import seeyuer.sayin.data.LocalImageDraft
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
            Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 560.dp)
                .padding(bottom = 12.dp).testTag("image-input"),
        ) {
            val previewHeight = (maxHeight * .42f).coerceIn(72.dp, 148.dp)
            Column(Modifier.animateContentSize(spring(dampingRatio = .95f, stiffness = 500f), Alignment.BottomCenter),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.image_title), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    SheetCloseButton(dismiss, stringResource(R.string.image_close), Modifier.testTag("image-close"))
                }

                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).testTag("image-sheet-content"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (items.isEmpty()) {
                        ImageSourceCards(session, show, canChangeImage, previewHeight, { chooseImage() }) { uri ->
                            if (latestCanSelect && !closing) change(ImageSelectionChange.Add(listOf(uri)))
                        }
                    } else {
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
                            active = batch?.active == true,
                        )
                    }
                    if (selection.undoUntil != null) {
                        ImagePreviewAction(R.string.image_undo_remove, SayInIcon.ArrowsLeftRight, canChangeImage,
                            { change(ImageSelectionChange.Undo) })
                    }

                    if (batch != null && !batch.copyingPaths && !batch.pathsCopied && (!batch.stopped || batch.savedPaths == 0)) {
                        val progress = when {
                            batch.sent == batch.total -> stringResource(R.string.image_batch_complete, batch.total)
                            batch.stopped -> stringResource(R.string.image_batch_stopped, batch.sent + 1, batch.total)
                            batch.active -> stringResource(R.string.image_batch_progress, batch.sent + 1, batch.total)
                            else -> stringResource(R.string.image_batch_selected, batch.total)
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
@OptIn(ExperimentalLayoutApi::class)
private fun ImageSourceCards(
    session: Any,
    show: Boolean,
    enabled: Boolean,
    maxPreviewHeight: Dp,
    onChoose: () -> Unit,
    onSelect: (Uri) -> Unit,
) {
    val context = LocalContext.current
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
    val recent by key(session) {
        produceState<RecentImagePreview?>(null, show, canRead, context) {
            if (!show || !canRead) return@produceState
            val uri = withContext(Dispatchers.IO) { latestImage(context) } ?: return@produceState
            val image = loadImageSourcePreview(context, uri, 384) ?: return@produceState
            value = RecentImagePreview(uri, image)
        }
    }
    ImageSourceLayout(
        recent = recent?.image,
        maxPreviewHeight = maxPreviewHeight,
        enabled = enabled,
        onChoose = onChoose,
        onRecent = recent?.let { shot -> { onSelect(shot.uri) } },
    )
    var showInfo by remember(session) { mutableStateOf(false) }
    val scheme = MiuixTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.image_empty_hint),
            Modifier.heightIn(min = 48.dp).clickable { showInfo = !showInfo }.wrapContentHeight(),
            fontSize = 12.sp, color = scheme.onSurfaceSecondary,
        )
        if (!canRead) {
            ImagePreviewAction(R.string.image_use_recent, SayInIcon.History,
                enabled && permissionRequest == null, {
                    permissionRequest = session
                    request.launch(imageReadPermission())
                })
        }
    }
    if (showInfo) {
        Text(stringResource(R.string.image_normalization), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
    }
}

private data class RecentImagePreview(val uri: Uri, val image: ImageSourcePreview)

@Composable
private fun ImageSourceLayout(
    recent: ImageSourcePreview?,
    maxPreviewHeight: Dp,
    enabled: Boolean,
    onChoose: () -> Unit,
    onRecent: (() -> Unit)?,
) {
    val scheme = MiuixTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = minOf(maxPreviewHeight, 124.dp)
        val availableWidth = maxWidth
        val ratio = recent?.ratio ?: 1f
        val sideBySide = recent != null && ratio < 1f && maxWidth >= 240.dp
        val album: @Composable (Modifier) -> Unit = { modifier ->
            Surface(
                onClick = onChoose, enabled = enabled, modifier = modifier.testTag("image-source-album"),
                shape = RoundedCornerShape(18.dp),
                color = scheme.primary.copy(alpha = .10f).compositeOver(scheme.surface),
            ) {
                Row(
                    Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    val tint = if (enabled) scheme.onSurface else scheme.onSurfaceSecondary
                    Icon(SayInIcon.Plus.vector, null, Modifier.size(20.dp), tint = tint)
                    Text(stringResource(R.string.image_choose), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = tint)
                }
            }
        }
        val shot: @Composable (Modifier) -> Unit = { modifier ->
            if (recent != null && onRecent != null) {
                Surface(
                    onClick = onRecent, enabled = enabled, modifier = modifier.testTag("image-source-recent"),
                    shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh,
                ) {
                    Box(contentAlignment = Alignment.BottomStart) {
                        Image(recent.bitmap, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
                        Text(
                            stringResource(R.string.image_use_recent),
                            Modifier.padding(6.dp).background(Color.Black.copy(alpha = .72f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            color = Color.White, fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        if (sideBySide) {
            Row(
                Modifier.testTag("image-source-side-by-side"),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                val width = (height * ratio).coerceIn(64.dp, availableWidth * .46f)
                shot(Modifier.size(width, height))
                album(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.testTag("image-source-stacked"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recent != null) shot(Modifier.fillMaxWidth().height(minOf(height, availableWidth / ratio).coerceAtLeast(48.dp)))
                album(Modifier.fillMaxWidth())
            }
        }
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
    active: Boolean,
) {
    val items = selection.items
    val selectedPage = items.indexOfFirst { it.id == selection.selectedId }.coerceAtLeast(0)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (items.size == 1 || active) {
            ImageSelectionPage(items.first(), maxPreviewHeight, canChange, onChange, onUpdate, onPreview, onFrame)
        } else key(selection.revision) {
            val pager = rememberPagerState(initialPage = selectedPage) { items.size }
            LaunchedEffect(selectedPage) {
                if (pager.settledPage != selectedPage) pager.scrollToPage(selectedPage)
            }
            LaunchedEffect(pager) {
                snapshotFlow { pager.settledPage }.collect { page ->
                    items.getOrNull(page)?.let { onUpdate(ImageSelectionChange.Select(it.id)) }
                }
            }
            HorizontalPager(
                state = pager, modifier = Modifier.fillMaxWidth().testTag("image-preview-pager"),
                contentPadding = PaddingValues(horizontal = 8.dp),
                pageSpacing = 6.dp, verticalAlignment = Alignment.Top, userScrollEnabled = canChange,
                key = { items[it].id },
            ) { page ->
                ImageSelectionPage(items[page], maxPreviewHeight, canChange, onChange, onUpdate, onPreview, onFrame)
            }
            Text(
                stringResource(R.string.image_preview_position, pager.currentPage + 1, pager.pageCount),
                modifier = Modifier.align(Alignment.CenterHorizontally),
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
            )
        }
        if (!active) ImageFilmstrip(selection, canChange, onAdd, onUpdate)
    }
}

@Composable
private fun ImageSelectionPage(
    item: ImageSelectionItem,
    maxPreviewHeight: Dp,
    canChange: Boolean,
    onChange: (Long) -> Unit,
    onUpdate: (ImageSelectionChange) -> Unit,
    onPreview: (SheetPreview) -> Unit,
    onFrame: (PreviewIdentity, PhotoFrame?) -> Unit,
) {
    val image = rememberSelectionPreview(item, 480)
    val identity = item.previewIdentity
    val frame = remember(identity) { arrayOfNulls<PhotoFrame>(1) }
    DisposableEffect(identity) { onDispose { onFrame(identity, null) } }
    val draft = item.draft
    val metadata = draft?.image?.metadata
    val details = if (metadata != null) stringResource(
        R.string.image_size_mime, (metadata.bytes + 1023) / 1024,
        metadata.mime.wire.substringAfter('/').uppercase(),
    ) else if (image.failed) stringResource(R.string.image_preview_failed) else null
    SelectedImageCard(
        metadata?.width ?: image.preview?.width ?: 0,
        metadata?.height ?: image.preview?.height ?: 0,
        image.preview?.bitmap, details, canChange,
        { onChange(item.id) }, { onUpdate(ImageSelectionChange.Remove(item.id)) },
        {
            image.preview?.bitmap?.let { bitmap ->
                val photo = frame[0] ?: PhotoFrame(bitmap, null)
                val full = draft?.let { SheetPreview.Draft(identity, it.image.resourceId, photo) } ?:
                    item.source?.let { SheetPreview.Source(identity, it, photo) }
                if (full != null) onPreview(full)
            }
        },
        maxPreviewHeight = maxPreviewHeight,
        onEdit = if (image.preview != null) ({ onUpdate(ImageSelectionChange.Edit(item.id)) }) else null,
        onBounds = { rect ->
            val photo = if (rect == null) null else image.preview?.bitmap?.let { PhotoFrame(it, rect) }
            frame[0] = photo
            onFrame(identity, photo)
        },
    )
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
        if (items.size > 1) Row(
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
        } else Spacer(Modifier.weight(1f))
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

private fun imageAmbient(image: ImageBitmap): ImageBitmap {
    val scale = 24f / maxOf(image.width, image.height)
    return Bitmap.createScaledBitmap(
        image.asAndroidBitmap(), (image.width * scale).toInt().coerceAtLeast(1),
        (image.height * scale).toInt().coerceAtLeast(1), true,
    ).asImageBitmap()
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedImageCard(
    width: Int,
    height: Int,
    bitmap: ImageBitmap?,
    details: String?,
    canChange: Boolean,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
    maxPreviewHeight: Dp,
    onEdit: (() -> Unit)? = null,
    onBounds: (Rect?) -> Unit,
) {
    val ratio = if (width > 0 && height > 0) width.toFloat() / height else 1f
    val scheme = MiuixTheme.colorScheme
    val ambient by key(bitmap) {
        produceState<ImageBitmap?>(null, bitmap) {
            value = bitmap?.let { withContext(Dispatchers.Default) { imageAmbient(it) } }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.surface),
    ) {
        val background = ambient
        if (background != null) {
            Image(background, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(scheme.surface.copy(alpha = .88f)))
        }
        val padding = 8.dp
        val contentWidth = (maxWidth - padding * 2).coerceAtLeast(1.dp)
        val sideBySide = ratio < .85f && contentWidth >= 240.dp
        val maxPreviewWidth = if (sideBySide) contentWidth * .40f else contentWidth
        val previewWidth = minOf(maxPreviewWidth, maxPreviewHeight * ratio)
        val previewHeight = previewWidth / ratio

        val preview: @Composable () -> Unit = {
            Box(
                Modifier.size(previewWidth, previewHeight)
                    .background(scheme.surfaceContainerHigh)
                    .clickable(enabled = bitmap != null, onClick = onPreview).testTag("image-preview-open")
                    .onGloballyPositioned { coordinates ->
                        val origin = coordinates.positionOnScreen()
                        val size = Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())
                        val clipped = coordinates.boundsInWindow()
                        val visible = clipped.width >= size.width - 1f && clipped.height >= size.height - 1f
                        onBounds(if (bitmap != null && visible && origin.x.isFinite() && origin.y.isFinite()) {
                            fittedImageRect(Rect(origin, size), bitmap)
                        } else null)
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) Image(
                    bitmap, stringResource(R.string.image_preview), Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                ) else Icon(
                    SayInIcon.Photo.vector, stringResource(R.string.image_preview),
                    Modifier.size(20.dp), tint = scheme.onSurfaceSecondary,
                )
            }
        }
        val info: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (width > 0 && height > 0) Text(
                    stringResource(R.string.image_dimensions, width, height),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
                if (details != null) Text(details, fontSize = 12.sp, color = scheme.onSurfaceSecondary)
            }
        }
        val actions: @Composable () -> Unit = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onEdit != null) ImagePreviewAction(R.string.image_editor_edit, SayInIcon.Pencil, canChange, onEdit)
                ImagePreviewAction(
                    R.string.image_change,
                    SayInIcon.ArrowsLeftRight, canChange, onChange,
                )
                ImagePreviewAction(
                    R.string.image_remove,
                    SayInIcon.Close, canChange, onRemove,
                )
            }
        }
        if (sideBySide) {
            Row(
                Modifier.fillMaxWidth().padding(padding).testTag("image-preview-side-by-side"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                preview()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    info()
                    actions()
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(padding).testTag("image-preview-stacked"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                preview()
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    info()
                    actions()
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
        state.imageDraft != null -> Row(
            Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val color = MiuixTheme.colorScheme.onSurfaceSecondary
            Icon(SayInIcon.ClipboardPlain.vector, null, Modifier.size(16.dp), tint = color)
            Text(stringResource(R.string.image_ready_sub), fontSize = 13.sp, color = color)
        }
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

internal fun latestImage(context: Context): Uri? = runCatching {
    val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val query = android.os.Bundle().apply {
        putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media._ID))
        putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1)
    }
    context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID), query, null)?.use { cursor ->
        if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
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
