package seeyuer.sayin.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.miuix.component.LocalToastHostState
import seeyuer.miuix.component.ToastData
import seeyuer.miuix.component.ToastHostState
import seeyuer.miuix.component.ToastTone
import seeyuer.miuix.theme.YuePalette
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.models.localModelDirectory
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class StorageUsage(
    val models: Long,
    val records: Long,
    val cache: Long,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val total: Long get() = models + records + cache
}

internal class StorageManagement(
    private val context: Context,
    private val scope: CoroutineScope,
    private val toasts: ToastHostState?,
) {
    var usage by mutableStateOf<StorageUsage?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var readFailed by mutableStateOf(false)
        private set

    fun refresh() = update(clearCache = false)
    fun clearCache() = update(clearCache = true)

    private fun update(clearCache: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val (updatedUsage, cleanup) = withContext(Dispatchers.IO) {
                    val cacheRoots = listOfNotNull(context.cacheDir, context.externalCacheDir).distinct()
                    val cleanup = if (clearCache) clearCacheContents(cacheRoots) else null
                    measureStorage(context, cacheRoots) to cleanup
                }
                usage = updatedUsage
                readFailed = false
                if (cleanup != null) {
                    val message = if (cleanup.failed) context.getString(R.string.settings_storage_clear_failed)
                    else context.getString(R.string.settings_storage_cleared, storageSize(context, cleanup.bytes))
                    toasts?.show(ToastData(message, if (cleanup.failed) ToastTone.Danger else ToastTone.Success))
                }
            } catch (_: IOException) {
                readFailed = true
            } catch (_: SecurityException) {
                readFailed = true
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberStorageManagement(): StorageManagement {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toasts = LocalToastHostState.current
    return remember(context, scope, toasts) { StorageManagement(context, scope, toasts) }
}

@Composable
internal fun StorageRefreshButton(storage: StorageManagement) {
    val scope = rememberCoroutineScope()
    val rotation = remember { Animatable(0f) }
    IconButton(
        onClick = {
            storage.refresh()
            scope.launch {
                rotation.snapTo(0f)
                rotation.animateTo(360f, tween(durationMillis = 450))
            }
        },
        enabled = !storage.busy && !rotation.isRunning,
        modifier = Modifier.size(48.dp).testTag("settings-storage-refresh"),
    ) {
        Icon(
            SayInIcon.Retry.vector,
            stringResource(R.string.settings_storage_refresh),
            Modifier.size(22.dp).rotate(rotation.value),
        )
    }
}

private fun measureStorage(context: Context, cacheRoots: List<File>): StorageUsage {
    val models = localModelDirectory(context)
    val records = directoryEntries(context.noBackupFilesDir).filterNot { it == models }.sumOf(::fileBytes) +
        listOf(context.filesDir, File(context.dataDir, "databases"), File(context.dataDir, "shared_prefs"))
            .sumOf(::fileBytes)
    return StorageUsage(fileBytes(models), records, cacheRoots.sumOf(::fileBytes))
}

private fun directoryEntries(file: File): List<File> {
    if (Files.isSymbolicLink(file.toPath())) return emptyList()
    return file.listFiles()?.asList() ?: if (file.exists()) throw IOException("Cannot list ${file.name}") else emptyList()
}

private fun fileBytes(file: File): Long = when {
    Files.isSymbolicLink(file.toPath()) -> 0L
    file.isDirectory -> directoryEntries(file).sumOf(::fileBytes)
    else -> file.length()
}

private data class CacheCleanup(val bytes: Long, val failed: Boolean)

private fun clearCacheContents(roots: List<File>): CacheCleanup {
    var bytes = 0L
    var failed = false
    fun remove(file: File) {
        try {
            val symlink = Files.isSymbolicLink(file.toPath())
            val directory = !symlink && file.isDirectory
            if (directory) directoryEntries(file).forEach(::remove)
            val size = if (directory || symlink) 0L else file.length()
            if (Files.deleteIfExists(file.toPath())) bytes += size
        } catch (_: IOException) {
            failed = true
        } catch (_: SecurityException) {
            failed = true
        }
    }
    roots.forEach { root ->
        try {
            directoryEntries(root).forEach(::remove)
        } catch (_: IOException) {
            failed = true
        } catch (_: SecurityException) {
            failed = true
        }
    }
    return CacheCleanup(bytes, failed)
}

private fun storageSize(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes)

@Composable
internal fun StoragePage(
    storage: StorageManagement,
    modelCount: Int?,
    openModels: () -> Unit,
    modifier: Modifier,
    scroll: ScrollState,
    openData: () -> Unit,
) {
    val context = LocalContext.current
    val toasts = LocalToastHostState.current
    val colors = MiuixTheme.colorScheme
    val settingsUnavailable = stringResource(R.string.settings_storage_system_unavailable)
    val usage = storage.usage
    val modelColor = colors.primary
    val recordsColor = lerp(colors.surface, modelColor, .55f)
    val cacheColor = if (usage?.cache == 0L) YuePalette.Neutral500 else warningColor()
    val calculating = stringResource(R.string.settings_storage_calculating)
    val unavailable = stringResource(R.string.settings_storage_read_failed)
    fun amount(bytes: Long?): String = bytes?.let { storageSize(context, it) } ?: if (storage.readFailed) "—" else calculating
    val updatedAt = usage?.let {
        stringResource(R.string.settings_storage_updated, DateFormat.getTimeFormat(context).format(Date(it.updatedAt)))
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(top = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        stringResource(R.string.settings_storage_used),
                        Modifier.weight(1f).padding(end = 8.dp),
                        color = colors.onSurfaceSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (updatedAt != null) {
                        Text(updatedAt, color = colors.onSurfaceSecondary, fontSize = 13.sp)
                    }
                }
                Text(
                    amount(usage?.total), modifier = Modifier.testTag("settings-storage-total"),
                    fontSize = if (usage == null) 24.sp else 42.sp,
                    fontWeight = FontWeight.Bold,
                )
                StorageUsageBar(usage, modelColor, recordsColor, cacheColor)
                if (storage.readFailed) {
                    Text(unavailable, color = warningColor(), fontSize = 13.sp)
                }
            }
            SettingsCard {
                StorageRow(
                    stringResource(R.string.settings_storage_models),
                    modelCount?.let { pluralStringResource(R.plurals.settings_storage_model_count, it, it) } ?: calculating,
                    amount(usage?.models), modelColor,
                    Modifier.clickable(role = Role.Button, onClick = openModels).testTag("settings-local-models"),
                ) {
                    Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp), tint = colors.onSurfaceSecondary)
                }
                HorizontalDivider(Modifier.padding(start = 38.dp, end = 16.dp))
                StorageRow(
                    stringResource(R.string.settings_storage_data),
                    stringResource(R.string.settings_storage_data_summary),
                    amount(usage?.records), recordsColor,
                    Modifier.clickable(role = Role.Button, onClick = openData).testTag("settings-storage-data"),
                ) {
                    Icon(SayInIcon.ChevronRight.vector, null, Modifier.size(16.dp), tint = colors.onSurfaceSecondary)
                }
                HorizontalDivider(Modifier.padding(start = 38.dp, end = 16.dp))
                val hasCache = (usage?.cache ?: 0L) > 0L
                StorageRow(
                    stringResource(R.string.settings_storage_cache),
                    when {
                        usage == null -> null
                        hasCache -> stringResource(R.string.settings_storage_cache_summary)
                        else -> stringResource(R.string.settings_storage_empty_cache)
                    },
                    amount(usage?.cache), cacheColor,
                ) {
                    if (hasCache) {
                        IconButton(
                            onClick = storage::clearCache,
                            modifier = Modifier.size(48.dp).testTag("settings-storage-clear"),
                            enabled = !storage.busy,
                        ) {
                            Icon(
                                SayInIcon.Broom.vector, stringResource(R.string.settings_storage_clear_cache),
                                Modifier.size(22.dp), tint = if (storage.busy) colors.onSurfaceSecondary else cacheColor,
                            )
                        }
                    }
                }
            }
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(SayInIcon.InfoCircle.vector, null, Modifier.size(16.dp), tint = colors.onSurfaceSecondary)
                Text(stringResource(R.string.settings_storage_note), color = colors.onSurfaceSecondary, fontSize = 13.sp)
            }
        }
        Button(
            onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }.onFailure {
                    toasts?.show(ToastData(settingsUnavailable, ToastTone.Danger,
                        dedupeKey = "system-settings-unavailable"))
                }
            },
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
            minHeight = 48.dp,
            colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = colors.primary),
        ) {
            Text(stringResource(R.string.settings_storage_open_system), color = colors.primary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            Icon(SayInIcon.ArrowUpRight.vector, null, Modifier.size(16.dp), tint = colors.primary)
        }
    }
}

