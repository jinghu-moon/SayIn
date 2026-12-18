package seeyuer.sayin.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.core.KitIcons
import com.iconkit.lobe.Github
import com.iconkit.lobe.HuggingfaceColor
import com.iconkit.lobe.Lobe
import com.iconkit.lobe.ModelscopeColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import seeyuer.sayin.BuildConfig
import seeyuer.sayin.R
import seeyuer.sayin.asr.XAsrDecoder
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.models.*
import seeyuer.sayin.ui.AppSheetInsideMargin
import seeyuer.sayin.ui.SheetCloseButton
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.rememberLastNonNull
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun TranslationModelSettingsContent(session: SpeakSession, openManagement: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OfflineModelList(session, ModelCategory.Translation, openManagement)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ModelSectionLabel(R.string.local_model_direction)
            LocalTranslationDirectionPicker(session)
        }
    }
}

@Composable
internal fun LocalModelDetailsPage(
    session: SpeakSession,
    category: ModelCategory,
    modelId: String?,
    modifier: Modifier,
    scroll: ScrollState,
) {
    val models = session.localModels
    val model = if (modelId == null) session.selectedLocalModel(category)
        else models.catalog.entries(category).firstOrNull { it.id == modelId }
    Column(
        modifier.verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (model == null) {
            ModelNote(stringResource(R.string.local_model_unselected))
        } else {
            val context = LocalContext.current
            ActiveEngineCard(model.name, category.icon, Modifier,
                description = stringResource(model.description))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModelSectionLabel(R.string.local_model_detail_specs, Modifier.padding(start = 8.dp))
                Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        if (category == ModelCategory.Recognition) {
                            ModelSpecRow(R.string.local_model_detail_recognition, stringResource(model.mode))
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        }
                        ModelSpecRow(R.string.local_model_detail_precision, model.precision)
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        ModelSpecRow(R.string.local_model_detail_size, Formatter.formatFileSize(context, model.bytes))
                    }
                }
            }
            LocalModelLocationCard(models, model)
            ModelSources(model, R.string.local_model_detail_source)
        }
    }
}

@Composable
private fun ModelSpecRow(@StringRes label: Int, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f), fontSize = 14.sp)
        Text(value, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

@Composable
private fun LocalModelLocationCard(models: LocalModelManager, model: LocalModel) {
    val context = LocalContext.current
    val imported = model.id in models.installed
    val bundled = BuildConfig.LOCAL_MODEL_FIXTURES && models.initialized && !imported &&
        model.id == models.catalog.defaultRecognitionId
    val location by produceState<ImportedModelLocation?>(null, model, imported) {
        value = if (imported) withContext(Dispatchers.IO) { models.storage.importedLocation(model) } else null
    }
    val installedLocation = location.takeIf { imported }
    val directory = installedLocation?.directory?.absolutePath
    val path = if (bundled) "assets/${XAsrDecoder.MODEL}/" else directory
    val title = when {
        bundled -> R.string.local_model_detail_bundled
        installedLocation?.mode == ModelImportMode.Reference -> R.string.local_model_import_mode_reference
        installedLocation?.mode == ModelImportMode.Copy -> R.string.local_model_import_mode_copy
        else -> null
    }
    val note = when {
        bundled -> R.string.local_model_detail_bundled_note
        !models.initialized || (imported && installedLocation == null) -> R.string.settings_storage_calculating
        directory == null -> R.string.local_model_detail_location_unavailable
        installedLocation?.mode == ModelImportMode.Reference -> R.string.local_model_detail_reference_note
        else -> R.string.local_model_mode_copy_description
    }
    var copyMessage by remember(path) { mutableStateOf<Int?>(null) }
    val copyLabel = stringResource(R.string.local_model_detail_copy_path)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModelSectionLabel(R.string.local_model_detail_location, Modifier.padding(start = 8.dp))
        Card(Modifier.fillMaxWidth(), cornerRadius = 24.dp, insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        title?.let { Text(stringResource(it), fontSize = 15.sp, fontWeight = FontWeight.Medium) }
                        ModelNote(stringResource(note))
                    }
                    if (directory != null) {
                        TextButton(copyLabel, onClick = {
                            val copied = runCatching {
                                checkNotNull(context.getSystemService(ClipboardManager::class.java))
                                    .setPrimaryClip(ClipData.newPlainText(copyLabel, directory))
                            }.isSuccess
                            copyMessage = if (copied) R.string.local_model_detail_path_copied else R.string.assist_copy_failed
                        }, minHeight = 48.dp, modifier = Modifier.testTag("local-model-copy-path"))
                    }
                }
                if (path != null) {
                    Text(path, Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.background).padding(10.dp).testTag("local-model-detail-path"),
                        fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
                }
                copyMessage?.let { ModelNote(stringResource(it)) }
            }
        }
    }
}

