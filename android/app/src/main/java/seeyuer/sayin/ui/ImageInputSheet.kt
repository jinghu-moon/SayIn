package seeyuer.sayin.ui

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.provider.MediaStore
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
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
import seeyuer.sayin.designsystem.YuePalette
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import seeyuer.sayin.data.ImageIssue
import seeyuer.sayin.data.LocalImageDraft
import seeyuer.sayin.data.IMAGE_PATH_COPY_METHOD
import seeyuer.sayin.data.receiptPresentation
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The photo is an explicit, single-use input intention, independent of speech.
 * Dismissal/backgrounding revokes it; reopening never resumes an old upload. */
@Composable
internal fun ImageInputSheet(
    show: Boolean, state: ClientState, inputAvailable: Boolean,
    onDismiss: () -> Unit, onSelect: (List<Uri>) -> Unit, onSend: (String) -> Unit,
    onCancel: () -> Unit, onClear: () -> Unit, onPreview: (String) -> Unit = {},
    onDismissFinished: () -> Unit = {},
) {
    val latestCancel by rememberUpdatedState(onCancel)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestShow by rememberUpdatedState(show)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGE_BATCH_SIZE)) { images ->
        if (images.isNotEmpty() && latestShow) latestSelect(images)
    }
    val chooseImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    DisposableEffect(show, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (show && event == Lifecycle.Event.ON_STOP) latestCancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); if (show) latestCancel() }
    }
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        show = show, onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        val sheetState = rememberSheetValue(state, show) ?: state
        val draft = sheetState.imageDraft
        val batch = sheetState.imageBatch
        val canChangeImage = show && batch?.active != true && !sheetState.imageBusy && !sheetState.imagePreparing

        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 20.dp)
                .testTag("image-input"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.image_title), Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                SheetCloseButton(onDismiss, stringResource(R.string.image_close), Modifier.testTag("image-close"))
            }

            if (draft == null) {
                ImageSourceCards(show, canChangeImage && sheetState.storageHealthy, chooseImage, onSelect)
            } else {
                SelectedImagePreview(
                    draft = draft,
                    previewUris = batch?.previewUris.orEmpty().takeIf { !sheetState.imagePreparing }.orEmpty(),
                    canChange = canChangeImage,
                    onChange = chooseImage,
                    onRemove = onClear,
                    onPreview = { onPreview(draft.image.resourceId) },
                )
            }

            if (batch != null) {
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
                else -> ImageDeliveryStatus(sheetState)
            }

            when {
                batch?.active == true -> ImageSheetButton(
                    stringResource(R.string.image_batch_stop), VoiceLinkIcon.Close, show, onCancel, primary = false,
                )
                sheetState.imageBusy && !sheetState.imageSubmitted -> ImageSheetButton(
                    stringResource(R.string.image_cancel_upload), VoiceLinkIcon.Close, show, onCancel, primary = false,
                )
                draft != null && !sheetState.imageBusy -> ImageSheetButton(
                    label = if (batch != null && !batch.stopped) stringResource(R.string.image_batch_send, batch.total)
                        else stringResource(R.string.image_send),
                    icon = VoiceLinkIcon.Send,
                    enabled = sheetState.ready && sheetState.imageSupported && canChangeImage && inputAvailable,
                    onClick = { onSend(draft.image.resourceId) },
                    primary = true,
                    modifier = Modifier.testTag("image-send"),
                )
            }
        }
    }
}

