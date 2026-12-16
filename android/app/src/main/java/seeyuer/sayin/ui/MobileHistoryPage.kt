package seeyuer.sayin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.miuix.component.LocalToastHostState
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastHostState
import seeyuer.miuix.component.ToastTone
import seeyuer.sayin.data.OutboxKey
import seeyuer.sayin.data.*
import seeyuer.miuix.component.SegmentSelector
import seeyuer.miuix.component.SegmentedPageContent
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.menu.WindowIconDropdownMenu
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private enum class HistoryFilter(val label: Int) {
    All(R.string.history_all), Submitted(R.string.history_submitted), Review(R.string.history_attention);

    fun matches(item: OutboxItem): Boolean = when (this) {
        All -> true
        Submitted -> item.state == "injected"
        Review -> item.state in setOf("saved", "uploading", "accepted", "held", "executing", "review", "uncertain", "failed")
    }
}

private enum class HistoryDateFilter(val label: Int) {
    All(R.string.history_date_all), Today(R.string.history_date_today),
    Week(R.string.history_date_week), Month(R.string.history_date_month);

    fun cutoff(now: Long, zone: ZoneId): Long = when (this) {
        All -> Long.MIN_VALUE
        Today -> LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        Week -> now - 7L * 24 * 60 * 60 * 1000
        Month -> now - 30L * 24 * 60 * 60 * 1000
    }
}

private data class PendingExport(val name: String, val bytes: ByteArray)