/** A lightweight picker used while choosing the active model, not a storage editor. */
@Composable
internal fun ModelSelectionSheet(
    session: SpeakSession,
    category: ModelCategory,
    show: Boolean,
    dismiss: () -> Unit,
    onImportFolder: (() -> Unit)? = null,
) {
    val models = session.localModels
    val selected = session.selectedLocalModel(category)
    var detailId by rememberSaveable(category, show) { mutableStateOf<String?>(null) }
    val detail = models.catalog.entries(category).firstOrNull { it.id == detailId }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = show, onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModelSheetHeader(
                title = detail?.name ?: stringResource(R.string.local_model_choose),
                onClose = if (detail == null) dismiss else ({ detailId = null }),
            )
            if (detail != null) {
                ModelDetail(
                    model = detail,
                    status = session.modelStatus(detail),
                    importEnabled = !models.busy,
                    importFolder = { onImportFolder?.invoke() },
                    changeEnabled = session.canChangeModels,
                    onUse = { if (session.activateLocalModel(detail)) detailId = null },
                    onDelete = null,
                    deleteEnabled = false,
                )
            } else {
                models.catalog.entries(category).forEach { model ->
                    val status = session.modelStatus(model)
                    ModelRowCard(
                        model = model,
                        status = status,
                        chevron = status == ModelStatus.Available,
                        tag = if (model.id == selected?.id || status == ModelStatus.Installed ||
                            status == ModelStatus.Selected) "local-model-use-${model.id}" else null,
                        onClick = {
                            if (model.id in models.installed) {
                                if (session.activateLocalModel(model)) dismiss()
                            } else {
                                detailId = model.id
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun LocalModelStoragePage(
    session: SpeakSession,
    modifier: Modifier,
    scroll: ScrollState,
    focusCategory: ModelCategory?,
) {
    val models = session.localModels
    val openFolder = rememberModelFolderPicker(models)
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val detail = models.catalog.all.firstOrNull { it.id == detailId }
    val shownDetail = rememberLastNonNull(detail)
    val confirm = models.catalog.all.firstOrNull { it.id == deleteId && it.id in models.installed }
    val requester = remember(focusCategory) { BringIntoViewRequester() }
    var placed by remember(focusCategory) { mutableStateOf(false) }
    LaunchedEffect(focusCategory, placed) {
        if (focusCategory == ModelCategory.Recognition) scroll.scrollTo(0)
        else if (focusCategory != null && placed) requester.bringIntoView()
    }

    Column(
        modifier.verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModelStorageSummary(models)
        for (category in models.catalog.categories) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val heading = if (category == focusCategory) {
                    Modifier.bringIntoViewRequester(requester).onGloballyPositioned { placed = true }
                } else Modifier
                ModelSectionLabel(category.title, heading.padding(start = 4.dp, top = 6.dp))
                val entries = models.catalog.entries(category)
                if (entries.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        Column {
                            entries.forEachIndexed { index, model ->
                                if (index > 0) {
                                    HorizontalDivider(Modifier.padding(start = 62.dp, end = 16.dp))
                                }
                                ModelRow(
                                    model = model,
                                    status = session.modelStatus(model),
                                    modifier = Modifier.fillMaxWidth()
                                        .testTag("local-model-manage-${model.id}")
                                        .clickable { detailId = model.id }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = detail != null, onDismissRequest = { detailId = null }) {
        shownDetail?.let { model ->
            key(model.id) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ModelSheetHeader(model.name) { detailId = null }
                    ModelDetail(
                        model = model,
                        status = session.modelStatus(model),
                        importEnabled = !models.busy,
                        importFolder = {
                            if (detail != null) {
                                detailId = null
                                openFolder()
                            }
                        },
                        changeEnabled = session.canChangeModels,
                        onUse = { if (detail != null && session.activateLocalModel(detail)) detailId = null },
                        onDelete = {
                            if (detail != null) {
                                detailId = null
                                deleteId = detail.id
                            }
                        },
                        deleteEnabled = session.canChangeModels,
                    )
                }
            }
        }
    }
    ModelImportPreview(models, openFolder)
    ModelProgressSheet(session)
    WindowDialog(
        title = stringResource(R.string.local_model_delete),
        summary = confirm?.let {
            stringResource(
                if (models.storage.isReference(it)) R.string.local_model_delete_reference_summary
                else R.string.local_model_delete_summary,
                it.name,
            )
        },
        show = confirm != null,
        onDismissRequest = { deleteId = null },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.assist_cancel), { deleteId = null }, Modifier.weight(1f))
            TextButton(stringResource(R.string.settings_translation_delete_confirm), {
                confirm?.let(session::deleteLocalModel)
                deleteId = null
            }, Modifier.weight(1f).testTag("local-model-delete-confirm"), enabled = session.canChangeModels)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelStorageSummary(models: LocalModelManager) {
    val context = LocalContext.current
    val bytes = models.catalog.categories.associateWith { category ->
        models.catalog.entries(category).sumOf { models.installed[it.id] ?: 0L }
    }
    val total = bytes.values.sum()
    val scheme = MiuixTheme.colorScheme
    val colors = mapOf(
        ModelCategory.Recognition to scheme.primary,
        ModelCategory.Translation to scheme.primary.copy(alpha = .38f),
        ModelCategory.Refinement to scheme.primary.copy(alpha = .68f),
    )
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 18.dp, vertical = 18.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val count = models.installed.size
                Text(
                    if (models.initialized) pluralStringResource(R.plurals.local_model_storage_count, count, count)
                    else stringResource(R.string.local_model_total),
                    fontSize = 13.sp,
                    color = scheme.onSurfaceSecondary,
                )
                Text(
                    if (models.initialized) Formatter.formatFileSize(context, total)
                    else stringResource(R.string.settings_storage_calculating),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("local-model-storage-total"),
                )
            }
            if (models.initialized) {
                Row(
                    Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                        .background(scheme.surfaceContainerHigh),
                ) {
                    for ((category, size) in bytes) if (size > 0) {
                        Box(Modifier.weight(size.toFloat()).fillMaxHeight().background(colors.getValue(category)))
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for ((category, size) in bytes) {
                        ModelLegend(
                            colors.getValue(category),
                            stringResource(category.title),
                            Formatter.formatFileSize(context, size),
                        )
                    }
                }
                val referenced = models.catalog.all.count { models.storage.isReference(it) }
                if (referenced > 0) {
                    ModelNote(stringResource(R.string.local_model_referenced_summary, referenced))
                }
            }
        }
    }
}

@Composable
private fun ModelRowCard(
    model: LocalModel,
    status: ModelStatus,
    onClick: () -> Unit,
    tag: String? = null,
    chevron: Boolean = true,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().then(if (tag == null) Modifier else Modifier.testTag(tag)),
        insideMargin = PaddingValues(0.dp),
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        ModelRow(
            model = model,
            status = status,
            chevron = chevron,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun ModelRow(
    model: LocalModel,
    status: ModelStatus,
    modifier: Modifier = Modifier,
    chevron: Boolean = true,
) {
    val scheme = MiuixTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        ModelIconTile(model.category.icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                model.name,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                modelMetadata(model),
                fontSize = 11.5.sp,
                color = scheme.onSurfaceSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        ModelStatusPill(status)
        if (chevron) {
            Spacer(Modifier.width(2.dp))
            Icon(
                SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp),
                tint = scheme.onSurfaceSecondary.copy(alpha = .6f),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelDetail(
    model: LocalModel,
    status: ModelStatus,
    importEnabled: Boolean,
    importFolder: () -> Unit,
    changeEnabled: Boolean,
    onUse: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    deleteEnabled: Boolean,
) {
    val context = LocalContext.current
    var filesOpen by rememberSaveable(model.id) { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ModelChip(stringResource(model.mode), model.category.icon, accent = true)
            ModelChip(model.precision)
            ModelChip(Formatter.formatFileSize(context, model.bytes))
        }
        ModelStatusPill(status)
    }
    Text(
        stringResource(model.description),
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = MiuixTheme.colorScheme.onSurfaceSecondary,
    )

    ModelSources(model, R.string.local_model_sources)

    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clickable { filesOpen = !filesOpen }
                .testTag("local-model-files-toggle-${model.id}")
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModelIconTile(SayInIcon.File, size = 38.dp, accent = false)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.local_model_files),
                Modifier.weight(1f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Surface(shape = CircleShape, color = MiuixTheme.colorScheme.background) {
                Text(
                    model.files.size.toString(),
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                SayInIcon.ChevronDown.vector, null,
                Modifier.size(16.dp).rotate(if (filesOpen) 180f else 0f),
                tint = MiuixTheme.colorScheme.onSurfaceSecondary,
            )
        }
        AnimatedVisibility(
            visible = filesOpen,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            ModelFileTree(model)
        }
    }

    if (status == ModelStatus.Available) {
        ModelFootnote(SayInIcon.InfoCircle, stringResource(R.string.local_model_folder_hint))
        PrimaryAction(stringResource(R.string.local_model_import), SayInIcon.Folder, importEnabled, importFolder)
    } else {
        if (status == ModelStatus.Installed && onUse != null) {
            PrimaryAction(stringResource(R.string.local_model_use), SayInIcon.Check, changeEnabled, onUse)
        }
        if (onDelete != null) {
            TextButton(
                stringResource(R.string.local_model_delete),
                onDelete,
                Modifier.fillMaxWidth().height(48.dp).testTag("local-model-delete"),
                enabled = deleteEnabled,
                colors = destructiveTextButtonColors(),
            )
        }
    }
}

@Composable
private fun ModelFileTree(model: LocalModel) {
    val scheme = MiuixTheme.colorScheme
    val rows = remember(model) { model.treeRows() }
    Column(
        Modifier.fillMaxWidth()
            .testTag("local-model-files-${model.id}")
            .semantics(mergeDescendants = true) {}
            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        rows.forEach { row ->
            Row(
                Modifier.padding(start = (row.depth * 20).dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    (if (row.folder) SayInIcon.Folder else SayInIcon.File).vector, null,
                    Modifier.size(13.dp),
                    tint = scheme.onSurfaceSecondary.copy(alpha = .8f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    row.label,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    color = scheme.onSurfaceSecondary,
                )
            }
        }
    }
}

@Composable
private fun PrimaryAction(
    text: String,
    icon: SayInIcon,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Button(
        onClick,
        Modifier.fillMaxWidth().height(50.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColorsPrimary(),
    ) {
        Icon(icon.vector, null, Modifier.size(18.dp), tint = scheme.onPrimary)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 15.sp, color = scheme.onPrimary)
    }
}

/** Shared sheet header: a large left-aligned title with an optional close button. */
@Composable
internal fun ModelSheetHeader(title: String, onClose: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            Modifier.weight(1f),
            fontSize = 24.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (onClose != null) {
            Spacer(Modifier.width(10.dp))
            SheetCloseButton(
                onClose,
                stringResource(R.string.local_model_close_result),
                Modifier.testTag("local-model-sheet-close"),
            )
        }
    }
}

@Composable
internal fun ModelIconTile(icon: SayInIcon, size: Dp = 40.dp, accent: Boolean = true) {
    val scheme = MiuixTheme.colorScheme
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * .27f))
            .background(if (accent) scheme.primary.copy(alpha = .10f) else scheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon.vector, null, Modifier.size(size * .52f),
            tint = if (accent) scheme.primary else scheme.onSurfaceSecondary,
        )
    }
}

@Composable
private fun ModelChip(text: String, icon: SayInIcon? = null, accent: Boolean = false) {
    val scheme = MiuixTheme.colorScheme
    Surface(shape = CircleShape, color = scheme.surface) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    icon.vector, null, Modifier.size(14.dp),
                    tint = if (accent) scheme.primary else scheme.onSurfaceSecondary,
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontSize = 12.5.sp, color = scheme.onSurface, maxLines = 1)
        }
    }
}

@Composable
private fun ModelStatusPill(status: ModelStatus) {
    val label = status.label ?: return
    val scheme = MiuixTheme.colorScheme
    val selected = status == ModelStatus.Selected
    Text(
        stringResource(label),
        Modifier.clip(CircleShape)
            .background(if (selected) scheme.primary.copy(alpha = .12f) else scheme.background)
            .then(
                if (selected) Modifier
                else Modifier.border(1.dp, scheme.outline.copy(alpha = .55f), CircleShape),
            )
            .padding(horizontal = 9.dp, vertical = 4.dp),
        fontSize = 11.5.sp,
        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        color = if (selected) scheme.primary else scheme.onSurfaceSecondary,
        maxLines = 1,
    )
}

@Composable
private fun destructiveTextButtonColors() = ButtonDefaults.textButtonColors(
    color = Color.Transparent,
    disabledColor = Color.Transparent,
    textColor = MiuixTheme.colorScheme.error,
    disabledTextColor = MiuixTheme.colorScheme.onSurfaceSecondary.copy(alpha = .45f),
)

@Composable
private fun ModelSources(model: LocalModel, @StringRes title: Int) {
    val context = LocalContext.current
    var linkFailed by remember(model.id) { mutableStateOf(false) }
    val links = remember(model) { model.sources() }
    if (links.isNotEmpty()) {
        ModelSectionLabel(title)
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(vertical = 4.dp)) {
            links.forEachIndexed { index, link ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                BasicComponent(
                    title = stringResource(link.title),
                    summary = stringResource(
                        when {
                            link.url.endsWith(".tar.bz2") -> R.string.local_model_archive_file
                            link.url.endsWith(".gguf") -> R.string.local_model_gguf_file
                            else -> R.string.local_model_file_list
                        },
                    ),
                    modifier = Modifier.testTag("local-model-source-${link.title}"),
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    startAction = {
                        Box(
                            Modifier.size(32.dp).clip(RoundedCornerShape(9.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                link.logo, null, Modifier.size(19.dp),
                                colorFilter = if (link.tintLogo) {
                                    ColorFilter.tint(MiuixTheme.colorScheme.onSurface)
                                } else {
                                    null
                                },
                            )
                        }
                    },
                    endActions = {
                        Icon(
                            SayInIcon.ExternalLink.vector, null, Modifier.size(17.dp),
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    },
                    onClick = { linkFailed = !openSource(context, link.url) },
                )
            }
        }
        if (linkFailed) ModelNote(stringResource(R.string.open_link_unavailable))
    }
}

private fun openSource(context: android.content.Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: ActivityNotFoundException) {
    false
}

@Composable
internal fun rememberModelFolderPicker(models: LocalModelManager): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(models::scanFolder)
    }
    return { if (!models.busy) launcher.launch(null) }
}

@Composable
internal fun modelMetadata(model: LocalModel) = stringResource(
    R.string.local_model_meta, model.precision, Formatter.formatFileSize(LocalContext.current, model.bytes),
)

internal enum class ModelStatus(@StringRes val label: Int?) {
    Loading(null),
    Available(R.string.local_model_not_imported),
    Installed(R.string.local_model_imported),
    Selected(R.string.local_model_selected),
}

internal fun SpeakSession.selectedLocalModel(category: ModelCategory): LocalModel? = when (category) {
    ModelCategory.Recognition -> currentRecognitionModel.takeIf { recognitionInstalled }
    ModelCategory.Translation -> currentTranslationModel.takeIf { translationModelReady }?.let { current ->
        localModels.catalog.translation.firstOrNull { it.id == current.id }
    }
    ModelCategory.Refinement -> selectedRefinementModel
}

private fun SpeakSession.modelStatus(model: LocalModel): ModelStatus = when {
    selectedLocalModel(model.category)?.id == model.id -> ModelStatus.Selected
    model.id in localModels.installed -> ModelStatus.Installed
    localModels.initialized -> ModelStatus.Available
    else -> ModelStatus.Loading
}

/** Selects an imported model in the category that owns it; recognition preparation stays asynchronous. */
internal fun SpeakSession.activateLocalModel(model: LocalModel): Boolean = when (model.category) {
    ModelCategory.Recognition -> selectRecognitionModel(model)
    ModelCategory.Translation -> selectTranslationModel(model.id)
    ModelCategory.Refinement -> selectRefinementModel(model.id)
}

private val ModelCategory.title get() = when (this) {
    ModelCategory.Recognition -> R.string.settings_voice_recognition
    ModelCategory.Translation -> R.string.settings_translation
    ModelCategory.Refinement -> R.string.settings_refinement
}

internal val ModelCategory.icon get() = when (this) {
    ModelCategory.Recognition -> SayInIcon.Microphone
    ModelCategory.Translation -> SayInIcon.Translate
    ModelCategory.Refinement -> SayInIcon.Ai
}

internal val LocalModel.mode get() = when {
    category == ModelCategory.Translation -> R.string.local_model_mode_translation
    category == ModelCategory.Refinement -> R.string.settings_refinement
    id == "x-asr" -> R.string.local_model_mode_live
    id == "r2t2" -> R.string.local_model_mode_preview
    else -> R.string.local_model_mode_batch
}

private data class ModelSource(
    @StringRes val title: Int,
    val logo: ImageVector,
    val url: String,
    val tintLogo: Boolean = false,
)

private fun LocalModel.sources(): List<ModelSource> = buildList {
    archive?.let {
        add(ModelSource(
            R.string.local_model_github_archive,
            KitIcons.Lobe.Github,
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$it",
            tintLogo = true,
        ))
    }
    huggingFacePath?.let {
        add(ModelSource(R.string.local_model_hf, KitIcons.Lobe.HuggingfaceColor, "https://huggingface.co$it"))
        add(ModelSource(R.string.local_model_hf_mirror, KitIcons.Lobe.HuggingfaceColor, "https://hf-mirror.com$it"))
    }
    modelScopePath?.let {
        add(ModelSource(R.string.local_model_scope, KitIcons.Lobe.ModelscopeColor, "https://modelscope.cn/models$it"))
    }
}

private data class ModelTreeRow(val label: String, val depth: Int, val folder: Boolean)

/** Top-level files first, then each folder with its files indented by one level. */
private fun LocalModel.treeRows(): List<ModelTreeRow> = buildList {
    files.filter { '/' !in it.path }.sortedBy { it.path }.forEach { add(ModelTreeRow(it.path, 0, false)) }
    files.filter { '/' in it.path }
        .groupBy { it.path.substringBeforeLast('/') }
        .toSortedMap()
        .forEach { (directory, group) ->
            add(ModelTreeRow("$directory/", 0, true))
            group.sortedBy { it.path }.forEach { add(ModelTreeRow(it.path.substringAfterLast('/'), 1, false)) }
        }
}

@Composable
internal fun ModelNote(text: String) = Text(
    text,
    fontSize = 13.sp,
    lineHeight = 18.sp,
    color = MiuixTheme.colorScheme.onSurfaceSecondary,
)

@Composable
internal fun ModelSectionLabel(@StringRes title: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(title),
        modifier.padding(start = 5.dp),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurfaceSecondary,
    )
}

@Composable
private fun ModelLegend(color: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Spacer(Modifier.width(5.dp))
        Text(
            stringResource(R.string.local_model_legend, label, value),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
        )
    }
}

@Composable
internal fun ModelFootnote(icon: SayInIcon, text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon.vector, null, Modifier.size(14.dp).padding(top = 1.dp), tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 12.sp, lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

internal val LocalModel.description get() = when (id) {
    "qwen35-08b" -> R.string.refinement_qwen_description
    "x-asr" -> R.string.local_model_xasr
    "r2t2" -> R.string.local_model_r2t2
    "qwen-06", "qwen-17" -> R.string.local_model_qwen
    "fun-int8" -> R.string.local_model_fun
    else -> R.string.local_model_hy
}