@Composable
private fun ImageSourceCards(
    show: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
    onSelect: (List<Uri>) -> Unit,
) {
    val context = LocalContext.current
    val latestShow by rememberUpdatedState(show)
    val latestSelect by rememberUpdatedState(onSelect)
    val scope = rememberCoroutineScope()
    var canRead by remember { mutableStateOf(hasScreenshotPermission(context)) }
    val screenshotPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canRead = granted
        if (granted && latestShow) scope.launch {
            val shot = withContext(Dispatchers.IO) { latestScreenshot(context) }
            if (shot != null && latestShow) latestSelect(listOf(shot))
        }
    }
    val shot by produceState<Uri?>(null, show, canRead, context) {
        if (show && canRead) value = withContext(Dispatchers.IO) { latestScreenshot(context) }
    }
    val thumbnail = key(shot) {
        val image by produceState<ImageBitmap?>(null, context) {
            value = shot?.let { uri ->
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.loadThumbnail(uri, Size(512, 512), null).asImageBitmap() }.getOrNull()
                }
            }
        }
        image
    }
    val scheme = MiuixTheme.colorScheme
    var showInfo by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (shot != null || !canRead) {
            Surface(
                onClick = {
                    val uri = shot
                    if (uri != null) onSelect(listOf(uri))
                    else screenshotPermission.launch(screenshotReadPermission())
                },
                enabled = enabled,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                shape = RoundedCornerShape(24.dp),
                color = scheme.surfaceContainerHigh,
            ) {
                Box(Modifier.defaultMinSize(minHeight = 128.dp)) {
                    if (thumbnail != null) {
                        Image(thumbnail, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        Row(
                            Modifier.align(Alignment.BottomStart).padding(8.dp)
                                .background(Color.Black.copy(alpha = .72f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(VoiceLinkIcon.History.vector, null, Modifier.size(14.dp), tint = Color.White)
                            Text(stringResource(R.string.image_use_screenshot), color = Color.White, fontSize = 12.sp)
                        }
                    } else {
                        ImageSourceLabel(
                            VoiceLinkIcon.History, stringResource(R.string.image_use_screenshot),
                            if (enabled) scheme.onSurface else scheme.onSurfaceSecondary,
                        )
                    }
                }
            }
        }
        Surface(
            onClick = onChoose, enabled = enabled,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            shape = RoundedCornerShape(24.dp),
            color = scheme.primary.copy(alpha = .12f).compositeOver(scheme.surface),
        ) {
            ImageSourceLabel(
                VoiceLinkIcon.Plus, stringResource(R.string.image_choose),
                if (enabled) scheme.onSurface else scheme.onSurfaceSecondary,
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showInfo = !showInfo }.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VoiceLinkIcon.InfoCircle.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
        Text(
            stringResource(R.string.image_empty_hint), fontSize = 12.sp, color = scheme.onSurfaceSecondary,
            textAlign = TextAlign.Center,
        )
    }
    if (showInfo) {
        Text(stringResource(R.string.image_normalization), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
    }
}

@Composable
private fun ImageSourceLabel(icon: VoiceLinkIcon, label: String, color: Color) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 128.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon.vector, null, Modifier.size(24.dp), tint = color)
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SelectedImagePreview(
    draft: LocalImageDraft,
    previewUris: List<Uri>,
    canChange: Boolean,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
) {
    val bitmap by key(draft.image.resourceId) {
        produceState<ImageBitmap?>(null, draft) {
            value = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(draft.preview, 0, draft.preview.size)?.asImageBitmap()
            }
        }
    }
    val metadata = draft.image.metadata
    val firstPage: @Composable () -> Unit = {
        SelectedImageCard(
            metadata.width, metadata.height, bitmap,
            stringResource(
                R.string.image_size_mime, (metadata.bytes + 1023) / 1024,
                metadata.mime.wire.substringAfter('/').uppercase(),
            ),
            canChange, onChange, onRemove, onPreview, batch = previewUris.isNotEmpty(),
        )
    }
    if (previewUris.isEmpty()) {
        firstPage()
    } else key(draft.image.resourceId, previewUris) {
        val pager = rememberPagerState { previewUris.size + 1 }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HorizontalPager(
                state = pager, modifier = Modifier.fillMaxWidth().testTag("image-preview-pager"),
                pageSpacing = 8.dp, verticalAlignment = Alignment.Top, userScrollEnabled = canChange,
            ) { page ->
                if (page == 0) firstPage()
                else QueuedImagePreview(previewUris[page - 1], canChange, onChange, onRemove)
            }
            Text(
                stringResource(R.string.image_preview_position, pager.currentPage + 1, pager.pageCount),
                modifier = Modifier.align(Alignment.CenterHorizontally),
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary,
            )
        }
    }
}

