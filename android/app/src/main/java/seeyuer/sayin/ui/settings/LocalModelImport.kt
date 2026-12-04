package seeyuer.sayin.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.AnimatedCheckMark
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import seeyuer.sayin.models.*
import seeyuer.sayin.ui.AppSheetInsideMargin
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.plainTextButtonColors
import seeyuer.sayin.ui.rememberLastNonNull
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** Folder scan result: choose which models to import and how the files are installed. */
@Composable
internal fun ModelImportPreview(models: LocalModelManager, chooseAgain: () -> Unit) {
    val scan = models.scan
    val retainedScan = rememberLastNonNull(scan)
    val shownScan = scan ?: retainedScan
    val scanGeneration = models.scanGeneration
    val context = LocalContext.current
    var allFilesAccess by remember { mutableStateOf(hasAllFilesAccess()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allFilesAccess = hasAllFilesAccess()
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = scan != null, onDismissRequest = models::dismissScan) {
        shownScan?.let { result ->
            val candidates = result.candidates
            var selectedIds by remember(result, scanGeneration) {
                mutableStateOf(candidates.map { it.model.id }.toSet())
            }
            var preferReference by rememberSaveable(result, scanGeneration) { mutableStateOf(false) }
            val selected = candidates.filter { it.model.id in selectedIds }
            val canReference = selected.isNotEmpty() && selected.all { it.sourceDirectory != null }
            val reference = preferReference && canReference
            LaunchedEffect(canReference) { if (!canReference) preferReference = false }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ModelSheetHeader(
                    title = if (candidates.isEmpty()) stringResource(R.string.local_model_scan_title)
                    else pluralStringResource(R.plurals.local_model_scan_found, candidates.size, candidates.size),
                    onClose = models::dismissScan,
                )
                if (candidates.isEmpty()) {
                    if (result.installed.isEmpty() && result.duplicates.isEmpty() && result.problems.isEmpty()) {
                        ModelNote(stringResource(R.string.local_model_unsupported))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        candidates.forEach { candidate ->
                            val id = candidate.model.id
                            ImportCandidateRow(
                                model = candidate.model,
                                selected = id in selectedIds,
                                onToggle = {
                                    selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                                },
                            )
                        }
                    }
                }
                OtherScanRows(result)
                if (candidates.isEmpty()) {
                    TextButton(
                        stringResource(R.string.local_model_choose_again),
                        onClick = {
                            models.dismissScan()
                            chooseAgain()
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = plainTextButtonColors(),
                    )
                } else {
                    val count = selected.size
                    val size = Formatter.formatFileSize(context, selected.sumOf { it.model.bytes })
                        .replace(' ', '\u00A0')
                    ImportModeSection(
                        reference = reference,
                        canReference = canReference,
                        copyCost = stringResource(R.string.local_model_mode_copy_cost, size),
                        onSelect = { preferReference = it },
                    )
                    if (reference && canReference && !allFilesAccess) {
                        ModelNote(stringResource(R.string.local_model_reference_permission))
                        TextButton(
                            stringResource(R.string.local_model_grant_all_files),
                            onClick = { openAllFilesSettings(context, permissionLauncher) },
                            modifier = Modifier.fillMaxWidth().height(44.dp).testTag("local-model-all-files"),
                            colors = plainTextButtonColors(),
                        )
                    }
                    val canImport = scan != null && count > 0 && !models.busy &&
                        (!reference || allFilesAccess)
                    Button(
                        onClick = {
                            if (canImport && models.scan === result) {
                                models.importScanned(
                                    if (reference) ModelImportMode.Reference else ModelImportMode.Copy,
                                    selectedIds,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("local-model-commit"),
                        enabled = canImport,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            when {
                                count == 0 -> stringResource(R.string.local_model_choose_models)
                                reference -> pluralStringResource(R.plurals.local_model_reference_count, count, count, size)
                                else -> pluralStringResource(R.plurals.local_model_import_count, count, count, size)
                            },
                            fontSize = 15.sp,
                            color = MiuixTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportCandidateRow(model: LocalModel, selected: Boolean, onToggle: () -> Unit) {
    Card(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().testTag("local-model-candidate-${model.id}")
            .semantics { this.selected = selected },
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ModelIconTile(model.category.icon)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(model.name, fontSize = 15.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(modelMetadata(model), fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            }
            Spacer(Modifier.width(8.dp))
            AnimatedCheckMark(checked = selected)
        }
    }
}

@Composable
private fun ImportModeSection(
    reference: Boolean,
    canReference: Boolean,
    copyCost: String,
    onSelect: (Boolean) -> Unit,
) {
    ModelSectionLabel(R.string.local_model_storage_mode)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ImportModeRow(
            selected = !reference,
            enabled = true,
            icon = VoiceLinkIcon.Copy,
            title = stringResource(R.string.local_model_import_mode_copy),
            description = stringResource(R.string.local_model_mode_copy_description),
            cost = copyCost,
            modifier = Modifier.testTag("local-model-mode-copy"),
            onClick = { onSelect(false) },
        )
        ImportModeRow(
            selected = reference,
            enabled = canReference,
            icon = VoiceLinkIcon.Folder,
            title = stringResource(R.string.local_model_import_mode_reference),
            description = stringResource(
                if (canReference) R.string.local_model_mode_reference_description
                else R.string.local_model_reference_unavailable,
            ),
            cost = if (canReference) stringResource(R.string.local_model_mode_reference_cost) else null,
            modifier = Modifier.testTag("local-model-mode-reference"),
            onClick = { onSelect(true) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportModeRow(
    selected: Boolean,
    enabled: Boolean,
    icon: VoiceLinkIcon,
    title: String,
    description: String,
    cost: String?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().semantics { this.selected = selected },
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = scheme.surface,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) scheme.primary else scheme.outline,
        ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModelIconTile(icon, size = 36.dp, accent = selected)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (enabled) scheme.onSurface else scheme.onSurfaceSecondary,
                    )
                    if (cost != null) {
                        val costBackground = scheme.primary.copy(alpha = .15f).compositeOver(scheme.surface)
                        Text(
                            cost,
                            Modifier.background(costBackground, RoundedCornerShape(6.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                    }
                }
                Text(
                    description,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = scheme.onSurfaceSecondary,
                )
            }
            Spacer(Modifier.width(8.dp))
            AnimatedCheckMark(checked = selected, enabled = enabled)
        }
    }
}

@Composable
private fun OtherScanRows(result: ModelScan) {
    val context = LocalContext.current
    val rows = buildList {
        result.installed.forEach { add(ScanRow(it, R.string.local_model_already_installed, VoiceLinkIcon.Check)) }
        result.duplicates.forEach { add(ScanRow(it, R.string.local_model_duplicate, VoiceLinkIcon.Copy)) }
        result.problems.forEach { problem ->
            add(ScanRow(
                problem.model,
                R.string.local_model_invalid_files,
                VoiceLinkIcon.Alert,
                problem.files.joinToString("\n"),
            ))
        }
    }
    if (rows.isEmpty()) return
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 2.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                ModelIconTile(row.icon, size = 34.dp, accent = false)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(row.model.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(row.reason),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    )
                    row.detail?.let {
                        Text(
                            it,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary.copy(alpha = .8f),
                        )
                    }
                }
                Text(
                    Formatter.formatFileSize(context, row.model.bytes),
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
            }
        }
    }
}

private data class ScanRow(
    val model: LocalModel,
    val reason: Int,
    val icon: VoiceLinkIcon,
    val detail: String? = null,
)

private fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

private fun openAllFilesSettings(context: Context, launcher: androidx.activity.result.ActivityResultLauncher<Intent>) {
    val direct = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )
    runCatching { launcher.launch(direct) }
        .onFailure { launcher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
}

private sealed interface ImportProgressDisplay {
    data object Scanning : ImportProgressDisplay
    data class Copying(val progress: ModelCopyProgress) : ImportProgressDisplay
    data object Deleting : ImportProgressDisplay
}

@Composable
internal fun ModelProgressSheet(session: SpeakSession) {
    val models = session.localModels
    val progress = models.progress
    val display = when {
        models.scanning -> ImportProgressDisplay.Scanning
        progress != null -> ImportProgressDisplay.Copying(progress)
        models.deleting != null -> ImportProgressDisplay.Deleting
        else -> null
    }
    val shown = rememberLastNonNull(display)
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = display != null, allowDismiss = false) {
        shown?.let { state ->
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    when (state) {
                        ImportProgressDisplay.Scanning -> stringResource(R.string.local_model_scanning_title)
                        is ImportProgressDisplay.Copying -> stringResource(R.string.local_model_importing_title)
                        ImportProgressDisplay.Deleting -> stringResource(R.string.settings_translation_deleting)
                    },
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                when (state) {
                    ImportProgressDisplay.Scanning -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        ModelNote(stringResource(R.string.local_model_scanning))
                    }
                    is ImportProgressDisplay.Copying -> ImportProgress(state.progress)
                    ImportProgressDisplay.Deleting -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (state != ImportProgressDisplay.Deleting) {
                    TextButton(
                        stringResource(
                            if (state == ImportProgressDisplay.Scanning) R.string.assist_cancel
                            else R.string.local_model_cancel_import,
                        ),
                        onClick = models::cancelImport,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        enabled = display != null &&
                            (state !is ImportProgressDisplay.Copying || !state.progress.publishing),
                        colors = plainTextButtonColors(),
                    )
                }
            }
        }
    }
    ModelImportSuccessSheet(session)
    ModelOperationProblemSheet(models)
}

@Composable
private fun ImportProgress(progress: ModelCopyProgress) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    val fraction = (progress.copied.toDouble() / progress.model.bytes).toFloat().coerceIn(0f, 1f)
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ModelIconTile(progress.model.category.icon)
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(progress.model.name, fontSize = 15.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(progress.model.precision, fontSize = 11.5.sp, color = scheme.onSurfaceSecondary)
            }
        }
    }
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            stringResource(R.string.local_model_progress_percent, (fraction * 100).toInt()),
            Modifier.weight(1f),
            fontSize = 36.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            stringResource(
                R.string.local_model_progress_bytes,
                Formatter.formatFileSize(context, progress.copied),
                Formatter.formatFileSize(context, progress.model.bytes),
            ),
            fontSize = 13.sp,
            color = scheme.onSurfaceSecondary,
        )
    }
    LinearProgressIndicator(Modifier.fillMaxWidth(), fraction, height = 8.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val steps = if (progress.reference) {
            listOf(R.string.local_model_step_verify, R.string.local_model_step_save)
        } else {
            listOf(R.string.local_model_step_copy, R.string.local_model_step_save)
        }
        val activeIndex = if (progress.publishing) 1 else 0
        steps.forEachIndexed { index, step ->
            ImportStep(
                stringResource(step),
                when {
                    index < activeIndex -> ImportStepState.Done
                    index == activeIndex -> ImportStepState.Active
                    else -> ImportStepState.Pending
                },
            )
        }
    }
}