@Composable
private fun StorageRow(
    title: String,
    summary: String?,
    size: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 68.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).background(dotColor, CircleShape))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (summary != null) Text(summary, color = MiuixTheme.colorScheme.onSurfaceSecondary, fontSize = 13.sp)
        }
        Text(size, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { action() }
    }
}

@Composable
private fun StorageUsageBar(usage: StorageUsage?, models: Color, records: Color, cache: Color) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val categories = usage?.let {
        listOf(it.models to models, it.records to records, it.cache to cache).filter { (bytes, _) -> bytes > 0 }
    }.orEmpty()
    Canvas(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(MiuixTheme.colorScheme.secondaryContainer)) {
        if (usage == null || categories.isEmpty() || size.width <= 0f) return@Canvas
        val minimum = minOf(8.dp.toPx(), size.width / categories.size)
        val remaining = size.width - minimum * categories.size
        val excess = categories.map { (bytes, _) ->
            (size.width * (bytes.toDouble() / usage.total) - minimum).coerceAtLeast(0.0)
        }
        val totalExcess = excess.sum()
        var start = 0f
        categories.forEachIndexed { index, (_, color) ->
            val end = when {
                index == categories.lastIndex -> size.width
                totalExcess <= 0.0 -> start + minimum
                else -> start + minimum + (remaining * excess[index] / totalExcess).toFloat()
            }.coerceIn(start, size.width)
            drawRect(color, Offset(if (rtl) size.width - end else start, 0f), Size(end - start, size.height))
            start = end
        }
    }
}