private data class ImageSourcePreview(val bitmap: ImageBitmap, val width: Int, val height: Int)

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
private fun QueuedImagePreview(uri: Uri, canChange: Boolean, onChange: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    var failed by remember(uri) { mutableStateOf(false) }
    var fullscreen by remember(uri) { mutableStateOf(false) }
    val thumbnail by produceState<ImageSourcePreview?>(null, uri, context) {
        value = loadImageSourcePreview(context, uri, 480)
        failed = value == null
    }
    val image = thumbnail
    SelectedImageCard(
        image?.width ?: 0, image?.height ?: 0, image?.bitmap,
        if (failed) stringResource(R.string.image_preview_failed) else null,
        canChange, onChange, onRemove, { fullscreen = true }, batch = true,
    )
    if (fullscreen && image != null) {
        val original by produceState<ImageBitmap?>(image.bitmap, uri, context) {
            value = loadImageSourcePreview(context, uri, 1600)?.bitmap ?: image.bitmap
        }
        FullscreenImagePreview(original, onDismiss = { fullscreen = false })
    }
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
    batch: Boolean,
) {
    val ratio = if (width > 0 && height > 0) width.toFloat() / height else 1f
    val shortScreen = LocalConfiguration.current.screenHeightDp < 500
    val scheme = MiuixTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(scheme.surface).padding(12.dp),
    ) {
        val sideBySide = ratio < 1f && maxWidth >= 240.dp
        val maxPreviewHeight = if (shortScreen) 104.dp else if (sideBySide) 172.dp else 200.dp
        val maxPreviewWidth = if (sideBySide) maxWidth * .36f else maxWidth
        val previewWidth = minOf(maxPreviewWidth, maxPreviewHeight * ratio)
        val previewHeight = previewWidth / ratio

        val preview: @Composable () -> Unit = {
            Box(
                Modifier.size(previewWidth, previewHeight).clip(RoundedCornerShape(14.dp))
                    .background(scheme.surfaceContainerHigh)
                    .clickable(enabled = bitmap != null, onClick = onPreview).testTag("image-preview-open"),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) Image(
                    bitmap, stringResource(R.string.image_preview), Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                ) else Icon(
                    VoiceLinkIcon.Photo.vector, stringResource(R.string.image_preview),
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
                ImagePreviewAction(
                    if (batch) R.string.image_change_selection else R.string.image_change,
                    VoiceLinkIcon.ArrowsLeftRight, canChange, onChange,
                )
                ImagePreviewAction(
                    if (batch) R.string.image_remove_selection else R.string.image_remove,
                    VoiceLinkIcon.Close, canChange, onRemove,
                )
            }
        }
        if (sideBySide) {
            Row(
                Modifier.testTag("image-preview-side-by-side"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                Modifier.testTag("image-preview-stacked"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
private fun ImagePreviewAction(label: Int, icon: VoiceLinkIcon, enabled: Boolean, onClick: () -> Unit) {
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
    icon: VoiceLinkIcon,
    enabled: Boolean,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Button(
        onClick = onClick, modifier = modifier.fillMaxWidth(), enabled = enabled,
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
    when {
        receipt != null && receipt.state == "injected" -> ImageStatus(
            VoiceLinkIcon.Check, stringResource(if (receipt.method == IMAGE_PATH_COPY_METHOD)
                R.string.image_path_paste_help else R.string.image_paste_submitted),
            successColor(), Modifier.testTag("image-receipt"),
            sub = if (issue == ImageIssue.PATH_COPIED)
                stringResource(R.string.image_batch_path_stop) else null,
        )
        receipt != null && receipt.state == "uncertain" -> ImageStatus(
            VoiceLinkIcon.Alert, stringResource(receiptPresentation(receipt).titleRes), errorColor(),
        )
        receipt != null && receipt.state == "held" -> ImageStatus(
            VoiceLinkIcon.Alert, stringResource(R.string.image_held), warningColor(),
        )
        receipt != null && receipt.state in setOf("cancelled", "expired", "review") -> ImageStatus(
            VoiceLinkIcon.Alert, stringResource(receiptPresentation(receipt).titleRes), warningColor(),
        )
        receipt != null && receipt.state == "failed" -> ImageStatus(
            VoiceLinkIcon.Alert, stringResource(imageDeliveryFailure(receipt.reason)
                ?: receiptPresentation(receipt).titleRes), errorColor(),
        )
        issue != null -> ImageStatus(VoiceLinkIcon.Alert, stringResource(when (issue) {
            ImageIssue.INVALID -> R.string.image_invalid
            ImageIssue.NOT_READY -> R.string.image_not_ready
            ImageIssue.NOT_SUPPORTED -> R.string.image_unsupported
            ImageIssue.CONNECTION -> R.string.image_connection_error
            ImageIssue.STORAGE -> R.string.error_storage
            ImageIssue.QUOTA -> R.string.image_quota
            ImageIssue.UPLOAD_LIMIT -> R.string.image_upload_limit
            ImageIssue.CANCELLED -> R.string.image_cancelled
            ImageIssue.PATH_COPIED -> R.string.image_batch_path_stop
        }), errorColor())
        !state.storageHealthy -> ImageStatus(VoiceLinkIcon.Alert, stringResource(R.string.error_storage), errorColor())
        !state.ready -> ImageStatus(VoiceLinkIcon.Alert, stringResource(R.string.image_not_ready), warningColor())
        !state.imageSupported -> ImageStatus(VoiceLinkIcon.Alert, stringResource(R.string.image_unsupported), warningColor())
        state.imageDraft != null -> Row(
            Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val color = MiuixTheme.colorScheme.onSurfaceSecondary
            Icon(VoiceLinkIcon.ClipboardPlain.vector, null, Modifier.size(16.dp), tint = color)
            Text(stringResource(R.string.image_ready_sub), fontSize = 13.sp, color = color)
        }
    }
}

@Composable
internal fun ImagePreviewDialog(
    imageId: String,
    loadImage: suspend (String, Int) -> android.graphics.Bitmap?,
    onDismiss: () -> Unit,
) {
    var image by remember(imageId) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(imageId) { mutableStateOf(false) }
    LaunchedEffect(imageId) {
        val loaded = withContext(Dispatchers.Default) { loadImage(imageId, 1600) }
        image = loaded?.asImageBitmap()
        failed = loaded == null
    }
    FullscreenImagePreview(image, failed, onDismiss)
}

@Composable
internal fun FullscreenImagePreview(
    image: ImageBitmap?,
    failed: Boolean = false,
    onDismiss: () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val screen = LocalConfiguration.current
        Box(Modifier.requiredSize(screen.screenWidthDp.dp, screen.screenHeightDp.dp)
            .background(Color.Black).testTag("image-preview-dialog")) {
            if (image == null) {
                if (failed) Text(stringResource(R.string.image_preview_failed), Modifier.align(Alignment.Center),
                    color = Color.White, fontSize = 13.sp)
                else CircularProgressIndicator(Modifier.align(Alignment.Center), size = 28.dp, strokeWidth = 2.dp)
            } else Image(image, stringResource(R.string.image_preview),
                Modifier.fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val next = (scale * zoom).coerceIn(1f, 5f)
                            scale = next
                            offset = if (next == 1f) Offset.Zero else offset + pan
                        }
                    },
                contentScale = ContentScale.Fit)
            IconButton(onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).size(48.dp)) {
                Icon(VoiceLinkIcon.Close.vector, stringResource(R.string.image_close), Modifier.size(24.dp),
                    tint = Color.White)
            }
        }
    }
}

private fun hasScreenshotPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(context, screenshotReadPermission()) == PackageManager.PERMISSION_GRANTED
}

private fun screenshotReadPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        android.Manifest.permission.READ_MEDIA_IMAGES
    } else android.Manifest.permission.READ_EXTERNAL_STORAGE

private fun latestScreenshot(context: Context): Uri? = runCatching {
    val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.RELATIVE_PATH,
        MediaStore.Images.Media.DATE_ADDED,
    )
    context.contentResolver.query(
        collection, projection, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC",
    )?.use { cursor ->
        var scanned = 0
        while (cursor.moveToNext() && scanned < 80) {
            scanned++
            val name = cursor.getString(1).orEmpty()
            val path = cursor.getString(2).orEmpty()
            val haystack = "$name $path".lowercase()
            if ("screenshot" in haystack || "screencap" in haystack || "截屏" in haystack || "截图" in haystack) {
                return@use ContentUris.withAppendedId(collection, cursor.getLong(0))
            }
        }
        null
    }
}.getOrNull()

@Composable
private fun ImageStatus(icon: VoiceLinkIcon, text: String, color: Color, modifier: Modifier = Modifier, sub: String? = null) {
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
