package seeyuer.sayin.ui

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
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
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.data.ImageIssue
import seeyuer.sayin.data.ImageEvent
import seeyuer.sayin.data.ImageSelectionChange
import seeyuer.sayin.data.IMAGE_PATH_COPY_METHOD
import seeyuer.sayin.data.IMAGE_FILE_METHOD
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
    onCancel: () -> Unit, onChangeSelection: (ImageEvent.ChangeSelection) -> Unit,
    onDismissFinished: () -> Unit = {},
    loadDraftImage: (suspend (String, Int) -> Bitmap?)? = null,
    previewInWindow: Boolean = true,
) {
    val latestCancel by rememberUpdatedState(onCancel)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestShow by rememberUpdatedState(show)
    val latestChange by rememberUpdatedState(onChangeSelection)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var pendingMultiple by remember { mutableStateOf<((List<Uri>) -> Unit)?>(null) }
    var pendingSingle by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGE_BATCH_SIZE)) { images ->
        val accept = pendingMultiple
        pendingMultiple = null
        if (images.isNotEmpty() && latestShow) accept?.invoke(images)
    }
    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { image ->
        val accept = pendingSingle
        pendingSingle = null
        if (image != null && latestShow) accept?.invoke(image)
    }
    val imageRequest = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly) }
    LaunchedEffect(show) {
        if (!show) {
            pendingMultiple = null
            pendingSingle = null
        }
    }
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
        val showingReview = draft != null
        val phaseAppearance = remember { Animatable(1f) }
        var previousPhase by remember { mutableStateOf(showingReview) }
        LaunchedEffect(showingReview) {
            if (previousPhase != showingReview) {
                previousPhase = showingReview
                phaseAppearance.snapTo(0f)
                phaseAppearance.animateTo(1f, imageSheetFade(160))
            }
        }
        val queued = batch?.queued.orEmpty()
        val canChangeImage = show && batch?.active != true && !sheetState.imageBusy &&
            !sheetState.imagePreparing && sheetState.storageHealthy
        val canAdd = canChangeImage && queued.size + 1 < MAX_IMAGE_BATCH_SIZE
        val change: (ImageSelectionChange) -> Unit = { edit ->
            if (draft != null) latestChange(ImageEvent.ChangeSelection(draft.image.resourceId, queued, edit))
        }
        val addImage = {
            val slots = MAX_IMAGE_BATCH_SIZE - queued.size - 1
            if (slots == 1) {
                pendingSingle = { change(ImageSelectionChange.Add(listOf(it))) }
                singlePicker.launch(imageRequest)
            } else {
                pendingMultiple = { change(ImageSelectionChange.Add(it)) }
                picker.launch(imagePickerRequest(slots))
            }
        }

        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 640.dp)
                .animateContentSize(imageSheetSpring())
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp)
                .testTag("image-input"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.image_title), Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                val scheme = MiuixTheme.colorScheme
                IconButton(onDismiss, Modifier.size(48.dp).testTag("image-close")) {
                    Box(Modifier.size(36.dp).background(scheme.onSurface.copy(alpha = .06f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(SayInIcon.Close.vector, stringResource(R.string.image_close), Modifier.size(18.dp))
                    }
                }
            }

            if (draft != null || batch?.active != true) {
                Column(
                    Modifier.fillMaxWidth().graphicsLayer {
                        alpha = phaseAppearance.value
                        scaleX = .97f + .03f * alpha
                        scaleY = scaleX
                    },
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (draft == null) {
                        ImageSourceCards(show, canChangeImage, {
                            pendingMultiple = { latestSelect(it) }
                            picker.launch(imagePickerRequest(MAX_IMAGE_BATCH_SIZE))
                        }, onSelect)
                    } else {
                        ImageReview(
                            draft = draft,
                            queued = queued,
                            multi = batch != null && !batch.stopped,
                            canChange = canChangeImage,
                            showActions = batch?.active != true && !sheetState.imageBusy,
                            canAdd = canAdd,
                            onAdd = addImage,
                            onReplace = {
                                pendingSingle = { change(ImageSelectionChange.Replace(it)) }
                                singlePicker.launch(imageRequest)
                            },
                            onChange = change,
                            onEdit = { edit ->
                                val completion = kotlinx.coroutines.CompletableDeferred<seeyuer.sayin.data.ImageIssue?>()
                                latestChange(ImageEvent.ChangeSelection(draft.image.resourceId, queued, edit, completion))
                                completion.await()
                            },
                            loadDraftImage = loadDraftImage,
                            previewInWindow = previewInWindow,
                        )
                    }
                }
            }

            if (batch != null && !batch.copyingPaths && !batch.pathsCopied &&
                (!batch.stopped || batch.savedPaths == 0) && (batch.active || batch.stopped || batch.sent == batch.total)) {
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
            if (draft != null && !sheetState.imagePreparing && !sheetState.imageBusy && batch?.active != true) {
                ImageReviewFooter(queued.isNotEmpty(), canAdd, addImage)
            }

            when {
                batch?.active == true && !batch.copyingPaths -> ImageSheetButton(
                    stringResource(R.string.image_batch_stop), SayInIcon.Close, show, onCancel, primary = false,
                )
                sheetState.imageBusy && !sheetState.imageSubmitted -> ImageSheetButton(
                    stringResource(R.string.image_cancel_upload), SayInIcon.Close, show, onCancel, primary = false,
                )
                draft != null && !sheetState.imageBusy -> ImageSheetButton(
                    label = if (batch != null && !batch.stopped) stringResource(R.string.image_batch_send, batch.total)
                        else stringResource(R.string.image_send),
                    icon = SayInIcon.Send,
                    enabled = sheetState.ready && sheetState.imageSupported && canChangeImage && inputAvailable,
                    onClick = { onSend(draft.image.resourceId) },
                    primary = true,
                    modifier = Modifier.testTag("image-send"),
                )
            }
        }
    }
}