@Composable
internal fun MobileHistoryPage(
    state: ClientState,
    action: (OutboxKey, String) -> Unit,
    loadImage: suspend (OutboxKey, Int) -> Bitmap? = { _, _ -> null },
    onHideHistory: (List<OutboxKey>) -> Unit = {},
    onCleanupHistory: (Long) -> Unit = {},
    kind: String? = null,
    onDetailVisibility: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val toasts = LocalToastHostState.current
    val scope = rememberCoroutineScope()
    var search by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var filter by remember { mutableStateOf(HistoryFilter.All) }
    var appFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var dateFilter by rememberSaveable { mutableStateOf(HistoryDateFilter.All) }
    var management by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<OutboxKey>>(emptySet()) }
    var detailKey by remember { mutableStateOf<OutboxKey?>(null) }
    var deleteKey by remember { mutableStateOf<OutboxKey?>(null) }
    var filterOpen by remember { mutableStateOf(false) }
    var draftDate by remember { mutableStateOf(HistoryDateFilter.All) }
    var draftApp by remember { mutableStateOf<String?>(null) }
    var exportOpen by remember { mutableStateOf(false) }
    var encryptedOpen by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf(false) }
    var cleanupOpen by remember { mutableStateOf(false) }
    var cleanupDays by remember { mutableIntStateOf(30) }
    var batchConfirm by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<PendingExport?>(null) }
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0]
    val dateFormat = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    val timeFormat = remember(locale) { DateFormat.getTimeInstance(DateFormat.SHORT, locale) }
    val zone = ZoneId.systemDefault()
    val now = System.currentTimeMillis()
    val visibleHistory = remember(state.history, kind) {
        state.history.filter { !it.historyHidden && (kind == null || it.kind == kind) }
    }
    val appNames = remember(visibleHistory, state.historyApplications) {
        visibleHistory
            .mapNotNull { state.historyApplications[it.key]?.name?.takeIf(String::isNotBlank) }
            .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
    LaunchedEffect(appNames) {
        if (appFilter != null && appFilter !in appNames) appFilter = null
    }
    fun filtered(app: String?, date: HistoryDateFilter, query: String): List<OutboxItem> {
        val cutoff = date.cutoff(now, zone)
        return visibleHistory.filter { item ->
            (app == null || state.historyApplications[item.key]?.name == app) &&
                item.createdAt >= cutoff &&
                (query.isBlank() || (state.historyText[item.key].orEmpty() + " " +
                    state.historyApplications[item.key]?.name.orEmpty() + " " + item.id)
                    .contains(query.trim(), ignoreCase = true))
        }
    }
    val matching = remember(appFilter, dateFilter, search.text, visibleHistory, state.historyApplications, state.historyText) {
        filtered(appFilter, dateFilter, search.text)
    }
    val rows = remember(matching, filter) { matching.filter(filter::matches) }
    val reviewCount = remember(matching) { matching.count(HistoryFilter.Review::matches) }
    val visibleKeys = remember(rows) { rows.map { it.key }.toSet() }
    LaunchedEffect(visibleKeys) { selected = selected.intersect(visibleKeys) }
    val listStates = rememberSaveableStateHolder()
    val today = LocalDate.now(zone)
    val activeFilterCount = (if (dateFilter == HistoryDateFilter.All) 0 else 1) + if (appFilter != null) 1 else 0
    fun record(item: OutboxItem) = HistoryExportRecord(
        id = item.id, createdAt = item.createdAt, state = item.state, kind = item.kind,
        application = state.historyApplications[item.key]?.name,
        text = state.historyText[item.key].takeIf { item.kind == "text" },
        imageWidth = state.historyImages[item.key]?.width,
        imageHeight = state.historyImages[item.key]?.height,
        imageBytes = state.historyImages[item.key]?.bytes,
    )
    fun exportRecords() = rows.map(::record)
    fun stamp(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    fun startExport(name: String, content: ByteArray) {
        pendingExport = PendingExport(name, content)
    }
    val markdownExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        writeExport(context, scope, toasts, uri, pendingExport)
    }
    val jsonExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeExport(context, scope, toasts, uri, pendingExport)
    }
    val backupExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        writeExport(context, scope, toasts, uri, pendingExport)
    }
    fun openFilterSheet() {
        draftDate = dateFilter
        draftApp = appFilter
        filterOpen = true
    }
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background)) {
        if (kind == null) SmallTopAppBar(
            title = "",
            modifier = Modifier.fillMaxWidth(),
            navigationIcon = {
                Text(stringResource(R.string.nav_history), fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            },
            actions = {
                Text(stringResource(R.string.history_count, rows.size), fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary)
                Spacer(Modifier.width(4.dp))
                HistoryTopMenu(
                    enabled = rows.isNotEmpty(),
                    cleanupEnabled = state.history.any { !it.historyHidden },
                    onManage = { management = true; selected = emptySet() },
                    onExport = { exportOpen = true },
                    onCleanup = { cleanupDays = 30; cleanupOpen = true },
                )
            },
            navigationIconPadding = 20.dp,
            actionIconPadding = 12.dp,
            defaultWindowInsetsPadding = false,
            color = colors.background,
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    HistorySearchField(
                        value = search,
                        onValueChange = { search = it },
                        filterCount = activeFilterCount,
                        management = management,
                        onFilter = ::openFilterSheet,
                    )
                }
                if (kind != null && !management) {
                    HistoryTopMenu(
                        enabled = rows.isNotEmpty(),
                        cleanupEnabled = false,
                        onManage = { management = true; selected = emptySet() },
                        onExport = { exportOpen = true },
                        onCleanup = null,
                    )
                }
            }
            if (management) {
                HistoryBatchBar(
                    selected = selected.size,
                    total = visibleKeys.size,
                    onSelectAll = {
                        selected = if (selected.size == visibleKeys.size && visibleKeys.isNotEmpty()) emptySet() else visibleKeys
                    },
                    onDelete = { if (selected.isNotEmpty()) batchConfirm = true },
                    onDone = { management = false; selected = emptySet() },
                )
            } else {
                HistoryStatusTabs(filter, reviewCount) { filter = it }
            }
            if (!management && activeFilterCount > 0) {
                HistoryActiveFilters(
                    date = dateFilter.takeIf { it != HistoryDateFilter.All },
                    app = appFilter,
                    onRemoveDate = { dateFilter = HistoryDateFilter.All },
                    onRemoveApp = { appFilter = null },
                    onClear = { dateFilter = HistoryDateFilter.All; appFilter = null },
                )
            }
        }
        SegmentedPageContent(HistoryFilter.entries, filter, Modifier.weight(1f)) { visibleFilter ->
            val pageRows = if (visibleFilter == filter) rows else remember(matching, visibleFilter) {
                matching.filter(visibleFilter::matches)
            }
            val groups = remember(pageRows, zone) {
                pageRows.groupBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }
            }
            listStates.SaveableStateProvider(visibleFilter.name) {
                LazyColumn(Modifier.fillMaxSize().testTag("history-list"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (pageRows.isEmpty()) item("empty") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(SayInIcon.History.vector, null, Modifier.size(40.dp))
                            Text(stringResource(if (visibleHistory.isEmpty()) R.string.mobile_history_empty else R.string.history_no_results))
                        }
                    }
                    groups.forEach { (day, entries) ->
                        item("day-$day") {
                            Row(Modifier.fillMaxWidth().padding(top = 6.dp, start = 8.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(when (day) {
                                    today -> stringResource(R.string.history_today)
                                    today.minusDays(1) -> stringResource(R.string.history_yesterday)
                                    else -> dateFormat.format(Date(entries.first().createdAt))
                                }, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceSecondary)
                                Text(stringResource(R.string.history_count, entries.size), fontSize = 12.sp, color = colors.onSurfaceSecondary)
                            }
                        }
                        items(entries, key = { "${it.hostId}/${it.deviceId}/${it.id}" }) { item ->
                            HistoryCard(item, state, timeFormat.format(Date(item.createdAt)), loadImage,
                                onDetails = { detailKey = item.key }, onDelete = { deleteKey = item.key }, action = action,
                                management = management, selected = item.key in selected,
                                onSelected = { checked -> selected = if (checked) selected + item.key else selected - item.key })
                        }
                    }
                    item("storage") { Caption(stringResource(R.string.history_local_storage)) }
                }
            }
        }
    }
    val detail = state.history.firstOrNull { it.key == detailKey && !it.historyHidden }
    val detailVisibility by rememberUpdatedState(onDetailVisibility)
    SideEffect { detailVisibility(detail != null) }
    DisposableEffect(Unit) { onDispose { detailVisibility(false) } }
    HistoryDetails(detail, state, loadImage, action, onDismiss = { detailKey = null })
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = deleteKey != null, onDismissRequest = { deleteKey = null }) {
        if (deleteKey != null) Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.history_delete), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.history_delete_help))
            ConfirmCancelButtons(
                confirm = stringResource(R.string.history_confirm),
                onConfirm = { deleteKey?.let { action(it, "delete") }; deleteKey = null; detailKey = null },
                onCancel = { deleteKey = null },
                confirmTag = "history-confirm-delete",
            )
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = filterOpen, onDismissRequest = { filterOpen = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 680.dp)
            .verticalScroll(rememberScrollState()).padding(vertical = 8.dp)
            .testTag("history-filter-sheet"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.history_filter_title), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                SheetCloseButton({ filterOpen = false }, stringResource(R.string.assist_cancel))
            }
            Text(stringResource(R.string.history_filter_help), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            Text(stringResource(R.string.history_filter_date), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurfaceSecondary)
            val dates = HistoryDateFilter.entries
            TabRowWithContour(
                tabs = dates.map { stringResource(it.label) },
                selectedTabIndex = dates.indexOf(draftDate).coerceAtLeast(0),
                onTabSelected = { draftDate = dates[it] },
                modifier = Modifier.fillMaxWidth().testTag("history-date-tabs"),
                colors = historyTabColors(track = true),
                height = 42.dp,
                cornerRadius = 10.dp,
            )
            Text(stringResource(R.string.history_filter_app), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurfaceSecondary)
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                Column {
                    val apps = listOf<String?>(null) + appNames
                    apps.forEachIndexed { index, app ->
                        Row(Modifier.fillMaxWidth().clickable { draftApp = app }
                            .testTag("history-app-${app ?: "all"}")
                            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (app != null) {
                                val icon = state.historyApplications.values.firstOrNull { it.name == app }?.icon
                                if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(20.dp), contentScale = ContentScale.Fit)
                                else Icon(SayInIcon.Computer.vector, null, Modifier.size(18.dp),
                                    tint = MiuixTheme.colorScheme.onSurfaceSecondary)
                                Spacer(Modifier.width(9.dp))
                            } else {
                                Spacer(Modifier.width(29.dp))
                            }
                            Text(app ?: stringResource(R.string.history_app_all), Modifier.weight(1f), fontSize = 14.sp)
                            RadioButton(selected = draftApp == app, onClick = null, modifier = Modifier.size(26.dp))
                        }
                        if (index != apps.lastIndex) HorizontalDivider(Modifier.padding(start = 16.dp))
                    }
                }
            }
            val draftCount = filtered(draftApp, draftDate, search.text).count(filter::matches)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(stringResource(R.string.history_filter_reset), onClick = {
                    draftDate = HistoryDateFilter.All; draftApp = null
                }, modifier = Modifier.weight(1f), minHeight = 48.dp, colors = plainTextButtonColors())
                Button(onClick = {
                    dateFilter = draftDate; appFilter = draftApp; filterOpen = false
                }, modifier = Modifier.weight(2f).testTag("history-filter-apply"), minHeight = 48.dp,
                    cornerRadius = 14.dp, colors = ButtonDefaults.buttonColorsPrimary()) {
                    Text(stringResource(R.string.history_filter_apply, draftCount))
                }
            }
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = exportOpen, onDismissRequest = { exportOpen = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.history_export_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.history_export_help), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            Action(R.string.history_export_markdown, primary = true) {
                startExport("sayin-history-${stamp()}.md", HistoryExport.markdown(exportRecords()).toByteArray())
                exportOpen = false; markdownExport.launch(pendingExport!!.name)
            }
            Action(R.string.history_export_json) {
                startExport("sayin-history-${stamp()}.json", HistoryExport.json(exportRecords()).toByteArray())
                exportOpen = false; jsonExport.launch(pendingExport!!.name)
            }
            Action(R.string.history_export_encrypted) {
                exportOpen = false; passphrase = ""; passphraseError = false; encryptedOpen = true
            }
            TextButton(stringResource(R.string.assist_cancel), onClick = { exportOpen = false }, minHeight = 48.dp)
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = encryptedOpen, onDismissRequest = { encryptedOpen = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.history_export_encrypted_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.history_export_encrypted_help), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            TextField(passphrase, { passphrase = it; passphraseError = false }, Modifier.fillMaxWidth().testTag("history-passphrase"),
                label = stringResource(R.string.history_export_passphrase), singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (passphraseError) Text(stringResource(R.string.history_export_passphrase_short), fontSize = 13.sp,
                color = MiuixTheme.colorScheme.error)
            Action(R.string.history_export_encrypted_start, primary = true) {
                if (passphrase.length < 8) { passphraseError = true; return@Action }
                val records = exportRecords()
                scope.launch {
                    val secret = passphrase.toCharArray()
                    val content = try {
                        withContext(Dispatchers.Default) {
                            HistoryExport.encrypted(HistoryExport.json(records).toByteArray(), secret)
                        }
                    } finally {
                        secret.fill('\u0000')
                        passphrase = ""
                    }
                    startExport("sayin-history-${stamp()}.sayinbackup", content)
                    encryptedOpen = false
                    backupExport.launch(pendingExport!!.name)
                }
            }
            TextButton(stringResource(R.string.assist_cancel), onClick = { encryptedOpen = false }, minHeight = 48.dp)
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = batchConfirm, onDismissRequest = { batchConfirm = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.history_delete_selected_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.history_delete_multiple_help, selected.size))
            ConfirmCancelButtons(
                confirm = stringResource(R.string.history_confirm),
                onConfirm = {
                    onHideHistory(selected.toList())
                    batchConfirm = false; management = false; selected = emptySet()
                },
                onCancel = { batchConfirm = false },
                confirmTag = "history-confirm-delete",
            )
        }
    }
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = cleanupOpen, onDismissRequest = { cleanupOpen = false }) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.history_cleanup_title), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                SheetCloseButton({ cleanupOpen = false }, stringResource(R.string.assist_cancel))
            }
            Text(stringResource(R.string.history_cleanup_help), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                Column {
                    val options = listOf(
                        7 to R.string.history_cleanup_week,
                        30 to R.string.history_cleanup_month,
                        90 to R.string.history_cleanup_quarter,
                        0 to R.string.history_cleanup_all,
                    )
                    options.forEachIndexed { index, (days, label) ->
                        Row(Modifier.fillMaxWidth().clickable { cleanupDays = days }
                            .testTag("history-cleanup-$days")
                            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(label), Modifier.weight(1f), fontSize = 14.sp)
                            RadioButton(selected = cleanupDays == days, onClick = null, modifier = Modifier.size(26.dp))
                        }
                        if (index != options.lastIndex) HorizontalDivider(Modifier.padding(start = 16.dp))
                    }
                }
            }
            ConfirmCancelButtons(
                confirm = stringResource(R.string.history_cleanup_confirm),
                onConfirm = {
                    val cutoff = if (cleanupDays == 0) now + 1 else now - cleanupDays * 24L * 60 * 60 * 1000
                    onCleanupHistory(cutoff)
                    cleanupOpen = false
                },
                onCancel = { cleanupOpen = false },
                confirmTag = "history-cleanup-confirm",
            )
        }
    }
}