private enum class ImportStepState { Done, Active, Pending }

@Composable
private fun ImportStep(label: String, state: ImportStepState) {
    val scheme = MiuixTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (state) {
            ImportStepState.Done -> Icon(VoiceLinkIcon.Check.vector, null, Modifier.size(14.dp), tint = scheme.primary)
            ImportStepState.Active -> Box(Modifier.size(8.dp).clip(CircleShape).background(scheme.primary))
            ImportStepState.Pending -> Box(
                Modifier.size(8.dp).clip(CircleShape).border(1.dp, scheme.outline, CircleShape),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            fontSize = 12.5.sp,
            fontWeight = if (state == ImportStepState.Active) FontWeight.Medium else FontWeight.Normal,
            color = if (state == ImportStepState.Active) scheme.onSurface else scheme.onSurfaceSecondary,
        )
    }
}

@Composable
private fun ModelImportSuccessSheet(session: SpeakSession) {
    val models = session.localModels
    val importResult = models.importResult
    val shownResult = rememberLastNonNull(importResult)
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = importResult != null, onDismissRequest = models::consumeImportResult) {
        shownResult?.let { result ->
            val single = result.models.singleOrNull()
            val title = single?.let { stringResource(R.string.local_model_imported_title, it.name) }
                ?: pluralStringResource(R.plurals.local_model_import_complete, result.models.size, result.models.size)
            val meta = if (single != null) {
                stringResource(R.string.local_model_meta, modelMetadata(single), stringResource(R.string.local_model_verified))
            } else {
                stringResource(
                    R.string.local_model_meta,
                    stringResource(
                        R.string.local_model_imported_total,
                        Formatter.formatFileSize(context, result.models.sumOf { it.bytes }),
                    ),
                    stringResource(R.string.local_model_verified),
                )
            }
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(scheme.primary.copy(alpha = .10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VoiceLinkIcon.Check.vector, null, Modifier.size(34.dp), tint = scheme.primary)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    meta,
                    fontSize = 13.sp,
                    color = scheme.onSurfaceSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                if (single != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (importResult != null) models.consumeImportResult() },
                            modifier = Modifier.weight(1f).height(50.dp),
                            colors = ButtonDefaults.buttonColors(
                                color = scheme.outline,
                                contentColor = scheme.onSurface,
                            ),
                        ) {
                            Text(stringResource(R.string.local_model_done), fontSize = 15.sp, color = scheme.onSurface)
                        }
                        Button(
                            onClick = {
                                if (importResult != null) {
                                    session.activateLocalModel(single)
                                    models.consumeImportResult()
                                }
                            },
                            modifier = Modifier.weight(1.5f).height(50.dp).testTag("local-model-success-use"),
                            enabled = importResult != null && session.canChangeModels,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text(stringResource(R.string.local_model_use), fontSize = 15.sp, color = scheme.onPrimary)
                        }
                    }
                } else {
                    Button(
                        onClick = { if (importResult != null) models.consumeImportResult() },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(stringResource(R.string.local_model_done), fontSize = 15.sp, color = scheme.onPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelOperationProblemSheet(models: LocalModelManager) {
    val problems = models.problems.takeIf { it.isNotEmpty() }
    val shownProblems = rememberLastNonNull(problems)
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        show = !models.busy && problems != null,
        onDismissRequest = models::dismissProblems,
    ) {
        shownProblems?.let { list ->
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ModelSheetHeader(stringResource(R.string.local_model_operation_failed), onClose = models::dismissProblems)
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                    list.forEachIndexed { index, problem ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 2.dp))
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            ModelIconTile(VoiceLinkIcon.Alert, size = 34.dp, accent = false)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                problem.model?.let {
                                    Text(it.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    stringResource(
                                        when (problem.error) {
                                            ModelOperationError.ReadFolder -> R.string.local_model_read_error
                                            ModelOperationError.Space -> R.string.local_model_space_error
                                            ModelOperationError.Integrity -> R.string.local_model_integrity_error
                                            ModelOperationError.Copy -> R.string.local_model_copy_error
                                            ModelOperationError.Reference -> R.string.local_model_reference_error
                                            ModelOperationError.Delete -> R.string.settings_translation_delete_failed
                                        },
                                    ),
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                                )
                            }
                        }
                    }
                }
                TextButton(
                    stringResource(R.string.local_model_close_result),
                    onClick = models::dismissProblems,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = plainTextButtonColors(),
                )
            }
        }
    }
}