private fun imagePickerRequest(maxItems: Int) = PickVisualMediaRequest.Builder()
    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
    .setMaxItems(maxItems)
    .setOrderedSelection(true)
    .build()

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
    var canRead by remember { mutableStateOf(hasImageReadPermission(context)) }
    val imagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canRead = granted
        if (granted && latestShow) scope.launch {
            val uri = withContext(Dispatchers.IO) { latestImage(context) }
            if (uri != null && latestShow) latestSelect(listOf(uri))
        }
    }
    val recent by produceState<Uri?>(null, show, canRead, context) {
        value = if (show && canRead) withContext(Dispatchers.IO) { latestImage(context) } else null
    }
    val thumbnail = key(recent) {
        val image by produceState<ImageBitmap?>(null, context) {
            value = recent?.let { uri ->
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.loadThumbnail(uri, Size(512, 512), null).asImageBitmap() }.getOrNull()
                }
            }
        }
        image
    }
    val scheme = MiuixTheme.colorScheme
    var showInfo by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (recent != null || !canRead) {
            val interaction = remember { MutableInteractionSource() }
            Surface(
                onClick = {
                    val uri = recent
                    if (uri != null) onSelect(listOf(uri))
                    else imagePermission.launch(imageReadPermission())
                },
                enabled = enabled,
                modifier = Modifier.weight(1f).fillMaxHeight().imageSheetPressScale(interaction),
                interactionSource = interaction,
                shape = RoundedCornerShape(18.dp),
                color = scheme.surfaceContainerHigh,
            ) {
                Box(Modifier.defaultMinSize(minHeight = 168.dp)) {
                    if (thumbnail != null) {
                        Image(thumbnail, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        Row(
                            Modifier.align(Alignment.BottomStart).padding(8.dp)
                                .background(Color.Black.copy(alpha = .72f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(SayInIcon.History.vector, null, Modifier.size(14.dp), tint = Color.White)
                            Text(stringResource(R.string.image_use_recent), color = Color.White, fontSize = 12.sp)
                        }
                    } else {
                        ImageSourceLabel(
                            SayInIcon.History, stringResource(R.string.image_use_recent),
                            if (enabled) scheme.onSurface else scheme.onSurfaceSecondary,
                        )
                    }
                }
            }
        }
        val interaction = remember { MutableInteractionSource() }
        Surface(
            onClick = onChoose, enabled = enabled,
            modifier = Modifier.weight(1f).fillMaxHeight().imageSheetPressScale(interaction),
            interactionSource = interaction,
            shape = RoundedCornerShape(18.dp),
            color = scheme.primary.copy(alpha = .12f).compositeOver(scheme.surface),
        ) {
            ImageSourceLabel(
                SayInIcon.Plus, stringResource(R.string.image_choose),
                if (enabled) scheme.primary else scheme.onSurfaceSecondary,
                minHeight = if (recent != null || !canRead) 168.dp else 104.dp,
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showInfo = !showInfo }.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SayInIcon.InfoCircle.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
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
private fun ImageSourceLabel(icon: SayInIcon, label: String, color: Color, minHeight: Dp = 168.dp) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = minHeight).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon.vector, null, Modifier.size(24.dp), tint = color)
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center)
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
    icon: SayInIcon,
    enabled: Boolean,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick, modifier = modifier.fillMaxWidth().imageSheetPressScale(interaction), enabled = enabled,
        interactionSource = interaction,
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
            successColor(), Modifier.testTag("image-receipt"),
            sub = if (batch.stopped) {
                val unsent = batch.total - batch.sent
                pluralStringResource(R.plurals.image_batch_unsent, unsent, unsent)
            } else null,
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
        issue != null -> ImageStatus(SayInIcon.Alert, when (issue) {
            ImageIssue.INVALID -> stringResource(R.string.image_invalid)
            ImageIssue.SELECTION_LIMIT -> stringResource(R.string.image_selection_limit, MAX_IMAGE_BATCH_SIZE)
            ImageIssue.NOT_READY -> stringResource(R.string.image_not_ready)
            ImageIssue.NOT_SUPPORTED -> stringResource(R.string.image_unsupported)
            ImageIssue.BATCH_NOT_SUPPORTED -> stringResource(R.string.image_batch_not_supported)
            ImageIssue.CONNECTION -> stringResource(R.string.image_connection_error)
            ImageIssue.STORAGE -> stringResource(R.string.error_storage)
            ImageIssue.QUOTA -> stringResource(R.string.image_quota)
            ImageIssue.UPLOAD_LIMIT -> stringResource(R.string.image_upload_limit)
            ImageIssue.CANCELLED -> stringResource(R.string.image_cancelled)
        }, errorColor())
        !state.storageHealthy -> ImageStatus(SayInIcon.Alert, stringResource(R.string.error_storage), errorColor())
        !state.ready -> ImageStatus(SayInIcon.Alert, stringResource(R.string.image_not_ready), warningColor())
        !state.imageSupported -> ImageStatus(SayInIcon.Alert, stringResource(R.string.image_unsupported), warningColor())
        else -> Unit
    }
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
    val id = MediaStore.Images.Media._ID
    context.contentResolver.query(
        collection, arrayOf(id), null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC, $id DESC",
    )?.use { cursor ->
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