@Composable
private fun HistorySearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    filterCount: Int,
    management: Boolean,
    onFilter: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().testTag("history-search"),
        label = stringResource(R.string.history_search),
        useLabelAsPlaceholder = true,
        cornerRadius = 28.dp,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = colors.surface,
            labelColor = colors.onSurfaceSecondary.copy(alpha = .88f).compositeOver(colors.surface),
        ),
        leadingIcon = {
            Icon(
                SayInIcon.Search.vector, null,
                Modifier.padding(start = 12.dp, end = 8.dp).size(19.dp),
                tint = colors.onSurfaceSecondary,
            )
        },
        singleLine = true,
        trailingIcon = {
            Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (value.text.isNotEmpty()) IconButton({ onValueChange(TextFieldValue()) }, Modifier.size(40.dp).testTag("history-clear-search")) {
                    Icon(SayInIcon.Close.vector, stringResource(R.string.history_clear_search), Modifier.size(17.dp))
                }
                if (!management) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    IconButton({ onFilter() }, Modifier.fillMaxSize().testTag("history-filter-open")) {
                        Box(Modifier.size(36.dp).background(MiuixTheme.colorScheme.surfaceContainerHigh, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(SayInIcon.Filter.vector, stringResource(R.string.history_filter), Modifier.size(18.dp),
                                tint = if (filterCount > 0) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface)
                        }
                    }
                    if (filterCount > 0) Box(Modifier.align(Alignment.TopEnd).size(16.dp)
                        .clip(CircleShape).background(MiuixTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                        Text(filterCount.toString(), color = MiuixTheme.colorScheme.onPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
    )
}

@Composable
private fun HistoryStatusTabs(selected: HistoryFilter, reviewCount: Int, onSelected: (HistoryFilter) -> Unit) {
    SegmentSelector(
        options = HistoryFilter.entries,
        selected = selected,
        onSelect = onSelected,
        label = { filter ->
            val label = stringResource(filter.label)
            if (filter == HistoryFilter.Review && reviewCount > 0) stringResource(R.string.history_attention_count, label, reviewCount)
            else label
        },
        modifier = Modifier.testTag("history-status-tabs"),
    )
}

@Composable
private fun HistoryBatchBar(
    selected: Int,
    total: Int,
    onSelectAll: () -> Unit,
    onDelete: () -> Unit,
    onDone: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp))
        .background(MiuixTheme.colorScheme.primary).padding(start = 14.dp, end = 8.dp)
        .testTag("history-batch-bar"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.history_selected_count, selected), Modifier.weight(1f),
            color = MiuixTheme.colorScheme.onPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        TextButton(stringResource(if (selected == total && total > 0) R.string.history_select_none else R.string.history_select_all),
            onClick = onSelectAll, minHeight = 36.dp, colors = historyBatchTextColors(),
            modifier = Modifier.testTag("history-select-all"))
        TextButton(stringResource(R.string.history_delete_selected, selected), onClick = onDelete,
            enabled = selected > 0, minHeight = 36.dp, colors = historyBatchTextColors(),
            modifier = Modifier.testTag("history-delete-selected"))
        TextButton(stringResource(R.string.history_manage_cancel), onClick = onDone,
            minHeight = 36.dp, colors = historyBatchTextColors(),
            modifier = Modifier.testTag("history-batch-done"))
    }
}

