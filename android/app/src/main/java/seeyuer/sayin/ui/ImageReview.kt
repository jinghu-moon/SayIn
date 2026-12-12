package seeyuer.sayin.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.provider.OpenableColumns
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.sayin.data.ImageSelectionChange
import seeyuer.sayin.data.ImageIssue
import seeyuer.sayin.data.LocalImageDraft
import seeyuer.sayin.data.QueuedImage
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import seeyuer.sayin.imageeditor.ui.ImageEditorScreen
import seeyuer.sayin.imageeditor.render.ImageBakePipeline

private class ReviewImage(
    bitmap: ImageBitmap? = null,
    width: Int = 0,
    height: Int = 0,
    mime: String = "",
    bytes: Long? = null,
    failed: Boolean = false,
    naturalWidth: Int = width,
    naturalHeight: Int = height,
) {
    val bitmap = bitmap
    val width = width
    val height = height
    val mime = mime
    val bytes = bytes
    val failed = failed
    val naturalWidth = naturalWidth
    val naturalHeight = naturalHeight
}

@Composable
internal fun ImageReview(
    draft: LocalImageDraft,
    queued: List<QueuedImage>,
    multi: Boolean,
    canChange: Boolean,
    showActions: Boolean,
    canAdd: Boolean,
    onAdd: () -> Unit,
    onReplace: () -> Unit,
    onChange: (ImageSelectionChange) -> Unit,
    onEdit: suspend (ImageSelectionChange.Edit) -> ImageIssue?,
    loadDraftImage: (suspend (String, Int) -> Bitmap?)?,
    previewInWindow: Boolean,
) {
    val scheme = MiuixTheme.colorScheme
    val context = LocalContext.current
    val resourceId = draft.image.resourceId
    val headBitmap by key(resourceId) {
        produceState<ImageBitmap?>(null, draft) {
            value = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(draft.preview, 0, draft.preview.size)?.asImageBitmap()
            }
            loadDraftImage?.invoke(resourceId, 960)?.let { value = it.asImageBitmap() }
        }
    }
    val metadata = draft.image.metadata
    val head = ReviewImage(
        headBitmap, metadata.width, metadata.height,
        metadata.mime.wire.substringAfter('/').uppercase(), metadata.bytes.toLong(),
    )
    val previewDecoders = remember { Semaphore(2) }
    val images = listOf(head) + queued.mapIndexed { index, source ->
        key(source, queued.take(index).count { it == source }) {
            val item by produceState(ReviewImage(), source, context) {
                value = previewDecoders.withPermit { loadQueuedPreview(context, source, 480, readSize = true) }
            }
            item
        }
    }
    val pager = rememberPagerState { images.size }
    val currentPage = pager.currentPage.coerceIn(images.indices)
    val current = images[currentPage]
    val scope = rememberCoroutineScope()
    var zoom by remember(resourceId, queued) { mutableStateOf<Pair<Int, ImagePreviewTransition>?>(null) }
    var fullscreenPage by remember(resourceId, queued) { mutableIntStateOf(0) }
    val pageCoordinates = remember(resourceId, queued) { mutableStateMapOf<Int, LayoutCoordinates>() }
    var editPage by remember(resourceId, queued) { mutableStateOf<Int?>(null) }
    // Keep the controls on one baseline when the image aspect, metadata or selected page changes.
    val stageHeight by animateDpAsState(when {
        LocalConfiguration.current.screenHeightDp < 500 -> 112.dp
        multi -> 192.dp
        else -> 216.dp
    }, animationSpec = imageSheetSpring())
    val stageInset by animateDpAsState(
        if (images.size > 1) 24.dp else 12.dp,
        animationSpec = imageSheetSpring(),
    )
    val cardShape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(cardShape).background(scheme.surfaceContainer)
            .border(0.5.dp, scheme.dividerLine, cardShape)
            .padding(vertical = 12.dp).testTag("image-review-card"),
    ) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().height(stageHeight).testTag("image-preview-pager"),
            contentPadding = PaddingValues(horizontal = stageInset),
            pageSpacing = 8.dp,
            userScrollEnabled = canChange && images.size > 1,
        ) { page ->
            val active = page == currentPage
            ImagePreviewStage(
                images[page],
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val distance = abs(page - pager.currentPage - pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                    scaleX = 1f - .045f * distance
                    scaleY = scaleX
                    alpha = 1f - .28f * distance
                },
                zoomEnabled = active && canChange,
                transition = zoom?.takeIf { it.first == page }?.second,
                onPhotoCoordinates = { coordinates ->
                    if (coordinates == null) pageCoordinates.remove(page) else pageCoordinates[page] = coordinates
                },
                onZoom = { sourceBounds ->
                    if (zoom == null) {
                        fullscreenPage = page
                        zoom = page to ImagePreviewTransition(previewInWindow) {
                            pageCoordinates[fullscreenPage]?.photoBounds(previewInWindow) ?: sourceBounds()?.photoBounds(previewInWindow)
                        }
                    }
                },
            )
        }

        Box(
            Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(horizontal = 14.dp).testTag("image-preview-metadata"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val dimensions = if (current.width > 0) stringResource(R.string.image_dimensions, current.width, current.height) else "—"
                Text(dimensions, Modifier.alignByBaseline(), fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                val details = when {
                    current.failed -> stringResource(R.string.image_preview_failed)
                    current.bytes != null && current.mime.isNotEmpty() ->
                        stringResource(R.string.image_size_mime, (current.bytes + 1023) / 1024, current.mime)
                    else -> current.mime
                }
                Text(details, Modifier.alignByBaseline(), color = scheme.onSurfaceSecondary, fontSize = 12.sp, maxLines = 1)
            }
        }
        if (showActions) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("image-preview-actions"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ImageReviewAction(SayInIcon.Pencil, R.string.image_edit, { editPage = currentPage },
                    Modifier.weight(1f), enabled = canChange && current.bitmap != null)
                if (!multi) ImageReviewAction(SayInIcon.ArrowsLeftRight, R.string.image_change, onReplace,
                    Modifier.weight(1f), enabled = canChange)
                ImageReviewAction(
                    SayInIcon.Clear, R.string.image_remove, { onChange(ImageSelectionChange.Remove(currentPage)) },
                    modifier = if (multi) Modifier.weight(1f) else Modifier.width(48.dp),
                    enabled = canChange, destructive = true, iconOnly = !multi,
                )
            }
        }
    }

    if (images.size > 1) {
        val strip = rememberLazyListState()
        LaunchedEffect(currentPage) {
            if (strip.layoutInfo.visibleItemsInfo.none { it.index == currentPage && it.offset >= 0 &&
                    it.offset + it.size <= strip.layoutInfo.viewportEndOffset }) {
                strip.animateScrollToItem(currentPage)
            }
        }
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                Modifier.weight(1f).selectableGroup().testTag("image-filmstrip"), state = strip,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(images) { index, image ->
                    val selected = index == currentPage
                    val label = stringResource(R.string.image_preview_position, index + 1, images.size)
                    val shape = RoundedCornerShape(13.dp)
                    Box(
                        Modifier.size(54.dp).clip(shape).background(scheme.surfaceContainerHigh)
                            .selectable(selected, enabled = canChange, role = Role.Tab) {
                                scope.launch { pager.animateScrollToPage(index) }
                            }
                            .semantics { contentDescription = label }.testTag("image-thumb-$index"),
                        contentAlignment = Alignment.Center,
                    ) {
                        image.bitmap?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                        if (selected) Spacer(Modifier.matchParentSize().border(2.dp, scheme.primary, shape))
                    }
                }
            }
            ImageReviewAction(SayInIcon.Plus, R.string.image_add, onAdd, Modifier.size(54.dp),
                enabled = canAdd, iconOnly = true, emphasized = true)
        }
    }

    zoom?.let { (page, transition) ->
        LaunchedEffect(page) { fullscreenPage = page }
        val source = queued.getOrNull(fullscreenPage - 1)
        val expanded by key(fullscreenPage, resourceId, source) {
            produceState(images[fullscreenPage].bitmap, context) {
                val larger = if (source == null) loadDraftImage?.invoke(resourceId, 1600)?.asImageBitmap()
                    else loadQueuedPreview(context, source, 1600).bitmap
                if (larger != null) value = larger
            }
        }
        FullscreenImagePreview(
            expanded, images[fullscreenPage].failed, transition,
            pageIndex = fullscreenPage,
            pageCount = images.size,
            previousImage = images.getOrNull(fullscreenPage - 1)?.bitmap,
            nextImage = images.getOrNull(fullscreenPage + 1)?.bitmap,
            onPageChange = { next ->
                fullscreenPage = next
                zoom = next to transition
                scope.launch { pager.scrollToPage(next) }
            },
            onDismiss = { zoom = null },
        )
    }
    editPage?.let { page ->
        val source = queued.getOrNull(page - 1)
        val draftEditSource = draft.editSource ?: draft.image
        var editorLoaded by remember(page, resourceId, source) { mutableStateOf(false) }
        val editorBitmap by produceState<Bitmap?>(null, page, resourceId, source, context, draftEditSource) {
            try {
                value = if (source == null) loadDraftImage?.invoke(draftEditSource.resourceId, 2048)
                    else loadQueuedPreview(context, source.copy(editSpec = null), 2048).bitmap?.asAndroidBitmap()
            } finally {
                editorLoaded = true
            }
        }
        val ownedBitmap = editorBitmap
        DisposableEffect(ownedBitmap) {
            onDispose { ownedBitmap?.takeUnless { it.isRecycled }?.recycle() }
        }
        Dialog(onDismissRequest = { editPage = null }, properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = false, dismissOnClickOutside = false,
        )) {
            editorBitmap?.let { bitmap ->
            ImageEditorScreen(
                imageKey = "$resourceId:$page:${source?.uri}",
                naturalWidth = if (source == null) draftEditSource.metadata.width else images[page].naturalWidth,
                naturalHeight = if (source == null) draftEditSource.metadata.height else images[page].naturalHeight,
                sourceBitmap = bitmap,
                initialSpec = (if (source == null) draft.editSpec else source.editSpec)
                    ?: seeyuer.sayin.imageeditor.model.ImageEditSpec(),
                onDismiss = { editPage = null },
                onDone = { spec ->
                    val issue = onEdit(ImageSelectionChange.Edit(page, spec))
                    if (issue == null) editPage = null
                    issue
                },
            )
            } ?: Box(Modifier.fillMaxSize().background(Color.Black).clickable { editPage = null },
                contentAlignment = Alignment.Center) {
                if (editorLoaded) Text(stringResource(R.string.image_preview_failed), color = Color.White)
                else CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun ImagePreviewStage(
    image: ReviewImage,
    modifier: Modifier,
    zoomEnabled: Boolean,
    transition: ImagePreviewTransition?,
    onPhotoCoordinates: (LayoutCoordinates?) -> Unit,
    onZoom: (() -> LayoutCoordinates?) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val bitmap = image.bitmap
    var photoCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    DisposableEffect(photoCoordinates) {
        onPhotoCoordinates(photoCoordinates)
        onDispose { onPhotoCoordinates(null) }
    }
    val open = { onZoom { photoCoordinates } }
    BoxWithConstraints(
        modifier.clip(shape).background(MiuixTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap, null,
                Modifier.matchParentSize().graphicsLayer {
                    scaleX = 1.15f
                    scaleY = 1.15f
                }.blur(18.dp),
                contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.matchParentSize().background(Color.Black.copy(alpha = .30f)))
            val ratio = image.width.toFloat() / image.height
            val heightLimit = maxHeight * when {
                ratio < .83f -> .91f
                ratio > 1.20f -> .73f
                else -> .85f
            }
            val frameWidth = minOf(maxWidth * .92f, heightLimit * ratio)
            val frameHeight = frameWidth / ratio
            val label = stringResource(R.string.image_preview)
            val frameShape = RoundedCornerShape(10.dp)
            Image(bitmap, label, Modifier.size(frameWidth, frameHeight).clip(frameShape)
                .graphicsLayer { alpha = if (transition?.overlayShowsPhoto == true) 0f else 1f }
                .onGloballyPositioned { photoCoordinates = it }
                .clickable(enabled = zoomEnabled, role = Role.Button, onClick = open)
                .border(0.5.dp, Color.White.copy(alpha = .28f), frameShape),
                contentScale = ContentScale.Fit)
            if (zoomEnabled) {
                IconButton(open, Modifier.align(Alignment.BottomEnd).padding(4.dp).size(48.dp)
                    .testTag("image-preview-open")) {
                    Box(Modifier.size(32.dp).background(Color.Black.copy(alpha = .65f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(SayInIcon.ArrowsDiagonal.vector, stringResource(R.string.image_zoom), Modifier.size(16.dp), tint = Color.White)
                    }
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
private fun ImageReviewAction(
    icon: SayInIcon,
    label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    iconOnly: Boolean = false,
    emphasized: Boolean = false,
    cornerRadius: Dp = 14.dp,
) {
    val scheme = MiuixTheme.colorScheme
    val tint = when {
        destructive -> scheme.error
        emphasized -> scheme.primary
        else -> scheme.onSurface
    }
    val background = tint.copy(alpha = if (destructive || emphasized) .10f else .08f)
        .compositeOver(scheme.surfaceContainer)
    val text = stringResource(label)
    val interaction = remember { MutableInteractionSource() }
    Button(onClick, modifier.imageSheetPressScale(interaction), enabled = enabled, minHeight = 48.dp, cornerRadius = cornerRadius,
        interactionSource = interaction,
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(color = background, contentColor = tint)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon.vector, if (iconOnly) text else null, Modifier.size(18.dp))
            if (!iconOnly) Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun ImageReviewFooter(multi: Boolean, canAdd: Boolean, onAdd: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(SayInIcon.ClipboardPlain.vector, null, Modifier.size(16.dp), tint = scheme.onSurfaceSecondary)
        Text(stringResource(if (multi) R.string.image_batch_clipboard else R.string.image_ready_sub),
            Modifier.weight(1f), fontSize = 12.sp, color = scheme.onSurfaceSecondary)
        if (!multi) {
            IconButton(onAdd, Modifier.heightIn(min = 48.dp), enabled = canAdd) {
                val tint = if (canAdd) scheme.primary else scheme.disabledOnSurface
                Row(
                    Modifier.background(tint.copy(alpha = .09f), CircleShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(SayInIcon.Plus.vector, null, Modifier.size(16.dp), tint = tint)
                    Text(stringResource(R.string.image_add), color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private suspend fun loadQueuedPreview(
    context: Context,
    source: QueuedImage,
    edge: Int,
    readSize: Boolean = false,
    applyEdits: Boolean = true,
): ReviewImage =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bytes = if (readSize) runCatching {
            resolver.query(source.uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 } else null
            }
        }.getOrNull() else null
        runCatching {
            var mime = ""
            var width = 0
            var height = 0
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, source.uri)) { decoder, info, _ ->
                mime = info.mimeType.substringAfter('/').uppercase()
                width = info.size.width
                height = info.size.height
                val scale = (edge.toFloat() / maxOf(width, height)).coerceAtMost(1f)
                decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val rotated = if (source.quarterTurns == 0) bitmap else try {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { setRotate(90f * source.quarterTurns) }, false)
            } finally { bitmap.recycle() }
            val editSpec = source.editSpec.takeIf { applyEdits }
            val result = if (editSpec == null) rotated else try {
                ImageBakePipeline.bakeToBitmap(rotated, editSpec, maxEdge = edge)
            } finally { rotated.recycle() }
            val sourceWidth = if (source.quarterTurns % 2 == 0) width else height
            val sourceHeight = if (source.quarterTurns % 2 == 0) height else width
            val crop = editSpec?.cropRect
            val cropWidth = crop?.let { (it.width * sourceWidth).toInt().coerceAtLeast(1) } ?: sourceWidth
            val cropHeight = crop?.let { (it.height * sourceHeight).toInt().coerceAtLeast(1) } ?: sourceHeight
            val resultWidth = if (editSpec?.normalizedTurns?.rem(2) == 1) cropHeight else cropWidth
            val resultHeight = if (editSpec?.normalizedTurns?.rem(2) == 1) cropWidth else cropHeight
            ReviewImage(
                result.asImageBitmap(), resultWidth, resultHeight, mime, bytes,
                naturalWidth = sourceWidth,
                naturalHeight = sourceHeight,
            )
        }.getOrElse { ReviewImage(failed = true) }
    }
