package seeyuer.sayin.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudCostStore
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.imageStorageDirectory
import seeyuer.sayin.data.imageStorageFile
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import seeyuer.sayin.ui.CloudCostCard
import seeyuer.sayin.ui.titleRes
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
internal fun StorageDataPage(
    storage: StorageManagement,
    state: ClientState,
    modifier: Modifier,
    scroll: ScrollState,
    onOpen: (SettingsRoute) -> Unit,
) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val usage = storage.usage
    val (images, textCount) = remember(state.history) {
        val visible = state.history.filterNot { it.historyHidden }
        visible.filter { it.kind == "image" }.mapNotNull { it.imageResource }.distinct() to
            visible.count { it.kind == "text" }
    }
    val imageBytes by produceState<Long?>(null, context, images, usage?.updatedAt) {
        value = withContext(Dispatchers.IO) {
            val directory = imageStorageDirectory(context)
            images.sumOf { id ->
                val file = runCatching { imageStorageFile(directory, id) }.getOrNull()
                if (file != null && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.length() else 0L
            }
        }
    }
    val calculating = stringResource(R.string.settings_storage_calculating)
    val total = when {
        usage != null -> Formatter.formatShortFileSize(context, usage.records)
        storage.readFailed -> "—"
        else -> calculating
    }
    val cards = listOf(
        StorageDataEntry(SettingsRoute.StorageImages, R.string.settings_storage_image_history, VoiceLinkIcon.Photo,
            imageBytes?.let { Formatter.formatShortFileSize(context, it) } ?: calculating,
            pluralStringResource(R.plurals.settings_storage_image_count, images.size, images.size)),
        StorageDataEntry(SettingsRoute.StorageText, R.string.settings_storage_text_history, VoiceLinkIcon.File,
            pluralStringResource(R.plurals.settings_storage_text_count, textCount, textCount),
            stringResource(R.string.settings_storage_text_summary)),
        StorageDataEntry(SettingsRoute.StorageDrafts, R.string.settings_storage_drafts, VoiceLinkIcon.Clipboard,
            null, stringResource(R.string.settings_storage_drafts_summary)),
        StorageDataEntry(SettingsRoute.StorageServiceUsage, R.string.settings_storage_services, VoiceLinkIcon.Wallet,
            null, stringResource(R.string.settings_storage_services_summary)),
    )
    Column(
        modifier.fillMaxWidth().verticalScroll(scroll).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_storage_data_usage), Modifier.weight(1f).padding(end = 12.dp),
                color = colors.onSurfaceSecondary, fontSize = 15.sp)
            Text(total, Modifier.testTag("settings-storage-data-total"), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 280.dp && LocalDensity.current.fontScale <= 1.25f) 2 else 1
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cards.chunked(columns).forEach { entries ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        entries.forEach { entry ->
                            StorageDataCard(entry, Modifier.weight(1f).fillMaxHeight()) { onOpen(entry.route) }
                        }
                    }
                }
            }
        }
        SettingsCard {
            ArrowPreference(
                title = stringResource(R.string.settings_storage_settings),
                summary = stringResource(R.string.settings_storage_settings_summary),
                startAction = startIcon(VoiceLinkIcon.Settings),
                modifier = Modifier.testTag("storage-data-StorageSettings"),
                onClick = { onOpen(SettingsRoute.StorageSettings) },
            )
        }
    }
}

private data class StorageDataEntry(
    val route: SettingsRoute,
    val title: Int,
    val icon: VoiceLinkIcon,
    val metric: String?,
    val summary: String,
)

@Composable
private fun StorageDataCard(entry: StorageDataEntry, modifier: Modifier, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = modifier.testTag("storage-data-${entry.route.name}"),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(14.dp),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(entry.icon.vector, null, Modifier.size(21.dp), tint = colors.primary)
                Spacer(Modifier.weight(1f))
                Icon(VoiceLinkIcon.ChevronRight.vector, null, Modifier.size(15.dp), tint = colors.onSurfaceSecondary)
            }
            Text(stringResource(entry.title), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            entry.metric?.let { Text(it, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) }
            Text(entry.summary, color = colors.onSurfaceSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun StorageDataLinks(modifier: Modifier, scroll: ScrollState, links: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(scroll).navigationBarsPadding().padding(20.dp)) {
        SettingsCard(links)
    }
}

@Composable
internal fun StorageServiceUsagePage(
    costs: CloudCostStore,
    modifier: Modifier,
    scroll: ScrollState,
    openPolishUsage: () -> Unit,
) {
    Column(
        modifier.fillMaxWidth().verticalScroll(scroll).navigationBarsPadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsCard {
            ArrowPreference(title = stringResource(R.string.settings_storage_polish_usage), onClick = openPolishUsage)
        }
        CloudProvider.entries.forEach { provider ->
            key(provider) {
                Text(stringResource(provider.titleRes()), Modifier.padding(horizontal = 8.dp),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                CloudCostCard(provider, costs)
            }
        }
    }
}