@Composable
private fun HistoryActiveFilters(
    date: HistoryDateFilter?,
    app: String?,
    onRemoveDate: () -> Unit,
    onRemoveApp: () -> Unit,
    onClear: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        date?.let {
            ActiveFilterChip(stringResource(it.label), "history-active-date", onRemoveDate)
        }
        app?.let {
            ActiveFilterChip(it, "history-active-app", onRemoveApp)
        }
        TextButton(stringResource(R.string.history_filter_clear), onClick = onClear, minHeight = 32.dp,
            colors = plainTextButtonColors(), modifier = Modifier.testTag("history-clear-filters"))
    }
}

@Composable
private fun ActiveFilterChip(label: String, tag: String, onRemove: () -> Unit) {
    Row(Modifier.height(32.dp).clip(CircleShape).background(MiuixTheme.colorScheme.surfaceContainerHigh)
        .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = .45f), CircleShape)
        .clickable(onClick = onRemove).padding(start = 12.dp, end = 8.dp)
        .testTag(tag), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        Icon(SayInIcon.Close.vector, stringResource(R.string.history_filter_remove, label), Modifier.size(13.dp),
            tint = MiuixTheme.colorScheme.onSurfaceSecondary)
    }
}

@Composable
private fun HistoryTopMenu(
    enabled: Boolean,
    cleanupEnabled: Boolean,
    onManage: () -> Unit,
    onExport: () -> Unit,
    onCleanup: (() -> Unit)?,
) {
    val colors = DropdownDefaults.dropdownColors(
        selectedContentColor = MiuixTheme.colorScheme.error,
        selectedSummaryColor = MiuixTheme.colorScheme.error,
        selectedContainerColor = MiuixTheme.colorScheme.error.copy(alpha = .08f),
        selectedIndicatorColor = Color.Transparent,
    )
    val entry = DropdownEntry(listOfNotNull(
        DropdownItem(
            text = stringResource(R.string.history_manage),
            enabled = enabled,
            onClick = onManage,
            icon = { modifier -> Icon(SayInIcon.Check.vector, null, modifier,
                tint = MiuixTheme.colorScheme.onSurfaceSecondary) },
        ),
        DropdownItem(
            text = stringResource(R.string.history_export),
            enabled = enabled,
            onClick = onExport,
            icon = { modifier -> Icon(SayInIcon.Download.vector, null, modifier,
                tint = MiuixTheme.colorScheme.onSurfaceSecondary) },
        ),
        onCleanup?.let { cleanup -> DropdownItem(
            text = stringResource(R.string.history_cleanup),
            enabled = cleanupEnabled,
            selected = cleanupEnabled,
            onClick = cleanup,
            icon = { modifier -> Icon(SayInIcon.Clear.vector, null, modifier,
                tint = if (cleanupEnabled) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceSecondary) },
        ) },
    ))
    WindowIconDropdownMenu(
        entry = entry,
        modifier = Modifier.size(48.dp).testTag("history-top-more"),
        dropdownColors = colors,
        minWidth = 48.dp,
        minHeight = 48.dp,
        backgroundColor = Color.Transparent,
        cornerRadius = 12.dp,
    ) {
        Icon(SayInIcon.More.vector, stringResource(R.string.history_more), Modifier.size(22.dp))
    }
}

@Composable
private fun ConfirmCancelButtons(
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmTag: String,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onCancel,
            modifier = Modifier.weight(1f),
            minHeight = 48.dp,
            cornerRadius = 14.dp,
            colors = ButtonDefaults.buttonColors(
                color = MiuixTheme.colorScheme.surfaceContainerHigh,
                contentColor = MiuixTheme.colorScheme.onSurface,
            ),
        ) {
            Text(stringResource(R.string.assist_cancel))
        }
        Button(
            onClick = onConfirm,
            modifier = Modifier.weight(1f).testTag(confirmTag),
            minHeight = 48.dp,
            cornerRadius = 14.dp,
            colors = ButtonDefaults.buttonColors(
                color = MiuixTheme.colorScheme.error,
                contentColor = MiuixTheme.colorScheme.onError,
            ),
        ) {
            Text(confirm)
        }
    }
}

@Composable
private fun historyTabColors(track: Boolean) = TabRowDefaults.tabRowColors(
    backgroundColor = if (track) MiuixTheme.colorScheme.surfaceContainer else MiuixTheme.colorScheme.surface,
    contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
    selectedBackgroundColor = MiuixTheme.colorScheme.primary,
    selectedContentColor = MiuixTheme.colorScheme.onPrimary,
)

@Composable
private fun historyBatchTextColors() = ButtonDefaults.textButtonColors(
    color = Color.Transparent,
    disabledColor = Color.Transparent,
    textColor = MiuixTheme.colorScheme.onPrimary,
    disabledTextColor = MiuixTheme.colorScheme.onPrimary.copy(alpha = .45f),
)

@Composable
private fun historyCheckboxColors() = CheckboxDefaults.checkboxColors(
    checkedBackgroundColor = MiuixTheme.colorScheme.primary,
    checkedForegroundColor = MiuixTheme.colorScheme.onPrimary,
    uncheckedBackgroundColor = MiuixTheme.colorScheme.onSurfaceSecondary.copy(alpha = .18f),
    uncheckedForegroundColor = Color.Transparent,
)

private fun writeExport(
    context: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, toasts: ToastHostState?,
    uri: Uri?, pending: PendingExport?,
) {
    if (uri == null || pending == null) return
    scope.launch {
        val toastId = toasts?.show(ToastData(context.getString(R.string.history_exporting), ToastTone.Loading))
        var finished = false
        try {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(pending.bytes) }
                        ?: error("No output stream")
                }
            }
            if (toastId != null) {
                val message = if (result.isSuccess) R.string.history_export_done else R.string.history_export_failed
                val tone = if (result.isSuccess) ToastTone.Success else ToastTone.Danger
                toasts.update(toastId, ToastData(context.getString(message), tone))
            }
            finished = true
        } finally {
            if (!finished && toastId != null) toasts.dismiss(toastId)
        }
    }
}

private fun historyStatus(item: OutboxItem): Int = when {
    item.state == "uploading" -> R.string.image_uploading
    item.kind == "image" && (item.state == "injected" && item.method in setOf(IMAGE_PATH_COPY_METHOD, IMAGE_FILE_METHOD) ||
        item.state == "failed" && item.executionStage == "file_saved") -> R.string.history_image_saved
    item.kind == "image" && item.state == "injected" -> R.string.history_image_submitted
    else -> receiptPresentation(item).titleRes
}

@Composable
private fun HistoryStatus(item: OutboxItem, pill: Boolean, modifier: Modifier = Modifier) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val (icon, tone, container) = when {
        item.state == "injected" || historyStatus(item) == R.string.history_image_saved -> Triple(
            SayInIcon.Check,
            if (dark) YuePalette.SuccessDark else YuePalette.SuccessLight,
            if (dark) YuePalette.SuccessContainerDark else YuePalette.SuccessContainerLight,
        )
        item.state in setOf("uncertain", "failed") -> Triple(
            SayInIcon.Alert,
            if (dark) YuePalette.ErrorDark else YuePalette.ErrorLight,
            if (dark) YuePalette.ErrorContainerDark else YuePalette.ErrorContainerLight,
        )
        HistoryFilter.Review.matches(item) -> Triple(
            SayInIcon.LongPress,
            if (dark) YuePalette.WarningDark else YuePalette.WarningLight,
            if (dark) YuePalette.WarningContainerDark else YuePalette.WarningContainerLight,
        )
        else -> Triple(SayInIcon.History, colors.onSurfaceSecondary, colors.surfaceContainerHigh)
    }
    Row(
        modifier.then(if (pill) Modifier.background(container, CircleShape).padding(horizontal = 10.dp, vertical = 6.dp) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(17.dp).then(if (pill) Modifier else Modifier.background(container, CircleShape)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon.vector, null, Modifier.size(if (pill) 15.dp else 12.dp), tint = tone)
        }
        Text(stringResource(historyStatus(item)), fontSize = 12.sp, color = tone, fontWeight = FontWeight.SemiBold)
    }
}

private data class HistoryCommand(val label: Int, val icon: SayInIcon, val command: String, val enabled: Boolean)

private fun historyCommand(item: OutboxItem, state: ClientState): HistoryCommand? {
    val online = if (item.hostId == state.secondaryHostId) state.secondaryConnection == Connection.ONLINE
        else state.connection == Connection.ONLINE && (state.selectedHostId == null || state.selectedHostId == item.hostId)
    return when {
        item.state == "held" && item.kind == "text" -> HistoryCommand(
            R.string.history_continue_input, SayInIcon.Send, "release",
            state.ready && online && item.hostId != state.secondaryHostId && item.payload != null,
        )
        item.state in setOf("saved", "accepted", "executing", "review") ->
            HistoryCommand(R.string.speak_query, SayInIcon.Retry, "query", online)
        else -> null
    }
}

@Composable
private fun HistoryCard(
    item: OutboxItem, state: ClientState, time: String, loadImage: suspend (OutboxKey, Int) -> Bitmap?,
    onDetails: () -> Unit, onDelete: () -> Unit, action: (OutboxKey, String) -> Unit,
    management: Boolean, selected: Boolean, onSelected: (Boolean) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val text = state.historyText[item.key]
    val image = item.kind == "image"
    val command = historyCommand(item, state)
    val open = if (management) ({ onSelected(!selected) }) else onDetails
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (management) Checkbox(ToggleableState(selected), onClick = { onSelected(!selected) },
                colors = historyCheckboxColors(),
                modifier = Modifier.size(40.dp).testTag("history-select-${item.id}"))
            Row(
                Modifier.weight(1f).clickable(onClick = open),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HistoryStatus(item, pill = false, Modifier.weight(1f, fill = false))
                Box(Modifier.size(3.dp).background(colors.onSurfaceSecondary, CircleShape))
                Text(time, fontSize = 12.sp, color = colors.onSurfaceSecondary, maxLines = 1)
            }
            if (!management) WindowIconDropdownMenu(
                entry = DropdownEntry(listOf(
                    DropdownItem(stringResource(R.string.history_details), onClick = onDetails),
                    DropdownItem(stringResource(R.string.history_delete), onClick = onDelete),
                )),
                modifier = Modifier.size(48.dp).offset(x = 8.dp).testTag("history-more-${item.id}"),
                minHeight = 48.dp, minWidth = 48.dp, backgroundColor = Color.Transparent,
            ) {
                Icon(SayInIcon.More.vector, stringResource(R.string.history_more), Modifier.size(19.dp),
                    tint = colors.onSurfaceSecondary)
            }
        }

        if (image) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HistoryThumbnail(item.key, loadImage, onClick = open)
                Column(Modifier.weight(1f).clickable(onClick = open), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.image_history), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    state.historyImages[item.key]?.let { metadata -> Caption(historyImageSize(metadata)) }
                }
            }
        } else {
            Text(
                text ?: stringResource(R.string.history_text_unavailable),
                fontSize = 16.sp, lineHeight = 24.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = 6.dp).testTag("history-text-${item.id}"),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryApplicationRow(state.historyApplications[item.key], Modifier.weight(1f))
            if (!management) when {
                command != null -> HistoryActionButton(command.label, command.icon,
                    modifier = Modifier.testTag("history-action-${item.id}"), enabled = command.enabled, accent = true) {
                    action(item.key, command.command)
                }
                item.state == "uncertain" -> HistoryActionButton(R.string.history_review_details, SayInIcon.Alert,
                    modifier = Modifier.testTag("history-action-${item.id}"), accent = true, onClick = onDetails)
                image || text != null -> HistoryCopyButton(
                    item.key.takeIf { image }, text, R.string.history_copy,
                    Modifier.testTag("history-copy-${item.id}"),
                )
            }
        }
    }
}

@Composable
private fun HistoryApplicationRow(application: ForegroundApplication?, modifier: Modifier = Modifier) {
    val tone = MiuixTheme.colorScheme.onSurfaceSecondary
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(SayInIcon.Computer.vector, null, Modifier.size(16.dp), tint = tone)
        application?.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(18.dp), contentScale = ContentScale.Fit) }
        Text(application?.name ?: stringResource(R.string.history_target_unknown),
            fontSize = 12.sp, color = tone, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun historyImageSize(metadata: ImageMetadata) =
    stringResource(R.string.image_metadata, metadata.width, metadata.height, (metadata.bytes + 1023) / 1024)

@Composable
private fun HistoryThumbnail(key: OutboxKey, load: suspend (OutboxKey, Int) -> Bitmap?, onClick: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, key) { value = load(key, 256) }
    Box(
        Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick).testTag("history-image-${key.id}"),
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let { Image(it.asImageBitmap(), stringResource(R.string.image_preview), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            ?: Icon(SayInIcon.Photo.vector, stringResource(R.string.history_image_unavailable), Modifier.size(24.dp))
    }
}

@Composable
private fun HistoryDetails(
    item: OutboxItem?,
    state: ClientState,
    loadImage: suspend (OutboxKey, Int) -> Bitmap?,
    action: (OutboxKey, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val shownItem = rememberLastNonNull(item)
    OverlayBottomSheet(
        insideMargin = AppSheetInsideMargin,
        show = item != null,
        backgroundColor = colors.background,
        cornerRadius = 28.dp,
        onDismissRequest = onDismiss,
    ) {
        if (shownItem != null) key(shownItem.key) {
            val item = shownItem
            val configuration = LocalConfiguration.current
            val locale = configuration.locales[0]
            val maxHeight = (configuration.screenHeightDp * .82f).dp.coerceAtMost(760.dp)
            val image = item.kind == "image"
            val text = state.historyText[item.key]
            val date = remember(locale, item.createdAt) {
                DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, locale).format(Date(item.createdAt))
            }
            var technical by remember { mutableStateOf(false) }
            val command = historyCommand(item, state)
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = maxHeight)
                    .padding(bottom = 12.dp).testTag("history-details-sheet"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.history_details), Modifier.weight(1f),
                        fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    HistoryRoundButton(SayInIcon.Close, R.string.history_close_details, onClick = onDismiss)
                }
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Card(Modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            HistoryStatus(item, pill = true, Modifier.weight(1f, fill = false))
                            if (!image && text != null) {
                                Text(
                                    stringResource(R.string.history_character_count, text.codePointCount(0, text.length)),
                                    modifier = Modifier.padding(start = 8.dp),
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceSecondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        if (image) HistoryImagePreview(item.key, loadImage)
                        else SelectionContainer {
                            Text(text ?: stringResource(R.string.history_text_unavailable), fontSize = 18.sp, lineHeight = 28.sp)
                        }
                    }
                    val notice = when {
                        item.state == "injected" && item.method == IMAGE_PATH_COPY_METHOD -> R.string.image_path_paste_help
                        item.state == "injected" && item.method == IMAGE_FILE_METHOD -> R.string.history_image_saved
                        item.state == "injected" && image -> R.string.history_image_submitted_help
                        item.state == "injected" -> R.string.history_submitted_help
                        else -> null
                    }
                    notice?.let {
                        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top) {
                            Icon(SayInIcon.InfoCircle.vector, null, Modifier.size(16.dp), tint = colors.onSurfaceSecondary)
                            Caption(stringResource(it))
                        }
                    }
                    Card(Modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(horizontal = 16.dp, vertical = 0.dp)) {
                        HistoryMetadataRow(R.string.history_target) { HistoryApplicationRow(state.historyApplications[item.key]) }
                        HorizontalDivider()
                        HistoryMetadataRow(R.string.history_time) { Text(date, fontSize = 14.sp) }
                        state.historyImages[item.key]?.takeIf { image }?.let { metadata ->
                            HorizontalDivider()
                            HistoryMetadataRow(R.string.image_history) { Text(historyImageSize(metadata), fontSize = 14.sp) }
                        }
                        HorizontalDivider()
                        BasicComponent(
                            title = stringResource(R.string.history_technical_details),
                            modifier = Modifier.testTag("history-technical-details"),
                            insideMargin = PaddingValues(vertical = 12.dp),
                            endActions = {
                                Icon(SayInIcon.ChevronDown.vector, null, Modifier.size(16.dp)
                                    .rotate(if (technical) 180f else 0f), tint = colors.onSurfaceSecondary)
                            },
                            onClick = { technical = !technical },
                        )
                        if (technical) {
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Caption(stringResource(R.string.history_request_id))
                                    SelectionContainer { Text(item.id, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                                }
                                HistoryCopyButton(null, item.id, R.string.history_copy_request_id,
                                    Modifier.testTag("history-copy-request-id"), iconOnly = true)
                            }
                        }
                    }
                    if (item.state != "injected") HistoryRecovery(item, state, action)
                    if (command != null && (image || text != null)) {
                        HistoryCopyButton(item.key.takeIf { image }, text,
                            if (image) R.string.history_copy_image else R.string.history_copy_text)
                    }
                }
                if (command != null) {
                    HistoryActionButton(command.label, command.icon, Modifier.fillMaxWidth(), enabled = command.enabled, primary = true) {
                        action(item.key, command.command)
                    }
                } else if (image || text != null) {
                    HistoryCopyButton(item.key.takeIf { image }, text,
                        if (image) R.string.history_copy_image else R.string.history_copy_text,
                        Modifier.fillMaxWidth().testTag("history-detail-copy"), primary = true)
                }
            }
        }
    }
}

@Composable
private fun HistoryMetadataRow(label: Int, value: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption(stringResource(label))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

@Composable
private fun HistoryImagePreview(key: OutboxKey, load: suspend (OutboxKey, Int) -> Bitmap?) {
    val colors = MiuixTheme.colorScheme
    val bitmap by produceState<Bitmap?>(null, key) { value = load(key, 1600) }
    var expanded by remember { mutableStateOf(false) }
    val image = bitmap
    Box(
        Modifier.fillMaxWidth().height(236.dp).clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerHigh).testTag("history-image-preview"),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image.asImageBitmap(), stringResource(R.string.image_preview),
                Modifier.fillMaxSize().padding(10.dp), contentScale = ContentScale.Fit)
            HistoryRoundButton(SayInIcon.ArrowsDiagonal, R.string.history_expand_image,
                Modifier.align(Alignment.TopEnd).padding(4.dp).testTag("history-expand-image")) { expanded = true }
        } else {
            Icon(SayInIcon.Photo.vector, stringResource(R.string.history_image_unavailable), Modifier.size(28.dp))
        }
    }
    if (expanded && image != null) {
        FullscreenImagePreview(image.asImageBitmap(), onDismiss = { expanded = false })
    }
}

@Composable
private fun HistoryRoundButton(icon: SayInIcon, label: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    IconButton(onClick, modifier.size(48.dp)) {
        Box(Modifier.size(40.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon.vector, stringResource(label), Modifier.size(20.dp), tint = colors.onSurface)
        }
    }
}

@Composable
private fun HistoryActionButton(
    label: Int, icon: SayInIcon, modifier: Modifier = Modifier, enabled: Boolean = true,
    primary: Boolean = false, accent: Boolean = false, onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val tint = when {
        !enabled -> colors.disabledOnSurface
        primary -> colors.onPrimary
        accent -> colors.primary
        else -> colors.onSurface
    }
    Button(
        onClick = onClick, modifier = modifier, enabled = enabled,
        minHeight = if (primary) 52.dp else 40.dp, cornerRadius = 100.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(
            color = when {
                primary -> colors.primary
                accent -> colors.primary.copy(alpha = .10f).compositeOver(colors.surface)
                colors.background.luminance() < .5f -> YuePalette.Neutral800
                else -> YuePalette.Neutral200
            },
            contentColor = tint,
        ),
    ) {
        Icon(icon.vector, if (label == R.string.history_copied) stringResource(label) else null,
            Modifier.size(if (primary) 20.dp else 16.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), fontSize = if (primary) 16.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = tint)
    }
}

@Composable
private fun HistoryCopyButton(
    imageKey: OutboxKey?, text: String?, label: Int, modifier: Modifier = Modifier,
    primary: Boolean = false, iconOnly: Boolean = false,
) {
    val context = LocalContext.current
    val toasts = LocalToastHostState.current
    val scope = rememberCoroutineScope()
    var copied by remember(imageKey, text) { mutableStateOf(false) }
    var copying by remember(imageKey, text) { mutableStateOf(false) }
    val imageUnavailable = stringResource(R.string.history_image_unavailable)
    val copyFailed = stringResource(R.string.history_copy_failed)
    LaunchedEffect(copied) {
        if (copied) { delay(1500); copied = false }
    }
    val copy: () -> Unit = {
        if (!copying) {
            copying = true
            scope.launch {
                try {
                    val clip = if (imageKey == null) ClipData.newPlainText("SayIn", text) else withContext(Dispatchers.IO) {
                        runCatching {
                            ClipData.newUri(context.contentResolver, "SayIn image", HistoryImages.uri(context, imageKey))
                        }.getOrNull()
                    }
                    if (clip == null) toasts?.show(ToastData(imageUnavailable,
                        ToastTone.Danger, dedupeKey = "history-image-unavailable"))
                    else {
                        copied = runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }.isSuccess
                        if (!copied) toasts?.show(ToastData(copyFailed,
                            ToastTone.Danger, dedupeKey = "history-copy-failed"))
                    }
                } finally {
                    copying = false
                }
            }
        }
    }
    val currentLabel = if (copied) R.string.history_copied else label
    val icon = if (copied) SayInIcon.Check else SayInIcon.Copy
    if (iconOnly) HistoryRoundButton(icon, currentLabel, modifier, onClick = copy)
    else HistoryActionButton(currentLabel, icon, modifier, primary = primary, onClick = copy)
}

@Composable
private fun HistoryRecovery(item: OutboxItem, state: ClientState, action: (OutboxKey, String) -> Unit) {
    if (item.kind == "image" && item.state == "failed") {
        imageDeliveryFailure(item.reason)?.let { Caption(stringResource(it)) }
    }
    val presentation = seeyuer.sayin.data.receiptPresentation(item)
    presentation.helpRes?.let { help ->
        val cause = receiptCause(item.reason)
        if (cause != null && item.state in setOf("held", "expired")) Caption(stringResource(
            if (item.state == "expired") R.string.receipt_expired_cause_help else R.string.receipt_held_cause_help, stringResource(cause)))
        else Caption(stringResource(help))
    }
    presentation.scopeRes?.let { Caption(stringResource(it)) }
    if (item.state == "review") {
        Notice(stringResource(R.string.review_warning), SayInIcon.Alert)
        Action(R.string.discard_request) { action(item.key, "discard") }
    }
    if (item.state == "held" && item.kind == "image") Caption(stringResource(R.string.image_held))
    if (item.state in setOf("held", "accepted")) Action(R.string.cancel_request, state.connection == Connection.ONLINE) { action(item.key, "cancel") }
    if (item.state == "uncertain") Notice(stringResource(R.string.uncertain_warning), SayInIcon.Alert)
}
