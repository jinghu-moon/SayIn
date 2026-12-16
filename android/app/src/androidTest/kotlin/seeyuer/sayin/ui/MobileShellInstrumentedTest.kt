package seeyuer.sayin.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.LocalActivityResultRegistryOwner
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.rules.ExternalResource
import java.io.FileInputStream
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudConfiguration
import seeyuer.sayin.config.userConfiguration
import kotlinx.coroutines.runBlocking
import java.util.UUID
import seeyuer.sayin.asr.CloudPrice
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.CloudSettings
import seeyuer.sayin.asr.CloudSettingsStatus
import seeyuer.sayin.asr.TencentCredentials
import seeyuer.sayin.config.AuthScope
import seeyuer.sayin.config.PolishProfile
import seeyuer.sayin.config.ServiceAccount
import seeyuer.sayin.config.ServiceSecret
import seeyuer.sayin.data.OutboxKey
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.data.Connection
import seeyuer.sayin.data.ForegroundApplication
import seeyuer.sayin.data.OutboxItem
import seeyuer.sayin.designsystem.SayInTheme
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishMaxTokensField
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.PolishThinking
import seeyuer.sayin.ui.settings.DraftSettingsPage
import seeyuer.sayin.ui.settings.SettingsRoute
import seeyuer.sayin.ui.settings.CloudServiceList
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import java.io.File
import kotlin.math.ceil

@RunWith(AndroidJUnit4::class)
class MobileShellInstrumentedTest {
    @Test fun aboutPageShowsBrandAndOpensEachDestination() {
        var homepage: String? = null
        var clientState by mutableStateOf(ready())
        val links = object : UriHandler {
            override fun openUri(uri: String) { homepage = uri }
        }
        setTestContent {
            SayInTheme(dark = false) {
                CompositionLocalProvider(LocalUriHandler provides links) {
                    TestSayInContent(clientState, TextFieldValue(), {}, {}, { _, _ -> }, {})
                }
            }
        }
        compose.onNodeWithTag("nav-Settings").performClick()
        val aboutLabel = context.getString(R.string.settings_about)
        compose.onNodeWithTag("page-Settings").performScrollToNode(hasText(aboutLabel))
        compose.onNode(hasText(aboutLabel) and hasClickAction()).performClick()
        val about = compose.onNodeWithTag("settings-page-About")
        about.assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings_about_tagline)).assertIsDisplayed()
        screenshot("about-page")
        fun openAboutLink(label: Int) = compose.onNode(hasText(context.getString(label)) and hasClickAction())
            .performScrollTo().performClick()
        openAboutLink(R.string.settings_about_homepage)
        compose.runOnIdle { assertEquals("https://github.com/jinghu-moon/SayIn", homepage) }
        for ((label, route) in listOf(
            R.string.settings_about_help to SettingsRoute.Help,
            R.string.settings_about_licenses to SettingsRoute.Licenses,
            R.string.settings_about_diagnostics to SettingsRoute.Diagnostics,
        )) {
            openAboutLink(label)
            compose.onNodeWithTag("settings-page-${route.name}").assertIsDisplayed()
            if (route == SettingsRoute.Diagnostics) {
                val healthy = context.getString(R.string.settings_diagnostics_normal)
                compose.onNodeWithText(healthy).assertIsDisplayed()
                compose.onNodeWithTag("diagnostics-copy").assertIsDisplayed()
                if (Build.VERSION.SDK_INT < 37) {
                    compose.onNodeWithText(context.getString(R.string.settings_diagnostics_local_network)).assertDoesNotExist()
                }
                compose.runOnIdle { clientState = clientState.copy(paused = true) }
                compose.onNodeWithText(healthy).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.connection_paused_help)).assertExists()
                compose.onNodeWithTag("diagnostics-copy").assertIsDisplayed()
                compose.runOnIdle { clientState = clientState.copy(storageHealthy = false) }
                compose.onNodeWithText(context.getString(R.string.connection_status_storage)).assertExists()
                compose.onNodeWithTag("diagnostics-copy").assertIsDisplayed()
            }
            compose.onNodeWithTag("settings-back").performClick()
            about.assertIsDisplayed()
        }
    }

    @Test fun cloudServiceListShowsAllProvidersAndSeparatesEditingFromSelection() {
        val repository = context.userConfiguration
        val original = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
        val settings = compose.runOnUiThread { CloudSettings(context.applicationContext as android.app.Application) }
        var detail by mutableStateOf<CloudProvider?>(null)
        var openedPrice: String? = null
        val priceLinks = object : UriHandler {
            override fun openUri(uri: String) {
                openedPrice = uri
            }
        }
        try {
            setTestContent {
                val state by settings.state.collectAsState()
                SayInTheme {
                    val provider = detail
                    if (provider == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CloudServiceList(state, canSelect = true, onOpen = { detail = it }, onSelect = settings::select)
                        }
                    } else {
                        val editor = remember(state.profiles, provider) { CloudEditorState(state.profiles, provider) }
                        CompositionLocalProvider(LocalUriHandler provides priceLinks) {
                            CloudSettingsCard(editor, settings, state)
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { settings.state.value.status != CloudSettingsStatus.Loading }
            compose.runOnIdle { settings.select(CloudProvider.Doubao) }
            compose.waitUntil(5_000) { !settings.state.value.busy && settings.state.value.profiles.selected == CloudProvider.Doubao }
            CloudProvider.entries.forEach { compose.onNodeWithTag("cloud-provider-${it.name}").assertIsDisplayed() }
            compose.onNodeWithTag("cloud-provider-TencentGeneral").assertDoesNotExist()
            compose.onNodeWithTag("cloud-provider-Doubao").performClick()
            compose.onNodeWithTag("cloud-cost-Doubao").assertExists()
            compose.onNodeWithTag("cloud-cost-rate").assertIsDisplayed()
            compose.onNodeWithTag("cloud-cost-official").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(CloudPrice.forProvider(CloudProvider.Doubao).url, openedPrice) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("cloud-cost-total").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("cloud-cost-total").assertIsDisplayed()
            screenshot("cloud-cost-hourly")
            compose.runOnIdle { detail = null }
            compose.onNodeWithTag("cloud-provider-Qwen").performClick()
            compose.onNodeWithTag("cloud-cost-Qwen").assertExists()
            compose.onNodeWithTag("cloud-cost-rate").assertIsDisplayed()
            compose.onNodeWithText("6 ", substring = true).assertIsDisplayed()
            compose.onNodeWithText("4.5 ", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("cloud-cost-official").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(CloudPrice.forProvider(CloudProvider.Qwen).url, openedPrice) }
            screenshot("cloud-cost-tokens")
            compose.onNodeWithTag("cloud-qwen-workspace").assertExists()
            compose.onNodeWithTag("cloud-qwen-key").assertExists()
            compose.onNodeWithTag("cloud-app-key").assertDoesNotExist()
            assertEquals(CloudProvider.Doubao, settings.state.value.profiles.selected)
            compose.runOnIdle { detail = null }
            compose.onNodeWithTag("cloud-provider-Tencent").performClick()
            compose.onNodeWithTag("cloud-cost-Tencent").assertExists()
            compose.onNodeWithTag("cloud-tencent-app-id").assertExists()
            compose.onNodeWithTag("cloud-tencent-secret-id").assertExists()
            compose.onNodeWithTag("cloud-tencent-secret-key").assertExists()
            compose.onNodeWithTag("cloud-qwen-key").assertDoesNotExist()
            val tencent = TencentCredentials("1251234567", "testTencentId", "tencent-test-secret")
            compose.runOnIdle { settings.saveCredentials(CloudProvider.Tencent) { tencent } }
            compose.waitUntil(5_000) { !settings.state.value.busy && settings.state.value.profiles.tencent?.appId == tencent.appId }
            assertEquals(CloudProvider.Doubao, runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config.core.asr.provider })
            compose.runOnIdle { detail = null }
            compose.onNodeWithTag("cloud-use-Tencent").performClick()
            compose.waitUntil(5_000) { !settings.state.value.busy && settings.state.value.profiles.selected == CloudProvider.Tencent }
            compose.onNodeWithTag("recognition-current-cloud").assertIsDisplayed()
            compose.onNodeWithTag("cloud-use-Tencent").assertDoesNotExist()
            screenshot("recognition-cloud-services")
            compose.onNodeWithTag("cloud-provider-Tencent").performClick()
            compose.onNodeWithTag("cloud-tencent-app-id").assertExists()
            compose.onNodeWithTag("cloud-cost-Tencent").assertExists()
            compose.onNode(hasText("Hy-ASR-3.0-preview")).assertExists()
            assertEquals(CloudProvider.Tencent, runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config.core.asr.provider })
            val selected = settings.state.value.config?.credentials as TencentCredentials
            assertEquals(tencent.appId, selected.appId)
            assertEquals(tencent.secretId, selected.secretId)
            assertEquals(tencent.secretKey, selected.secretKey)

            val polishAccount = ServiceAccount(UUID.randomUUID().toString(), "DeepSeek fixture",
                AuthScope.Polish(PolishProvider.DeepSeek, PolishProtocol.Chat, PolishAuth.Bearer,
                    "https://api.deepseek.com/v1"), ServiceSecret.Key("fake-deepseek-key"))
            val polishProfile = PolishProfile(polishAccount.id, "deepseek-chat", "",
                PolishMaxTokensField.MaxTokens, PolishThinking.None, 1L)
            runBlocking {
                repository.update { config ->
                    config.copy(core = config.core.copy(polish = config.core.polish.copy(
                        profiles = config.core.polish.profiles + polishProfile, activeId = polishAccount.id,
                    )), accounts = config.accounts + polishAccount)
                }.await().getOrThrow()
            }
            compose.waitUntil(5_000) { settings.state.value.deepSeekPolishAccount?.id == polishAccount.id }
            compose.runOnIdle { detail = null }
            compose.onNodeWithTag("cloud-provider-DeepSeek").performClick()
            compose.onNodeWithTag("cloud-cost-DeepSeek").assertExists()
            compose.onNodeWithTag("cloud-deepseek-key").assertExists()
            compose.onNodeWithTag("cloud-deepseek-use-polish").performClick()
            compose.waitUntil(5_000) { !settings.state.value.busy && settings.state.value.profiles.deepSeekUsesPolishKey }
            compose.onNodeWithText(context.getString(R.string.cloud_deepseek_shared)).assertExists()
            val linked = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
            assertEquals(polishAccount.id, linked.core.asr.accounts[CloudProvider.DeepSeek])
            assertEquals(CloudProvider.Tencent, linked.core.asr.provider)
            compose.runOnIdle { settings.clear(CloudProvider.DeepSeek) }
            compose.waitUntil(5_000) { !settings.state.value.busy && settings.state.value.profiles.deepSeek == null }
            val unlinked = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
            assertEquals(polishAccount, unlinked.account(polishAccount.id))
            assertEquals(polishProfile, unlinked.core.polish.profiles.single { it.accountId == polishAccount.id })
        } finally {
            runBlocking { repository.update { original }.await().getOrThrow() }
        }
    }

    @Test fun tabClicksSwitchPagesWithoutTransportActions() {
        val state = ready()
        setTestContent { SayInTheme { TestSayInContent(state, TextFieldValue(), {}, {}, { _, _ -> }, {}) } }
        compose.onNodeWithTag("page-Speak").assertExists()
        compose.onNodeWithTag("nav-History").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("page-History").assertExists()
        compose.onNodeWithTag("nav-Speak").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("page-Speak").assertExists()
        compose.onNodeWithTag("nav-Connection").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("page-Connection").assertExists()
        compose.onNodeWithTag("nav-Speak").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("page-Speak").assertExists()
    }

    @Test fun historyUsesOriginalApplicationAndSupportsSearchCopyAndLocalHide() {
        val id = java.util.UUID.randomUUID().toString()
        var state by mutableStateOf(ready().copy(history = listOf(item("injected", id)),
            historyText = mapOf(OutboxKey("host", "device", id) to "Original words"),
            historyApplications = mapOf(OutboxKey("host", "device", id) to seeyuer.sayin.data.ForegroundApplication("Original Editor")),
            foregroundApplication = seeyuer.sayin.data.ForegroundApplication("Current Browser")))
        val actions = mutableListOf<Pair<OutboxKey, String>>()
        setTestContent { SayInTheme { Scaffold {
            MobileHistoryPage(state, action = { request, command ->
                actions += request to command
                if (command == "delete") state = state.copy(history = state.history.map { it.copy(historyHidden = true) })
            })
        } } }
        compose.onNodeWithText("Original Editor").assertExists()
        compose.onNodeWithText("Current Browser").assertDoesNotExist()
        compose.onNodeWithTag("history-search").performTextInput("Original Editor")
        compose.onNodeWithTag("history-text-$id").assertExists()
        compose.onNodeWithTag("history-search").performTextClearance()
        compose.onNodeWithTag("history-text-$id").performClick()
        compose.onNodeWithTag("history-details-sheet").assertExists()
        compose.onNodeWithText(id).assertDoesNotExist()
        compose.onNodeWithTag("history-technical-details").performScrollTo().performClick()
        compose.onNodeWithText(id).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.history_close_details)).performClick()
        compose.onNodeWithTag("history-copy-$id").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription(context.getString(R.string.history_copied)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("history-more-$id").performClick()
        compose.onNodeWithText(context.getString(R.string.history_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.history_delete_help)).assertExists()
        assertTrue(actions.isEmpty())
        compose.onNodeWithTag("history-confirm-delete").performClick()
        compose.onNodeWithTag("history-text-$id").assertDoesNotExist()
        assertEquals(listOf(OutboxKey("host", "device", id) to "delete"), actions)
        assertEquals("injected", state.history.single().state)
    }

    @Test fun historyFiltersExposeSelectionStateAndFilterRowsWithTheSameRequestId() {
        val id = java.util.UUID.randomUUID().toString()
        val submitted = item("injected", id)
        val review = item("saved", id).copy(hostId = "second-host", deviceId = "second-device")
        val state = ready().copy(history = listOf(submitted, review),
            historyText = mapOf(submitted.key to "Submitted words", review.key to "Review words"))
        setTestContent { SayInTheme { Scaffold {
            MobileHistoryPage(state, action = { _, _ -> })
        } } }
        fun tab(label: Int) = compose.onNode(hasText(context.getString(label)) and hasClickAction())
        val reviewLabel = context.getString(R.string.history_attention_count, context.getString(R.string.history_attention), 1)
        val reviewTab = compose.onNode(hasText(reviewLabel) and hasClickAction())
        tab(R.string.history_all).assertIsSelected()
        tab(R.string.history_submitted).assertIsNotSelected()
        compose.onNodeWithText("Submitted words").assertExists()
        compose.onNodeWithText("Review words").assertExists()
        tab(R.string.history_submitted).performClick()
        tab(R.string.history_submitted).assertIsSelected()
        tab(R.string.history_all).assertIsNotSelected()
        val submittedRow = compose.onNodeWithText("Submitted words").assertExists()
        val reviewRow = compose.onNodeWithText("Review words")
        reviewRow.assertDoesNotExist()
        val restingLeft = submittedRow.getUnclippedBoundsInRoot().left
        compose.mainClock.autoAdvance = false
        try {
            reviewTab.performClick()
            compose.mainClock.advanceTimeBy(112)
            assertTrue("The outgoing results slide left", submittedRow.getUnclippedBoundsInRoot().left < restingLeft)
            assertTrue("The incoming results enter from the right", reviewRow.getUnclippedBoundsInRoot().left > restingLeft)
            compose.mainClock.advanceTimeBy(1_000)
            tab(R.string.history_submitted).performClick()
            compose.mainClock.advanceTimeBy(112)
            assertTrue("The outgoing results slide right", reviewRow.getUnclippedBoundsInRoot().left > restingLeft)
            assertTrue("The incoming results enter from the left", submittedRow.getUnclippedBoundsInRoot().left < restingLeft)
            compose.mainClock.advanceTimeBy(1_000)
            reviewTab.performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        reviewTab.assertIsSelected()
        reviewRow.assertExists()
        submittedRow.assertDoesNotExist()
    }

    @Test fun historyDateAndApplicationFiltersComposeWithBulkDeleteAndExport() {
        val now = System.currentTimeMillis()
        val todayId = java.util.UUID.randomUUID().toString()
        val oldId = java.util.UUID.randomUUID().toString()
        val state = ready().copy(
            history = listOf(
                item("injected", todayId).copy(createdAt = now),
                item("injected", oldId).copy(createdAt = now - 10L * 24 * 60 * 60 * 1000),
            ),
            historyText = mapOf(OutboxKey("host", "device", todayId) to "Today words", OutboxKey("host", "device", oldId) to "Old words"),
            historyApplications = mapOf(
                OutboxKey("host", "device", todayId) to seeyuer.sayin.data.ForegroundApplication("Chat"),
                OutboxKey("host", "device", oldId) to seeyuer.sayin.data.ForegroundApplication("Editor"),
            ),
        )
        val hidden = mutableListOf<List<OutboxKey>>()
        setTestContent { SayInTheme { Scaffold {
            MobileHistoryPage(state, action = { _, _ -> }, onHideHistory = { hidden += it })
        } } }
        compose.onNodeWithTag("history-filter-open").performClick()
        compose.onNodeWithTag("history-filter-sheet").assertExists()
        compose.onNodeWithTag("history-app-Editor").performClick()
        compose.onNodeWithTag("history-filter-apply").performClick()
        compose.onNodeWithTag("history-active-app").assertExists()
        compose.onNodeWithTag("history-text-$oldId").assertExists()
        compose.onNodeWithTag("history-text-$todayId").assertDoesNotExist()
        compose.onNodeWithTag("history-filter-open").performClick()
        compose.onNodeWithTag("history-app-all").performClick()
        compose.onNode(hasText(context.getString(R.string.history_date_today)) and hasClickAction()).performClick()
        compose.onNodeWithTag("history-filter-apply").performClick()
        compose.onNodeWithTag("history-active-date").assertExists()
        compose.onNodeWithTag("history-text-$todayId").assertExists()
        compose.onNodeWithTag("history-text-$oldId").assertDoesNotExist()
        compose.onNodeWithTag("history-filter-open").performClick()
        compose.onNodeWithTag("history-app-all").performClick()
        compose.onNode(hasText(context.getString(R.string.history_date_all)) and hasClickAction()).performClick()
        compose.onNodeWithTag("history-filter-apply").performClick()
        compose.onNodeWithTag("history-top-more").performClick()
        compose.onNodeWithText(context.getString(R.string.history_manage)).performClick()
        compose.onNodeWithTag("history-select-all").performClick()
        compose.onNodeWithTag("history-delete-selected").performClick()
        compose.onNodeWithText(context.getString(R.string.history_delete_multiple_help, 2)).assertExists()
        compose.onNodeWithTag("history-confirm-delete").performClick()
        assertEquals(listOf(listOf(OutboxKey("host", "device", todayId), OutboxKey("host", "device", oldId))), hidden)
    }

    @Test fun historyExportSheetRequiresALongEnoughBackupPassphrase() {
        val id = java.util.UUID.randomUUID().toString()
        val state = ready().copy(history = listOf(item("injected", id)), historyText = mapOf(OutboxKey("host", "device", id) to "Export me"))
        setTestContent { SayInTheme { Scaffold {
            MobileHistoryPage(state, action = { _, _ -> })
        } } }
        compose.onNodeWithTag("history-top-more").performClick()
        compose.onNodeWithText(context.getString(R.string.history_export)).performClick()
        compose.onNodeWithText(context.getString(R.string.history_export_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.history_export_encrypted)).performClick()
        compose.onNodeWithTag("history-passphrase").assertExists()
        compose.onNodeWithText(context.getString(R.string.history_export_encrypted_start)).performClick()
        compose.onNodeWithText(context.getString(R.string.history_export_passphrase_short)).assertExists()
    }

    @Test fun storageOpensDataOverviewAndFiltersEachHistoryCategory() {
        val text = item("injected", java.util.UUID.randomUUID().toString())
        val image = item("injected", java.util.UUID.randomUUID().toString()).copy(
            kind = "image", imageResource = java.util.UUID.randomUUID().toString(),
        )
        val state = ready().copy(history = listOf(text, image), historyText = mapOf(text.key to "Storage fixture"))
        setTestContent {
            SayInTheme { TestSayInContent(state, TextFieldValue(), {}, {}, { _, _ -> }, {}) }
        }
        compose.onNodeWithTag("nav-Settings").performClick()
        val storageTitle = context.getString(R.string.settings_storage)
        compose.onNodeWithTag("page-Settings").performScrollToNode(hasText(storageTitle))
        compose.onNodeWithText(storageTitle).performClick()
        compose.onNodeWithTag("settings-storage-data").performClick()
        val images = compose.onNodeWithTag("storage-data-StorageImages").assertIsDisplayed()
        val texts = compose.onNodeWithTag("storage-data-StorageText").assertIsDisplayed()
        val imageBounds = images.fetchSemanticsNode().boundsInRoot
        val textBounds = texts.fetchSemanticsNode().boundsInRoot
        assertEquals(imageBounds.top, textBounds.top, 1f)
        assertTrue(imageBounds.right <= textBounds.left || textBounds.right <= imageBounds.left)

        images.performClick()
        compose.onNodeWithTag("history-image-${image.id}").assertIsDisplayed()
        compose.onNodeWithTag("history-text-${text.id}").assertDoesNotExist()
        compose.onNodeWithTag("settings-back").performClick()
        texts.performClick()
        compose.onNodeWithTag("history-text-${text.id}").assertIsDisplayed()
        compose.onNodeWithTag("history-image-${image.id}").assertDoesNotExist()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-page-StorageData").assertIsDisplayed()
    }

    @Test fun settingsExposeModelManagementAndFloatingButtonOptions() {
        val modelRoot = File(context.cacheDir, "model-management-${java.util.UUID.randomUUID()}")
        val unbundled = seeyuer.sayin.translation.TranslationCatalog.read(context).defaultModel.copy(bundled = false)
        setTestContent(modelRoot) {
            SayInTheme { TestSayInContent(ready(), TextFieldValue(), {}, {}, { _, _ -> }, {}, translationModel = unbundled) }
        }
        compose.onNodeWithTag("nav-Settings").performClick()
        compose.onNodeWithText(context.getString(R.string.settings_voice_recognition)).performClick()
        selectRecognitionEngine(SpeakInputSource.Local)
        compose.onNodeWithTag("local-model-card-x-asr").assertExists()
        compose.onNodeWithTag("local-model-files-toggle-x-asr").assertDoesNotExist()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithText(context.getString(R.string.settings_translation)).performClick()
        compose.onNodeWithTag("local-model-card-hy-mt3-1.8b-q4").assertDoesNotExist()
        compose.onNodeWithTag("translation-manage-models").performClick()
        compose.onNodeWithTag("settings-page-LocalModels").assertExists()
        compose.onNodeWithTag("local-model-manage-hy-mt3-1.8b-q4").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("local-model-files-hy-mt3-1.8b-q4").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.local_model_scope)).assertExists()
        compose.onNodeWithTag("local-model-files-toggle-hy-mt3-1.8b-q4").performClick()
        compose.onNodeWithTag("local-model-files-hy-mt3-1.8b-q4").assertTextContains("Hy-MT3-1.8B-Q4_K_M.gguf", substring = true)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("local-model-manage-x-asr").performScrollTo().performClick()
        compose.onNodeWithTag("local-model-files-toggle-x-asr").performClick()
        compose.onNodeWithTag("local-model-files-x-asr").assertTextContains("encoder.onnx", substring = true)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-page-Translation").assertExists()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithText(context.getString(R.string.settings_floating_ball)).performClick()
        compose.onNodeWithTag("quick-ball").assertExists()
        compose.onNodeWithTag("ball-size").assertExists()
        compose.onNodeWithTag("ball-opacity").assertExists()
    }

    @Test fun translationSettingsSwitchOnlyAmongImportedModelsInline() {
        val modelRoot = File(context.cacheDir, "model-selection-${java.util.UUID.randomUUID()}")
        val catalog = seeyuer.sayin.translation.TranslationCatalog.read(context)
        val index = catalog.models.single { it.id == "index-translate-2b-q4" }
        val hy = catalog.models.single { it.id == "hy-mt3-1.8b-q4" }
        val imported = listOf(hy, index)
        try {
            // Sparse files exercise the installed-model inventory without loading native weights.
            for (model in imported) {
                val directory = File(modelRoot, "local-models/${model.id}").apply { mkdirs() }
                java.io.RandomAccessFile(File(directory, model.fileName), "rw").use { it.setLength(model.bytes) }
            }
            setTestContent(modelRoot) {
                SayInTheme {
                    TestSayInContent(ready(), TextFieldValue(), {}, {}, { _, _ -> }, {}, translationModel = hy)
                }
            }
            compose.onNodeWithTag("nav-Settings").performClick()
            compose.onNodeWithText(context.getString(R.string.settings_translation)).performClick()
            compose.waitUntil(5_000) { currentTestSession.localModels.initialized }
            compose.onNodeWithTag("local-model-card-${hy.id}").assertExists()
            compose.onNodeWithTag("local-model-use-${hy.id}").assertDoesNotExist()
            compose.onNodeWithTag("translation-manage-models").assertExists()
            catalog.models.filterNot { it in imported }.forEach {
                compose.onNodeWithTag("local-model-use-${it.id}").assertDoesNotExist()
            }
            compose.onNodeWithTag("local-model-use-${index.id}").performScrollTo().performClick()
            awaitConfigurationWrites()
            compose.onNodeWithTag("local-model-card-${index.id}").assertExists()
            compose.onNodeWithTag("local-model-use-${index.id}").assertDoesNotExist()
            compose.onNodeWithTag("local-model-card-${hy.id}").assertDoesNotExist()
            compose.onNodeWithTag("local-model-use-${hy.id}").assertExists()
            compose.onNodeWithTag("local-model-use-${hy.id}").performScrollTo().performClick()
            awaitConfigurationWrites()
            compose.onNodeWithTag("local-model-card-${hy.id}").assertExists()
            compose.onNodeWithTag("local-model-use-${index.id}").assertExists()
        } finally {
            modelRoot.deleteRecursively()
        }
    }

    @Test fun sharedTextLoadsIntoAnEmptyDraft() {
        var draft by mutableStateOf(TextFieldValue())
        setTestContent {
            SayInTheme { TestSayInContent(ready(), draft, { draft = it }, {}, { _, _ -> }, {},
                sharedText = "来自浏览器的分享", shareVersion = 1) }
        }
        compose.waitUntil(5_000) { draft.text == "来自浏览器的分享" }
        compose.onNodeWithTag("draft").assertTextContains("来自浏览器的分享")
    }

    @Test fun sharedTextAsksBeforeReplacingExistingDraft() {
        var draft by mutableStateOf(TextFieldValue("现有草稿"))
        setTestContent {
            SayInTheme { TestSayInContent(ready(), draft, { draft = it }, {}, { _, _ -> }, {},
                sharedText = "新的分享文本", shareVersion = 1) }
        }
        compose.onNodeWithText(context.getString(R.string.share_text_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.share_text_replace)).performClick()
        compose.waitUntil(5_000) { draft.text == "新的分享文本" }
        compose.onNodeWithTag("draft").assertTextContains("新的分享文本")
    }

    @Test fun historyImageFitsCardAndOpensLargerPreviewWithoutSending() {
        val id = java.util.UUID.randomUUID().toString()
        val requests = mutableListOf<Int>()
        val bitmap = Bitmap.createBitmap(1200, 2400, Bitmap.Config.ARGB_8888)
        val state = ready().copy(history = listOf(item("injected", id).copy(kind = "image")))
        setTestContent { SayInTheme { Scaffold {
            MobileHistoryPage(state, action = { _, _ -> error("Preview cannot send") }, loadImage = { _, edge -> requests += edge; bitmap })
        } } }
        compose.waitUntil(5000) { 256 in requests }
        compose.onNodeWithTag("history-image-$id").assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp).performClick()
        compose.waitUntil(5000) { 1600 in requests }
        compose.onNodeWithText(context.getString(R.string.history_image_submitted_help)).assertExists()
        compose.onNodeWithTag("history-expand-image").performScrollTo().performClick()
        compose.onNodeWithTag("image-preview-dialog").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.image_close)).performClick()
        compose.onNodeWithTag("image-preview-dialog").assertDoesNotExist()
        compose.onNodeWithTag("history-details-sheet").assertIsDisplayed()
    }
    // MIUI blocks ActivityScenario launches from a background instrumentation process.
    // Bring the debug-only empty host to the foreground through shell before each rule.
    @get:Rule(order = 0) val foregroundHost = object : ExternalResource() {
        override fun before() {
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "am start -W -n ${InstrumentationRegistry.getInstrumentation().targetContext.packageName}/androidx.activity.ComponentActivity"
            ).use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun keepTestActivityVisible() {
        resetIsolatedConfiguration()
        compose.runOnUiThread {
            compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        configureWindow()
    }
    private fun configureWindow() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    @After fun resetKeyboard() {
        compose.runOnUiThread {
            androidx.core.view.WindowInsetsControllerCompat(compose.activity.window, compose.activity.window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
    }
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var testFocusManager: FocusManager

    @Test fun unconfiguredCloudOpensSetupWithoutRecordingOrSending() {
        var setups = 0
        var sends = 0
        setTestContent {
            SayInTheme {
                TestSpeakPage(ready(), TextFieldValue("保留草稿"), {}, { sends++ },
                    SpeakInputSource.Cloud, {}, SpeakSendMode.Automatic, {},
                    cloudConfig = null, onConfigureCloud = { setups++ })
            }
        }
        compose.onNodeWithTag("input-source-Cloud").assertDoesNotExist()
        compose.onNodeWithTag("start-cloud-asr").performClick()
        compose.onNodeWithTag("draft").assertTextContains("保留草稿")
        assertEquals(1, setups)
        assertEquals(0, sends)
    }

    @Test fun tabsPreserveDraftAndNeverTriggerTransportActions() {
        var sends = 0
        var actions = 0
        setTestContent {
            var draft by remember { mutableStateOf(TextFieldValue("Draft 原文")) }
            SayInTheme {
                TestSayInContent(ClientState(connection = Connection.OFFLINE), draft, { draft = it },
                    { sends++ }, { _, _ -> actions++ }, { Text("Pairing slot") })
            }
        }
        compose.onNodeWithTag("draft").performTextInput(" + edit")
        closeKeyboard()
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("nav-History").fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            screenshot("tabs-after-ime")
            File(context.filesDir, "ui-verification/tabs-after-ime.txt").writeText(
                "keyboardVisible=${keyboardVisible()}\n" + compose.onRoot().printToString())
            throw failure
        }
        for (tab in listOf("History", "Connection", "Settings", "Speak")) {
            compose.onNodeWithTag("nav-$tab").performClick()
            compose.onNodeWithTag("page-$tab").assertIsDisplayed()
        }
        compose.onNodeWithTag("draft").assertTextContains("Draft 原文", substring = true)
        compose.onNodeWithTag("send-draft").assertIsDisplayed().assertIsEnabled()
        assertEquals(0, sends)
        assertEquals(0, actions)
    }

    @Test fun sendRequiresExplicitClickAndReadyReceiver() {
        val target = seeyuer.sayin.data.PairedTarget("host", "device", "192.168.1.23", 7788)
        var state by mutableStateOf(ready().copy(pairedTargets = listOf(target), selectedHostId = target.hostId))
        var sends = 0
        setTestContent {
            SayInTheme {
                TestSayInContent(state, TextFieldValue("confirm me"), {}, {
                    assertTrue(currentTestSession.markSubmitted())
                    sends++
                }, { _, _ -> }, {})
            }
        }
        compose.onNodeWithTag("nav-History").performClick()
        compose.onNodeWithTag("nav-Speak").performClick()
        assertEquals(0, sends)
        compose.onNodeWithTag("send-draft").assertIsDisplayed().performClick()
        assertEquals(1, sends)
        val receipt = compose.onNodeWithTag("current-receipt")
        receipt.assertTextEquals(context.getString(R.string.speak_sending))
        compose.runOnIdle {
            val request = checkNotNull(currentTestSession.submitted)
            state = state.copy(history = listOf(item("accepted", request.id)))
        }
        receipt.assertTextEquals(context.getString(R.string.receipt_accepted))
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { state = state.copy(history = state.history.map { it.copy(state = "injected") }) }
            compose.mainClock.advanceTimeBy(160)
            receipt.assertTextEquals(context.getString(R.string.receipt_injected))
            compose.mainClock.advanceTimeBy(1_000)
            receipt.assertDoesNotExist()
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun uncertainReceiptHasNoRetryAndReviewQueriesOriginalIdentity() {
        val callbacks = mutableListOf<Pair<OutboxKey, String>>()
        val unknown = item("review", "review-id")
        val uncertain = item("uncertain", "uncertain-id")
        setTestContent {
            SayInTheme {
                TestSayInContent(ready().copy(history = listOf(unknown, uncertain)), TextFieldValue(), {}, {},
                    { id, action -> callbacks += id to action }, {})
            }
        }
        compose.onNodeWithTag("nav-History").performClick()
        compose.onAllNodesWithText(context.getString(R.string.retry_same_request)).assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.speak_query)).performScrollTo().performClick()
        assertEquals(listOf(unknown.key to "query"), callbacks)
        compose.onNodeWithTag("history-action-${uncertain.id}").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.uncertain_warning)).performScrollTo().assertIsDisplayed()
    }

    @Test fun productionPagesRenderInBothLanguagesAndThemesWithLargeText() {
        var locale by mutableStateOf("zh-Hans")
        var dark by mutableStateOf(false)
        var fontScale by mutableFloatStateOf(1f)
        setTestContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocales(LocaleList.forLanguageTags(locale)) }
            val localized = context.createConfigurationContext(configuration)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration,
                LocalDensity provides Density(density.density, fontScale)) {
                SayInTheme(dark) {
                    TestSayInContent(ready().copy(history = listOf(item("injected", "12345678"))),
                        TextFieldValue("在手机说话，文字直达电脑。"), {}, {}, { _, _ -> },
                        { Action(R.string.scan_qr, primary = true) {}; Action(R.string.use_pair_code) {} })
                }
            }
        }
        val output = File(context.filesDir, "ui-verification").apply { mkdirs() }
        for (language in listOf("zh-Hans", "en")) {
            for (night in listOf(false, true)) {
                compose.runOnIdle { locale = language; dark = night }
                for (page in listOf("Speak", "History", "Connection", "Settings")) {
                    compose.onNodeWithTag("nav-$page").performClick()
                    compose.onNodeWithTag("page-$page").assertIsDisplayed()
                    val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
                    File(output, "$language-${if (night) "dark" else "light"}-$page.png").outputStream().use {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
            }
        }
        compose.runOnIdle { fontScale = 1.5f }
        for (page in listOf("Speak", "History", "Connection", "Settings")) {
            compose.onNodeWithTag("nav-$page").performClick()
            compose.onNodeWithTag("page-$page").assertIsDisplayed()
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(output, "en-dark-large-$page.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (page == "Speak") {
                openRecognitionSettings()
                compose.onNodeWithTag("settings-page-Recognition").assertIsDisplayed()
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.waitForIdle()
            }
        }
    }

    @Test fun connectionScenariosKeepDraftAndOnlyExplicitReconnectCallsTransport() {
        var state by mutableStateOf(ClientState(connection = Connection.OFFLINE))
        var reconnects = 0
        var sends = 0
        setTestContent {
            var draft by remember { mutableStateOf(TextFieldValue("Offline draft")) }
            SayInTheme {
                TestSayInContent(state, draft, { draft = it }, { sends++ }, { _, _ -> }, {},
                    onReconnect = { reconnects++ })
            }
        }
        compose.onNodeWithTag("draft").performTextInput(" edit")
        closeKeyboard()
        compose.onNodeWithTag("send-draft").performClick()
        compose.onNodeWithTag("connection-sheet").assertIsDisplayed()
        assertEquals(0, reconnects)
        assertEquals(0, sends)
        compose.onNodeWithTag("close-connection").performClick()
        compose.runOnIdle { state = ready().copy(connection = Connection.OFFLINE) }
        compose.onNodeWithTag("speak-connect-action").performClick()
        assertEquals(0, reconnects)
        compose.onNodeWithText(context.getString(R.string.reconnect)).performClick()
        assertEquals(1, reconnects)
        compose.runOnIdle { state = ready() }
        compose.onNodeWithTag("close-connection").performClick()
        compose.onNodeWithTag("draft").assertTextContains("Offline draft", substring = true)
        for (blocked in listOf(ready().copy(paused = true), ready().copy(active = false),
            ready().copy(target = null), ready().copy(recovering = true), ready().copy(storageHealthy = false))) {
            compose.runOnIdle { state = blocked }
            compose.onNodeWithTag("send-draft").performClick()
            compose.onNodeWithTag("connection-sheet").assertIsDisplayed()
            assertEquals(0, sends)
            compose.onNodeWithTag("close-connection").performClick()
        }
    }

    @Test fun keyboardKeepsEditorAndSendVisibleWithoutSending() = verifyKeyboardLayout("speak-keyboard")

    @Test fun landscapeKeyboardKeepsEditorAndSendVisibleWithoutSending() {
        compose.runOnUiThread {
            compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        configureWindow()
        verifyKeyboardLayout("speak-keyboard-landscape")
    }

    private fun verifyKeyboardLayout(evidence: String) {
        var sends = 0
        setTestContent {
            // A committed sentence/cursor boundary avoids AOSP LatinIME
            // reopening an existing word as an active composing span on focus.
            // Composition blocking is exercised by the speaking state tests.
            var draft by remember { mutableStateOf(TextFieldValue("Review this text.", TextRange(17))) }
            SayInTheme {
                TestSayInContent(ready(), draft, { draft = it }, { sends++ }, { _, _ -> }, {})
            }
        }
        compose.onNodeWithTag("open-keyboard").performClick()
        compose.waitUntil(10_000) { keyboardVisible() }
        // Platform visibility changes before animated Compose insets settle.
        // Assert the actual app layout after it has consumed those insets.
        compose.waitForIdle()
        screenshot(evidence)
        File(context.filesDir, "ui-verification/$evidence.txt").writeText(
            "ime=" + ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.ime()) +
                "\n" + compose.onRoot().printToString())
        compose.onNodeWithTag("nav-Speak").assertExists()
        compose.onNodeWithTag("draft").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithTag("send-draft").assertIsDisplayed().assertIsEnabled()
        assertTrue("Editor must fit at least one complete text line with the IME open",
            compose.onNodeWithTag("draft").fetchSemanticsNode().boundsInRoot.height >= 34 * compose.activity.resources.displayMetrics.density)
        assertTrue(compose.onNodeWithTag("draft").fetchSemanticsNode().boundsInRoot.bottom <=
            compose.onNodeWithTag("send-draft").fetchSemanticsNode().boundsInRoot.top)
        screenshot(evidence)
        assertEquals(0, sends)
        compose.onNodeWithTag("send-draft").performClick()
        assertEquals(1, sends)
        closeKeyboard()
        compose.onNodeWithTag("nav-Speak").assertIsDisplayed()
        compose.onNodeWithTag("draft").assertTextEquals("Review this text.")
    }

    @Test fun compactLargeTextKeepsSendVisibleAndEditable() {
        val original = "first line\n" + "long draft ".repeat(200)
        setTestContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                Box(Modifier.size(width = 320.dp, height = 440.dp)) {
                    SayInTheme {
                        TestSayInContent(ready(), TextFieldValue(original), {}, {}, { _, _ -> }, {})
                    }
                }
            }
        }
        compose.onNodeWithTag("send-draft").assertIsDisplayed().assertIsEnabled()
        val editorHeight = compose.onNodeWithTag("draft").fetchSemanticsNode().boundsInRoot.height
        val lineHeight = 34 * 1.5f * compose.activity.resources.displayMetrics.density
        assertTrue("Compact editor must fit a full line at 150% text size ($editorHeight >= $lineHeight)", editorHeight >= lineHeight)
        screenshot("speak-compact-large")
    }

    @Test fun emptyAndOversizedDraftCannotSendButRemainEditable() {
        var draft by mutableStateOf(TextFieldValue())
        setTestContent {
            SayInTheme { TestSayInContent(ready(), draft, { draft = it }, {}, { _, _ -> }, {}) }
        }
        compose.onNodeWithTag("draft").assertIsDisplayed()
        compose.onNodeWithTag("send-draft").assertDoesNotExist()
        compose.runOnIdle { draft = TextFieldValue("a".repeat(4001)) }
        compose.onNodeWithTag("send-draft").assertIsNotEnabled()
        compose.runOnIdle { draft = TextFieldValue("a".repeat(4000)) }
        compose.onNodeWithTag("send-draft").assertIsEnabled()
    }

    @Test fun bothSourcesShareDraftSelectionAndSendingWithoutStartingRecording() {
        val original = TextFieldValue("共同的草稿", TextRange(4, 2))
        var draft by mutableStateOf(original)
        var sends = 0
        var dark by mutableStateOf(false)
        setTestContent {
            SayInTheme(dark = dark) {
                TestSayInContent(ready(), draft, { draft = it }, { sends++ }, { _, _ -> }, {})
            }
        }
        compose.onNodeWithTag("input-source-Keyboard").assertDoesNotExist()
        openRecognitionSettings()
        compose.onNodeWithTag("settings-recognition-engine").assertIsDisplayed()
        selectRecognitionEngine(SpeakInputSource.Local)
        compose.onNodeWithText(context.getString(R.string.settings_engine_local)).assertIsSelected()
        screenshot("recognition-segments-light")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("nav-Speak").performClick()
        compose.onNodeWithTag("start-local-asr").assertIsDisplayed()
        compose.onNodeWithTag("draft").assertTextContains(original.text)
        openRecognitionSettings()
        compose.onNodeWithText(context.getString(R.string.settings_engine_local)).assertExists()
        compose.runOnIdle { dark = true }
        val indicator = compose.onNodeWithTag("recognition-mode-indicator")
        val start = indicator.getUnclippedBoundsInRoot().left
        compose.mainClock.autoAdvance = false
        try {
            selectRecognitionEngine(SpeakInputSource.Cloud)
            compose.mainClock.advanceTimeBy(80)
            val first = indicator.getUnclippedBoundsInRoot().left
            compose.mainClock.advanceTimeBy(48)
            val second = indicator.getUnclippedBoundsInRoot().left
            compose.mainClock.advanceTimeBy(48)
            val beforeReverse = indicator.getUnclippedBoundsInRoot().left

            selectRecognitionEngine(SpeakInputSource.Local)
            compose.mainClock.advanceTimeBy(80)
            val afterReverse = indicator.getUnclippedBoundsInRoot().left
            compose.mainClock.advanceTimeBy(240)
            val returned = indicator.getUnclippedBoundsInRoot().left

            selectRecognitionEngine(SpeakInputSource.Cloud)
            compose.mainClock.advanceTimeBy(240)
            val end = indicator.getUnclippedBoundsInRoot().left
            assertTrue("The indicator moves through the track before settling", start < first && beforeReverse < end)
            val expectedStep = (end - start).value * 48f / 200f
            assertEquals("First 48 ms of linear motion", expectedStep, (second - first).value, 2f)
            assertEquals("Next 48 ms of linear motion", expectedStep, (beforeReverse - second).value, 2f)
            assertTrue("The indicator reverses in place", start < afterReverse && afterReverse < beforeReverse)
            assertEquals("The indicator returns to the offline segment", start.value, returned.value, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText(context.getString(R.string.settings_engine_cloud)).assertIsSelected()
        compose.onNodeWithTag("cloud-provider-Doubao").assertIsDisplayed()
        compose.runOnIdle { assertEquals(SpeakInputSource.Cloud, currentTestSession.lastVoiceSource) }
        screenshot("recognition-segments-dark")
        compose.runOnIdle { currentTestSession.selectSource(SpeakInputSource.Keyboard) }
        awaitConfigurationWrites()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("nav-Speak").performClick()
        compose.runOnIdle { assertEquals(original, draft); assertEquals(0, sends) }
        compose.onNodeWithTag("send-draft").performClick()
        assertEquals(1, sends)
    }

    @Test fun offlineRecognitionListsAndSwitchesImportedModelsInline() {
        val modelRoot = File(context.cacheDir, "recognition-selection-${java.util.UUID.randomUUID()}")
        val catalog = seeyuer.sayin.models.LocalModelCatalog(context, seeyuer.sayin.translation.TranslationCatalog.read(context))
        val imported = catalog.recognition.filter { it.id in setOf("qwen-06", "qwen-17") }
        val copiedDirectory = File(modelRoot, "local-models/qwen-06")
        val referencedDirectory = File(modelRoot, "external/qwen-17")
        try {
            // Match the installed inventory without running inference or allocating model contents.
            for (model in imported) for (file in model.files) {
                val directory = if (model.id == "qwen-06") copiedDirectory else referencedDirectory
                val target = File(directory, file.path)
                target.parentFile?.mkdirs()
                java.io.RandomAccessFile(target, "rw").use { it.setLength(file.bytes) }
            }
            File(modelRoot, "local-models/.ref-qwen-17.txt").writeText(referencedDirectory.absolutePath)
            setTestContent(modelRoot) {
                SayInTheme(dark = false) {
                    TestSayInContent(ready(), TextFieldValue(), {}, {}, { _, _ -> }, {})
                }
            }
            openRecognitionSettings()
            selectRecognitionEngine(SpeakInputSource.Local)
            compose.waitUntil(5_000) { currentTestSession.localModels.initialized }
            compose.onNodeWithTag("local-model-card-x-asr").assertIsDisplayed()
            compose.onNodeWithTag("local-model-use-x-asr").assertDoesNotExist()
            compose.onNodeWithTag("local-model-use-fun-int8").assertDoesNotExist()
            compose.onNodeWithTag("local-model-use-qwen-17").assertExists()
            screenshot("recognition-offline-models")
            compose.onNodeWithTag("local-model-details-x-asr").performClick()
            compose.onNodeWithTag("settings-page-LocalModelDetails").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.local_model_detail_bundled)).assertExists()
            compose.onNodeWithTag("local-model-copy-path").assertDoesNotExist()
            compose.onNodeWithTag("settings-back").performClick()
            compose.onNodeWithTag("local-model-card-x-asr").assertIsDisplayed()
            compose.onNodeWithTag("local-model-use-qwen-06").performScrollTo().performClick()
            compose.waitUntil(5_000) { currentTestSession.currentRecognitionModel.id == "qwen-06" }
            compose.onNodeWithTag("local-model-card-qwen-06").assertExists()
            compose.onNodeWithTag("local-model-use-qwen-06").assertDoesNotExist()
            compose.onNodeWithTag("local-model-details-qwen-06").performScrollTo().performClick()
            val path = compose.onNodeWithTag("local-model-detail-path")
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("local-model-detail-path").fetchSemanticsNodes().isNotEmpty() }
            path.assertTextEquals(copiedDirectory.absolutePath)
            compose.onNodeWithTag("local-model-copy-path").assertExists()
            compose.onNodeWithTag("local-model-source-${R.string.local_model_hf}").assertExists()
            compose.onNodeWithTag("settings-back").performClick()
            compose.onNodeWithTag("local-model-use-qwen-17").performScrollTo().performClick()
            compose.waitUntil(5_000) { currentTestSession.currentRecognitionModel.id == "qwen-17" }
            compose.onNodeWithTag("local-model-details-qwen-17").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("local-model-detail-path").fetchSemanticsNodes().isNotEmpty() }
            path.assertTextEquals(referencedDirectory.absolutePath)
            compose.onNodeWithText(context.getString(R.string.local_model_import_mode_reference)).assertExists()
            compose.onNodeWithTag("settings-back").performClick()
            compose.onNodeWithTag("recognition-manage-models").performScrollTo().performClick()
            compose.onNodeWithTag("settings-page-LocalModels").assertExists()
        } finally {
            modelRoot.deleteRecursively()
        }
    }

    @Test fun smartSendRequiresFinishAndDisconnectCancelsWithoutRearming() {
        var state by mutableStateOf(ready())
        var sends = 0
        setTestContent {
            var draft by remember { mutableStateOf(TextFieldValue("运行测试")) }
            SayInTheme { TestSayInContent(state, draft, { draft = it }, { sends++ }, { _, _ -> }, {}) }
        }
        enableAutomaticSending()
        compose.onNodeWithTag("cancel-auto-send").assertDoesNotExist()
        compose.onNodeWithTag("send-draft").performClick()
        compose.onNodeWithTag("cancel-auto-send").assertIsDisplayed()
        compose.runOnIdle { state = ready().copy(connection = Connection.OFFLINE) }
        compose.onNodeWithTag("cancel-auto-send").assertDoesNotExist()
        compose.runOnIdle { state = ready() }
        compose.onNodeWithTag("cancel-auto-send").assertDoesNotExist()
        assertEquals(0, sends)
    }

    @Test fun connectionSheetTracksDesktopGateWithoutRemoteResumeOrSending() {
        var state by mutableStateOf(ready())
        var sends = 0
        var reconnects = 0
        setTestContent {
            SayInTheme {
                TestSayInContent(state, TextFieldValue("保留草稿"), {}, { sends++ }, { _, _ -> }, {}, { reconnects++ })
            }
        }
        compose.onNodeWithTag("speak-connect-action").performClick()
        compose.onNodeWithTag("connection-sheet").assertIsDisplayed()
        screenshot("connection-ready")
        assertEquals(0, reconnects)
        compose.runOnIdle { state = ready().copy(paused = true, pauseReason = "outcome_review_required") }
        compose.onNodeWithTag("connection-receive-status").assertTextEquals(context.getString(R.string.connection_review_label))
        screenshot("connection-review")
        compose.onNodeWithText(context.getString(R.string.resume_input)).assertDoesNotExist()
        compose.onNodeWithTag("close-connection").performClick()
        compose.onNodeWithTag("draft").assertTextContains("保留草稿")
        assertEquals(0, sends)
    }

    @Test fun pairingCodeIsAlternativeAndWaitsForDesktopApproval() {
        var state by mutableStateOf(ClientState(connection = Connection.OFFLINE))
        var scans = 0
        var codeRequests = 0
        setTestContent {
            SayInTheme {
                TestSayInContent(state, TextFieldValue(), {}, {}, { _, _ -> }, {
                    ConnectionActions(state, { scans++ }, { address, port, code ->
                        assertEquals("192.168.1.23", address); assertEquals("7788", port); assertEquals("12345678", code)
                        codeRequests++; state = state.copy(connection = Connection.APPROVAL)
                    }, {}, { _, _ -> }, {})
                })
            }
        }
        compose.onNodeWithTag("speak-connect-action").performClick()
        compose.onNodeWithText(context.getString(R.string.scan_qr)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.use_pair_code)).performClick()
        screenshot("connection-code")
        compose.onNodeWithTag("computer-address").performTextInput("192.168.1.23:7788")
        compose.onNodeWithTag("pairing-code").performTextInput("12345678")
        closeKeyboard()
        compose.onNodeWithText(context.getString(R.string.pair_computer)).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.approve_on_computer)).assertIsDisplayed()
        screenshot("connection-approval")
        assertEquals(1, codeRequests); assertEquals(0, scans)
        assertEquals(Connection.APPROVAL, state.connection)
    }

    @Test fun openingConnectionCancelsAutomaticSending() {
        var sends = 0
        setTestContent {
            SayInTheme { TestSayInContent(ready(), TextFieldValue("运行测试"), {}, { sends++ }, { _, _ -> }, {}) }
        }
        enableAutomaticSending()
        compose.onNodeWithTag("send-draft").performClick()
        compose.onNodeWithTag("cancel-auto-send").assertIsDisplayed()
        compose.onNodeWithTag("speak-connect-action").performClick()
        compose.onNodeWithTag("close-connection").performClick()
        compose.onNodeWithTag("cancel-auto-send").assertDoesNotExist()
        assertEquals(0, sends)
    }

    @Test fun draftToolbarUsesSavedOrderAndVisibility() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        try {
            val order = listOf(DraftTool.Clear) + original.map { it.tool }.filter { it != DraftTool.Clear }
            DraftTools.replace(context, DraftToolSurface.Page, order.map { DraftToolEntry(it, it != DraftTool.Image) })
            setTestContent {
                SayInTheme {
                    TestSpeakPage(ready(), TextFieldValue("保留草稿"), {}, {}, SpeakInputSource.Keyboard, {},
                        SpeakSendMode.Manual, {})
                }
            }
            compose.onNodeWithTag("choose-image").assertDoesNotExist()
            compose.onNodeWithTag("clear-draft").assertExists()
            val clearLeft = compose.onNodeWithTag("clear-draft").fetchSemanticsNode().boundsInRoot.left
            val assistLeft = compose.onNodeWithTag("open-assist").fetchSemanticsNode().boundsInRoot.left
            assertTrue("saved order must place Clear left of Assist", clearLeft < assistLeft)
            compose.onNodeWithTag("draft").assertTextContains("保留草稿")
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun shortDraftToolRowFollowsTheSideChoice() {
        val originalEntries = DraftTools.entriesFor(DraftToolSurface.Page).value
        val originalSide = DraftTools.sideFor(DraftToolSurface.Page).value
        try {
            DraftTools.replace(context, DraftToolSurface.Page, DraftTools.entriesFor(DraftToolSurface.Page).value.map {
                DraftToolEntry(it.tool, it.tool in setOf(DraftTool.Assist, DraftTool.Image, DraftTool.Clear))
            })
            DraftTools.setSide(context, DraftToolSurface.Page, DraftToolSide.Start)
            awaitConfigurationWrites()
            setTestContent {
                SayInTheme {
                    TestSpeakPage(ready(), TextFieldValue("保留草稿"), {}, {}, SpeakInputSource.Keyboard, {},
                        SpeakSendMode.Manual, {})
                }
            }
            val startLeft = compose.onNodeWithTag("open-assist").fetchSemanticsNode().boundsInRoot.left
            screenshot("draft-toolbar-short-start")
            compose.runOnIdle { DraftTools.setSide(context, DraftToolSurface.Page, DraftToolSide.End) }
            awaitConfigurationWrites()
            val endLeft = compose.onNodeWithTag("open-assist").fetchSemanticsNode().boundsInRoot.left
            screenshot("draft-toolbar-short-end")
            assertTrue("an end-aligned short row moves the first tool to the other edge", endLeft > startLeft + 100f)
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, originalEntries)
            DraftTools.setSide(context, DraftToolSurface.Page, originalSide)
        }
    }

    private fun revealDraftTool(tag: String): SemanticsNodeInteraction {
        val scroll = compose.onNodeWithTag("settings-draft-toolbar-content")
        val target = compose.onNodeWithTag(tag)
        val viewport = scroll.fetchSemanticsNode().boundsInRoot
        val node = target.fetchSemanticsNode()
        val delta = node.positionInRoot.y + node.size.height / 2f - viewport.center.y
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
        return target.assertIsDisplayed()
    }

    @Test fun draftToolbarSettingsTogglesVisibilityAndRestoresDefaults() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        val originalSide = DraftTools.sideFor(DraftToolSurface.Page).value
        val originalQuick = DraftTools.entriesFor(DraftToolSurface.Quick).value
        val originalQuickSide = DraftTools.sideFor(DraftToolSurface.Quick).value
        val hints = context.getSharedPreferences("presentation", 0)
        val originalHint = hints.all["draft_settings_hint_seen"] as? Boolean
        hints.edit().putBoolean("draft_settings_hint_seen", true).commit()
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            DraftTools.reset(context, DraftToolSurface.Quick)
            compose.setContent { SayInTheme { DraftSettingsPage(Modifier.fillMaxSize()) } }
            compose.onNodeWithTag("draft-toolbar-jump").assertDoesNotExist()
            compose.onNodeWithTag("settings-draft-tab-toolbar").performClick()
            val reset = compose.onNodeWithTag("settings-draft-tools-reset")
            reset.performScrollTo()
            reset.assertIsNotEnabled()
            compose.onNodeWithTag("draft-preview-tools").assertIsDisplayed()
            compose.onNodeWithTag("draft-preview-tool-copy").assertIsDisplayed()
            compose.onNodeWithTag("draft-side-right").assertDoesNotExist()
            fun toggleOff(id: String) {
                val tag = "draft-tool-tile-$id"
                val tile = revealDraftTool(tag).assertIsOn().performClick()
                awaitConfigurationWrites()
                tile.assertIsOff()
            }
            // Leave three tools visible to reveal the short-row options.
            defaultDraftTools().filter { it.visible && it.tool !in setOf(DraftTool.Assist, DraftTool.Image, DraftTool.Clear) }
                .forEach { toggleOff(it.tool.id) }
            compose.waitForIdle()
            compose.onNodeWithTag("draft-preview-tool-copy").assertDoesNotExist()
            compose.onNodeWithTag("draft-preview-tool-assist").assertIsDisplayed()
            assertEquals(3, DraftTools.entriesFor(DraftToolSurface.Page).value.count { it.visible })
            assertEquals(DraftTool.entries, DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool })
            assertFalse(DraftTools.entriesFor(DraftToolSurface.Page).value.first { it.tool == DraftTool.Copy }.visible)
            compose.onNodeWithTag("draft-side-right").performScrollTo()
            compose.onNodeWithTag("draft-side-right").assertExists()
            screenshot("draft-toolbar-settings")
            compose.onNodeWithTag("draft-side-right").performClick()
            awaitConfigurationWrites()
            assertEquals(DraftToolSide.End, DraftTools.sideFor(DraftToolSurface.Page).value)
            reset.performScrollTo()
            reset.assertIsEnabled().performClick()
            awaitConfigurationWrites()
            reset.assertIsNotEnabled()
            assertEquals(defaultDraftTools(), DraftTools.entriesFor(DraftToolSurface.Page).value)
            assertEquals(DraftTool.entries.map { it.id }, DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id })
            assertEquals(DraftToolSide.Start, DraftTools.sideFor(DraftToolSurface.Page).value)
            compose.onNodeWithTag("draft-preview-tool-copy").assertIsDisplayed()
            compose.onNodeWithTag("draft-side-right").assertDoesNotExist()

            // The quick card keeps its own profile; editing it must not touch the page list.
            val pageBeforeQuickEdit = DraftTools.entriesFor(DraftToolSurface.Page).value
            compose.onNodeWithText(context.getString(R.string.settings_surface_quick)).performClick()
            compose.waitForIdle()
            assertEquals(5, DraftTools.entriesFor(DraftToolSurface.Quick).value.count { it.visible })
            compose.waitForIdle()
            val copy = revealDraftTool("draft-tool-tile-copy")
            val copyBounds = copy.assertIsOn().fetchSemanticsNode().boundsInRoot
            copy.performTouchInput { click() }
            awaitConfigurationWrites()
            assertEquals(copyBounds, copy.assertIsOff().fetchSemanticsNode().boundsInRoot)
            assertFalse(DraftTools.entriesFor(DraftToolSurface.Quick).value.first { it.tool == DraftTool.Copy }.visible)
            copy.performTouchInput { click() }
            awaitConfigurationWrites()
            assertEquals(copyBounds, copy.assertIsOn().fetchSemanticsNode().boundsInRoot)
            assertEquals(defaultQuickDraftTools(), DraftTools.entriesFor(DraftToolSurface.Quick).value)
            assertEquals(pageBeforeQuickEdit, DraftTools.entriesFor(DraftToolSurface.Page).value)
            reset.performScrollTo()
            reset.assertIsNotEnabled()
            revealDraftTool("draft-tool-tile-copy")
            copy.performTouchInput { click() }
            awaitConfigurationWrites()
            reset.performScrollTo()
            reset.assertIsEnabled().performClick()
            awaitConfigurationWrites()
            reset.assertIsNotEnabled()
            assertEquals(defaultQuickDraftTools(), DraftTools.entriesFor(DraftToolSurface.Quick).value)
            assertEquals(DraftToolSide.Start, DraftTools.sideFor(DraftToolSurface.Quick).value)
            screenshot("draft-toolbar-quick-settings")
        } finally {
            hints.edit().apply {
                if (originalHint == null) remove("draft_settings_hint_seen")
                else putBoolean("draft_settings_hint_seen", originalHint)
            }.commit()
            DraftTools.replace(context, DraftToolSurface.Page, original)
            DraftTools.setSide(context, DraftToolSurface.Page, originalSide)
            DraftTools.replace(context, DraftToolSurface.Quick, originalQuick)
            DraftTools.setSide(context, DraftToolSurface.Quick, originalQuickSide)
        }
    }

    @Test fun sendModeShortcutChangesTheSessionPolicy() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        val originalQuick = DraftTools.entriesFor(DraftToolSurface.Quick).value
        val quick = mutableStateOf(true)
        val externalEntry = androidx.compose.runtime.mutableIntStateOf(0)
        var sends = 0
        var requestedSettings: SettingsRoute? = null
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            DraftTools.replace(context, DraftToolSurface.Quick, originalQuick.map {
                if (it.tool == DraftTool.SendMode) it.copy(visible = true) else it
            })
            setTestContent {
                SayInTheme {
                    val context = LocalContext.current
                    val session = remember {
                        SpeakSession(context, TextFieldValue("保留草稿"), {}).also {
                            it.selectSource(SpeakInputSource.Keyboard)
                            it.changeSendMode(SpeakSendMode.Manual)
                        }
                    }
                    currentTestSession = session
                    SideEffect { session.onSendReady = { _, _ -> sends++ } }
                    DisposableEffect(session) { onDispose { session.close() } }
                    SayInContent(ready(), session, rememberTestPhraseLibrary(), { sends++ }, { _, _ -> }, { _, _ -> },
                        quick = quick.value, onExpand = { requestedSettings = it },
                        openSettings = requestedSettings.takeIf { externalEntry.intValue > 0 },
                        entryVersion = externalEntry.intValue)
                }
            }
            val sheet = compose.onNodeWithTag("send-mode-sheet")
            val manual = compose.onNodeWithText(context.getString(R.string.settings_policy_manual))
            val automatic = compose.onNodeWithText(context.getString(R.string.settings_policy_auto))
            val wait = compose.onNodeWithTag("send-mode-wait")
            val override = compose.onNodeWithText(context.getString(R.string.draft_tool_send_mode_override))
            for (isQuick in listOf(true, false)) {
                val surface = if (isQuick) "quick" else "page"
                compose.runOnIdle { quick.value = isQuick }
                compose.onNodeWithTag("send-mode").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("send-mode-tabs").fetchSemanticsNodes().isNotEmpty()
                }
                sheet.assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.mobile_send_mode)).assertIsDisplayed()
                compose.onNodeWithTag("send-mode-settings").assertIsDisplayed()
                manual.assertIsSelected()
                wait.assertIsDisplayed().assertIsNotEnabled()
                val originalDelay = compose.runOnIdle { currentTestSession.autoSendSeconds }
                val newDelay = if (originalDelay == SpeakInteraction.MAX_DELAY_SECONDS) {
                    SpeakInteraction.MIN_DELAY_SECONDS
                } else {
                    SpeakInteraction.MAX_DELAY_SECONDS
                }
                wait.performTouchInput { click(centerRight) }
                wait.performSemanticsAction(SemanticsActions.SetProgress) { it(newDelay.toFloat()) }
                val originalDelayText = context.getString(R.string.settings_send_policy_seconds, originalDelay)
                compose.onNodeWithText(originalDelayText).assertIsDisplayed()
                compose.runOnIdle { assertEquals(originalDelay, currentTestSession.autoSendSeconds) }
                screenshot("send-mode-sheet-$surface-manual")
                override.assertDoesNotExist()
                automatic.performClick()
                awaitConfigurationWrites()
                automatic.assertIsSelected()
                wait.assertIsDisplayed().assertIsEnabled()
                wait.performSemanticsAction(SemanticsActions.SetProgress) { it(newDelay.toFloat()) }
                awaitConfigurationWrites()
                screenshot("send-mode-sheet-$surface-automatic")
                compose.runOnIdle {
                    assertEquals(SpeakSendMode.Automatic, currentTestSession.sendMode)
                    assertEquals(newDelay, currentTestSession.autoSendSeconds)
                    currentTestSession.setAppSendPolicy("Test editor", AppSendPolicy.Manual)
                }
                awaitConfigurationWrites()
                override.assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(SpeakSendMode.Manual, currentTestSession.effectiveSendMode())
                    currentTestSession.setAppSendPolicy("Test editor", AppSendPolicy.Inherit)
                }
                manual.performClick()
                awaitConfigurationWrites()
                wait.assertIsDisplayed().assertIsNotEnabled()
                compose.onNodeWithText(context.getString(R.string.settings_send_policy_seconds, newDelay)).assertIsDisplayed()
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("send-mode-sheet").fetchSemanticsNodes().isEmpty()
                }
                compose.runOnIdle {
                    assertEquals("保留草稿", currentTestSession.draft.text)
                    assertEquals(0, sends)
                }
                compose.onNodeWithTag("send-mode").performClick()
                compose.onNodeWithTag("send-mode-settings").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("send-mode-sheet").fetchSemanticsNodes().isEmpty()
                }
                if (isQuick) {
                    compose.runOnIdle { assertEquals(SettingsRoute.SendPolicy, requestedSettings) }
                } else {
                    compose.onNodeWithTag("settings-page-SendPolicy").assertIsDisplayed()
                }
            }
            compose.onNodeWithTag("settings-back").performClick()
            compose.onNodeWithTag("settings-page-SendPolicy").assertDoesNotExist()
            compose.runOnIdle { externalEntry.intValue++ }
            compose.onNodeWithTag("settings-page-SendPolicy").assertIsDisplayed()
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
            DraftTools.replace(context, DraftToolSurface.Quick, originalQuick)
        }
    }

    @Test fun engineShortcutSwitchesTheRecognitionSource() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            setTestContent {
                SayInTheme {
                    Scaffold {
                        TestSpeakPage(ready(), TextFieldValue("保留草稿"), {}, {}, SpeakInputSource.Local, {},
                            SpeakSendMode.Manual, {}, cloudConfig = CloudConfiguration(
                                TencentCredentials("123", "testId", "test-secret"), emptyList(),
                            ))
                    }
                }
            }
            val picker = compose.onNodeWithTag("engine-picker")
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("engine").performClick()
                compose.mainClock.advanceTimeBy(96)
                val entering = picker.getUnclippedBoundsInRoot().top
                compose.mainClock.advanceTimeBy(1_000)
                val open = picker.getUnclippedBoundsInRoot().top
                assertTrue("The sheet slides up into place on a regular screen", entering > open)
                compose.onNodeWithTag("engine-local").assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.settings_local_private_note)).assertIsDisplayed()
                val cloud = compose.onNodeWithTag("engine-cloud")
                val local = compose.onNodeWithTag("engine-local")
                cloud.performClick()
                awaitConfigurationWrites()
                compose.mainClock.advanceTimeBy(1_000)
                cloud.assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.settings_cloud_upload_note)).assertIsDisplayed()
                local.performClick()
                awaitConfigurationWrites()
                compose.mainClock.advanceTimeBy(1_000)
                local.assertIsSelected()
                cloud.performClick()
                awaitConfigurationWrites()
                compose.mainClock.advanceTimeBy(1_000)
                cloud.assertIsSelected()
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.mainClock.advanceTimeBy(64)
                assertTrue("The sheet slides down before removal", picker.getUnclippedBoundsInRoot().top > open)
                compose.mainClock.advanceTimeBy(1_000)
                picker.assertDoesNotExist()
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.runOnIdle {
                assertEquals(SpeakInputSource.Cloud, currentTestSession.source)
                assertEquals("保留草稿", currentTestSession.displayedDraft.text)
            }
            compose.onNodeWithTag("engine").assertContentDescriptionEquals(context.getString(
                R.string.draft_tool_engine_current, context.getString(R.string.speak_source_cloud),
            ))
            compose.onNodeWithTag("engine").assert(!hasText(context.getString(R.string.speak_source_cloud)))
            compose.onNodeWithTag("engine").performTouchInput { longClick() }
            awaitConfigurationWrites()
            compose.onNodeWithTag("engine-picker").assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.draft_tool_engine_switched_local)).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(SpeakInputSource.Local, currentTestSession.source)
                assertEquals("保留草稿", currentTestSession.displayedDraft.text)
            }
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun engineShortcutOffersSetupWithoutSwitchingToUnconfiguredCloud() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        var settingsOpened = 0
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            setTestContent {
                SayInTheme {
                    Scaffold {
                        Box(Modifier.width(320.dp)) {
                            TestSpeakPage(ready(), TextFieldValue("保留草稿"), {}, {}, SpeakInputSource.Local, {},
                                SpeakSendMode.Manual, {}, onConfigureCloud = { settingsOpened++ })
                        }
                    }
                }
            }
            val picker = compose.onNodeWithTag("engine-picker")
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("engine").performTouchInput { longClick() }
                compose.mainClock.advanceTimeBy(96)
                val entering = picker.getUnclippedBoundsInRoot().top
                compose.mainClock.advanceTimeBy(1_000)
                val open = picker.getUnclippedBoundsInRoot().top
                assertTrue("The sheet slides up into place", entering > open)
                compose.onNodeWithTag("engine-local").assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.draft_tool_engine_configure)).assertIsDisplayed()

                compose.onNodeWithTag("engine-cloud").performClick()
                compose.mainClock.advanceTimeBy(64)
                assertTrue("The sheet slides down before leaving composition", picker.getUnclippedBoundsInRoot().top > open)
                compose.runOnIdle { assertEquals(0, settingsOpened) }
                compose.mainClock.advanceTimeBy(1_000)
                picker.assertDoesNotExist()
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.runOnIdle {
                assertEquals(1, settingsOpened)
                assertEquals(SpeakInputSource.Local, currentTestSession.source)
                assertEquals("保留草稿", currentTestSession.displayedDraft.text)
            }
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun savePhraseShortcutStoresTheDraftAndReportsDuplicates() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            setTestContent {
                SayInTheme {
                    Scaffold {
                        TestSpeakPage(ready(), TextFieldValue("这句要留着"), {}, {}, SpeakInputSource.Keyboard, {},
                            SpeakSendMode.Manual, {})
                    }
                }
            }
            compose.waitUntil(5_000) {
                val nodes = compose.onAllNodesWithTag("save-phrase").fetchSemanticsNodes()
                nodes.isNotEmpty() && !nodes.first().config.contains(SemanticsProperties.Disabled)
            }
            compose.onNodeWithTag("save-phrase").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(context.getString(R.string.draft_tool_phrase_saved)).assertExists()
            compose.onNodeWithText(context.getString(R.string.assist_phrase_duplicate)).assertDoesNotExist()
            compose.onNodeWithTag("save-phrase").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(context.getString(R.string.assist_phrase_duplicate)).assertExists()
            screenshot("draft-toolbar-save-phrase")
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun draftHeaderVisibilityIsIndependentAndKeepsTheSendBlockVisible() {
        val home = DraftToolSurface.Page
        val quick = DraftToolSurface.Quick
        val originalHome = DraftTools.headerFor(home).value
        val originalQuick = DraftTools.headerFor(quick).value
        var settingsOpen by mutableStateOf(true)
        var quickWindow by mutableStateOf(false)
        var receiver by mutableStateOf(ready())
        try {
            runBlocking {
                DraftTools.setHeader(context, home, DraftHeaderSettings()).await().getOrThrow()
                DraftTools.setHeader(context, quick, DraftHeaderSettings()).await().getOrThrow()
            }
            compose.setContent {
                SayInTheme {
                    if (settingsOpen) DraftSettingsPage(Modifier.fillMaxSize())
                    else Scaffold {
                        TestSpeakPage(receiver, TextFieldValue("仍然保留的草稿"), {}, {}, SpeakInputSource.Keyboard,
                            {}, SpeakSendMode.Manual, {}, quick = quickWindow)
                    }
                }
            }
            val headerTags = listOf(
                "draft-preview-app-icon", "draft-preview-app-name", "draft-preview-undo",
                "draft-preview-redo", "draft-preview-policy",
            )
            compose.onNodeWithTag("settings-draft-tab-toolbar").performClick()
            for (tag in headerTags) compose.onNodeWithTag(tag).assertIsDisplayed()
            val toggles = listOf(
                "draft-header-tile-icon", "draft-header-tile-name",
                "draft-header-tile-undo", "draft-header-tile-redo",
            ).map { tag ->
                val node = compose.onNodeWithTag(tag).performScrollTo().fetchSemanticsNode()
                checkNotNull(node.config[SemanticsActions.OnClick].action)
            }
            compose.runOnUiThread { toggles.forEach { assertTrue(it()) } }
            val saved = runBlocking { context.userConfiguration.readExportSnapshot(false).await().getOrThrow() }
            assertTrue(saved.config.core.ui.profile(home).header.visibleEntries.isEmpty())
            for (tag in headerTags) compose.onNodeWithTag(tag).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.settings_surface_quick)).performClick()
            for (tag in headerTags) compose.onNodeWithTag(tag).assertIsDisplayed()
            assertTrue(DraftTools.headerFor(home).value.visibleEntries.isEmpty())
            assertTrue(DraftTools.headerFor(quick).value.visibleEntries.isNotEmpty())

            compose.runOnIdle { settingsOpen = false }
            compose.onNodeWithTag("foreground-application").assertDoesNotExist()
            compose.onNodeWithTag("undo-draft").assertDoesNotExist()
            compose.onNodeWithTag("redo-draft").assertDoesNotExist()
            compose.onNodeWithTag("draft-send-blocked").assertDoesNotExist()
            compose.runOnIdle { receiver = ready().copy(paused = true, pauseReason = "outcome_review_required") }
            compose.onNodeWithTag("draft-send-blocked").assertTextEquals(context.getString(R.string.connection_status_review))

            compose.runOnIdle { quickWindow = true }
            compose.onNodeWithTag("foreground-application").assertExists()
            compose.onNodeWithTag("undo-draft").assertExists()
            compose.onNodeWithTag("redo-draft").assertExists()
        } finally {
            runBlocking {
                DraftTools.setHeader(context, home, originalHome).await().getOrThrow()
                DraftTools.setHeader(context, quick, originalQuick).await().getOrThrow()
            }
        }
    }

    @Test fun draftToolbarSettingsDragReordersAndPersists() {
        val original = DraftTools.entriesFor(DraftToolSurface.Page).value
        try {
            DraftTools.reset(context, DraftToolSurface.Page)
            compose.setContent { SayInTheme { DraftSettingsPage(Modifier.fillMaxSize()) } }
            val before = DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id }
            compose.onNodeWithTag("settings-draft-tab-toolbar").performClick()
            val grip = revealDraftTool("draft-tool-tile-assist")
            compose.onNodeWithTag("draft-preview-tools").assertIsDisplayed()
            val neighbor = compose.onNodeWithTag("draft-tool-tile-image")
            fun previewAssistPrecedesImage(): Boolean {
                val assist = compose.onNodeWithTag("draft-preview-tool-assist").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                val image = compose.onNodeWithTag("draft-preview-tool-image").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                return assist.top < image.top || assist.top == image.top && assist.left < image.left
            }
            assertTrue(previewAssistPrecedesImage())
            val start = grip.fetchSemanticsNode().boundsInRoot.center
            val end = neighbor.fetchSemanticsNode().boundsInRoot.center
            grip.performTouchInput {
                down(center)
                advanceEventTime(700)
            }
            compose.mainClock.advanceTimeBy(700)
            grip.performTouchInput { repeat(6) { moveBy((end - start) / 6f, delayMillis = 20) } }
            compose.waitForIdle()
            assertFalse("the preview must show the order during drag", previewAssistPrecedesImage())
            assertEquals(before, DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id })
            grip.performTouchInput {
                cancel()
            }
            compose.waitForIdle()
            assertTrue(previewAssistPrecedesImage())
            assertEquals(before, DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id })
            grip.performTouchInput {
                down(center)
                advanceEventTime(700)
            }
            compose.mainClock.advanceTimeBy(700)
            grip.performTouchInput {
                repeat(6) { moveBy((end - start) / 6f, delayMillis = 20) }
                up()
            }
            awaitConfigurationWrites()
            val after = DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id }
            assertTrue("dragging must persist a new order", after != before)
            assertTrue("the dragged tool leaves its first slot", after.indexOf(DraftTool.Assist.id) > 0)
            assertFalse(previewAssistPrecedesImage())
            val saved = runBlocking { context.userConfiguration.retryRead().await().getOrThrow() }
            assertEquals(after, saved.config.core.ui.home.tools.map { it.tool.id })
            revealDraftTool("draft-tool-tile-assist").assertIsOn().performClick()
            awaitConfigurationWrites()
            grip.assertIsOff()
            compose.onNodeWithTag("draft-preview-tool-assist").assertDoesNotExist()
            val hiddenStart = grip.fetchSemanticsNode().boundsInRoot.center
            val hiddenEnd = neighbor.fetchSemanticsNode().boundsInRoot.center
            grip.performTouchInput {
                down(center)
                advanceEventTime(700)
            }
            compose.mainClock.advanceTimeBy(700)
            grip.performTouchInput {
                repeat(6) { moveBy((hiddenEnd - hiddenStart) / 6f, delayMillis = 20) }
                up()
            }
            awaitConfigurationWrites()
            grip.assertIsOff()
            assertEquals(before, DraftTools.entriesFor(DraftToolSurface.Page).value.map { it.tool.id })
            grip.performTouchInput { click() }
            awaitConfigurationWrites()
            grip.assertIsOn()
            assertTrue(previewAssistPrecedesImage())
            screenshot("draft-toolbar-reordered")
        } finally {
            DraftTools.replace(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun draftTextAppearanceIsIndependentPerSurfaceAndPersists() {
        val originalPage = DraftTextAppearance.settingsFor(DraftToolSurface.Page).value
        val originalQuick = DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value
        try {
            DraftTextAppearance.reset(context, DraftToolSurface.Page)
            DraftTextAppearance.reset(context, DraftToolSurface.Quick)
            compose.setContent { SayInTheme { DraftSettingsPage(Modifier.fillMaxSize()) } }
            compose.onNodeWithTag("draft-text-preview").assertExists()

            val homeTab = compose.onNodeWithText(context.getString(R.string.settings_surface_page))
            val quickWindowTab = compose.onNodeWithText(context.getString(R.string.settings_surface_quick))
            homeTab.assertIsSelected()
            quickWindowTab.assertIsNotSelected()

            val list = compose.onNodeWithTag("draft-settings-grid")
            fun setSlider(tag: String, value: Float) {
                val row = hasTestTag(tag)
                list.performScrollToNode(row)
                compose.onNode(
                    (row or hasAnyAncestor(row)) and SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress),
                    useUnmergedTree = true,
                )
                    .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
                awaitConfigurationWrites()
            }
            fun preview() = compose.onNodeWithTag("draft-text-preview").assertIsDisplayed()
            fun previewLayout(): TextLayoutResult {
                val results = mutableListOf<TextLayoutResult>()
                preview().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                return results.single()
            }
            fun previewHeight() = previewLayout().size.height
            fun selectDraftOption(tag: String, option: Int) {
                list.performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).performClick()
                compose.onNode(hasText(context.getString(option)) and hasClickAction()).performClick()
                awaitConfigurationWrites()
            }
            fun selectAlignment(option: Int) = selectDraftOption("settings-draft-text-alignment", option)
            fun selectAlgorithm(option: Int) = selectDraftOption("settings-draft-line-break", option)

            setSlider("settings-draft-text-slider", 0.5f)
            assertEquals(0.5f, DraftTextAppearance.settingsFor(DraftToolSurface.Page).value.scale, 0.0001f)
            assertEquals(1.0f, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.scale, 0.0001f)
            val smallest = previewHeight()
            setSlider("settings-draft-text-slider", 1.5f)
            assertEquals(1.5f, DraftTextAppearance.settingsFor(DraftToolSurface.Page).value.scale, 0.0001f)
            val largest = previewHeight()
            assertTrue("the sample must grow with the selected size", largest > smallest + 8f)
            setSlider("settings-draft-line-spacing-slider", 2f)
            assertEquals(2f, DraftTextAppearance.settingsFor(DraftToolSurface.Page).value.lineSpacing, 0.0001f)
            assertEquals(1.6f, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.lineSpacing, 0.0001f)
            assertTrue("the preview must reflect the selected line spacing", previewHeight() > largest)

            val paragraphTag = "settings-draft-paragraph-spacing-slider"
            val compact = previewLayout()
            val paragraphBreak = compact.layoutInput.text.text.indexOf('\n')
            assertTrue("The formatted sample must contain a paragraph break", paragraphBreak >= 0)
            val secondParagraphStart = paragraphBreak + 1
            fun secondParagraphBaseline(layout: TextLayoutResult): Float {
                return layout.getLineBaseline(layout.getLineForOffset(secondParagraphStart))
            }
            setSlider(paragraphTag, 24f)
            val spaced = previewLayout()
            val expectedGap = with(compose.density) { 24.sp.toPx() }
            assertEquals(expectedGap, secondParagraphBaseline(spaced) - secondParagraphBaseline(compact), 2f)
            assertEquals(compact.getLineBaseline(1), spaced.getLineBaseline(1), 1f)
            assertEquals(0, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.paragraphSpacing)

            val left = previewLayout()
            val lastLine = left.lineCount - 1
            assertTrue("the sample must wrap to demonstrate justification", lastLine > 0)
            assertEquals(TextAlign.Left, left.layoutInput.style.textAlign)
            selectAlignment(R.string.settings_draft_align_center)
            val centered = previewLayout()
            assertEquals(TextAlign.Center, centered.layoutInput.style.textAlign)
            assertTrue(centered.getLineLeft(lastLine) > left.getLineLeft(lastLine))
            selectAlignment(R.string.settings_draft_align_right)
            val right = previewLayout()
            assertEquals(TextAlign.Right, right.layoutInput.style.textAlign)
            assertTrue(right.getLineLeft(lastLine) > centered.getLineLeft(lastLine))
            selectAlignment(R.string.settings_draft_align_justify)
            assertEquals(TextAlign.Justify, previewLayout().layoutInput.style.textAlign)
            selectAlgorithm(R.string.settings_draft_line_break_high_quality)
            assertEquals(
                androidx.compose.ui.text.style.LineBreak.Strategy.HighQuality,
                previewLayout().layoutInput.style.lineBreak.strategy,
            )
            assertEquals(DraftTextAlignment.Left, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.alignment)
            screenshot("draft-text-settings-page")

            quickWindowTab.performClick().assertIsSelected()
            homeTab.assertIsNotSelected()
            assertEquals(1.0f, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.scale, 0.0001f)
            setSlider("settings-draft-text-slider", 1.2f)
            assertEquals(1.2f, DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value.scale, 0.0001f)
            assertEquals(1.5f, DraftTextAppearance.settingsFor(DraftToolSurface.Page).value.scale, 0.0001f)
            setSlider("settings-draft-line-spacing-slider", 1.4f)
            setSlider(paragraphTag, 10f)
            selectAlignment(R.string.settings_draft_align_center)
            val spacingTag = "settings-draft-mixed-script-spacing"
            val previewOn = previewLayout().layoutInput.text
            assertTrue("Android 版" in previewOn.text)
            list.performScrollToNode(hasTestTag(spacingTag))
            compose.onNodeWithTag(spacingTag).performClick()
            awaitConfigurationWrites()
            val previewOff = previewLayout().layoutInput.text
            assertTrue("Android版" in previewOff.text)
            selectAlgorithm(R.string.settings_draft_line_break_knuth_plass)
            runBlocking { context.userConfiguration.retryRead().await().getOrThrow() }
            assertEquals(
                DraftTextSettings(1.2f, 1.4f, DraftTextAlignment.Center, paragraphSpacing = 10,
                    mixedScriptSpacing = false, lineBreakAlgorithm = DraftLineBreakAlgorithm.KnuthPlass),
                DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value)
            assertTrue(DraftTextAppearance.settingsFor(DraftToolSurface.Page).value.mixedScriptSpacing)
            list.performScrollToIndex(0)
            screenshot("draft-text-settings-quick")

            list.performScrollToNode(hasTestTag("settings-draft-text-reset"))
            compose.onNodeWithTag("settings-draft-text-reset").performClick()
            awaitConfigurationWrites()
            assertEquals(DraftTextSettings(), DraftTextAppearance.settingsFor(DraftToolSurface.Quick).value)
            assertTrue("Android 版" in previewLayout().layoutInput.text.text)
            assertEquals(DraftTextSettings(1.5f, 2f, DraftTextAlignment.Justify, paragraphSpacing = 24,
                lineBreakAlgorithm = DraftLineBreakAlgorithm.HighQuality),
                DraftTextAppearance.settingsFor(DraftToolSurface.Page).value)
            homeTab.performClick().assertIsSelected()
            quickWindowTab.assertIsNotSelected()
            assertEquals(TextAlign.Justify, previewLayout().layoutInput.style.textAlign)
        } finally {
            DraftTextAppearance.save(context, DraftToolSurface.Page, originalPage)
            DraftTextAppearance.save(context, DraftToolSurface.Quick, originalQuick)
        }
    }

    @Test fun draftTextScaleExtremesKeepTheDraftAndSendReachable() {
        val original = DraftTextAppearance.settingsFor(DraftToolSurface.Page).value
        val draftText = "使用SayIn（测试）。负责人说：「延迟是24.5毫秒。」\n继续编辑"
        try {
            DraftTextAppearance.setScale(context, DraftToolSurface.Page, DraftTextAppearance.MIN)
            setTestContent {
                SayInTheme {
                    TestSpeakPage(ready(), TextFieldValue(draftText), {}, {}, SpeakInputSource.Keyboard, {},
                        SpeakSendMode.Manual, {})
                }
            }
            compose.onNodeWithTag("draft").assert(
                SemanticsMatcher.expectValue(SemanticsProperties.InputText, AnnotatedString(draftText)),
            )
            compose.onNodeWithTag("send-draft").assertIsDisplayed()
            compose.runOnIdle {
                DraftTextAppearance.save(context, DraftToolSurface.Page,
                    DraftTextSettings(
                        DraftTextAppearance.MAX,
                        DraftTextAppearance.LINE_SPACING_MAX,
                        DraftTextAlignment.Justify,
                        paragraphSpacing = DraftTextAppearance.PARAGRAPH_SPACING_MAX,
                        lineBreakAlgorithm = DraftLineBreakAlgorithm.KnuthPlass,
                    ),
                )
            }
            compose.waitForIdle()
            compose.onNodeWithTag("draft").assert(
                SemanticsMatcher.expectValue(SemanticsProperties.InputText, AnnotatedString(draftText)),
            )
            val start = draftText.indexOf("24.5")
            compose.onNodeWithTag("draft").performTextInputSelection(TextRange(start, start + 4))
            compose.runOnIdle { assertEquals(TextRange(start, start + 4), currentTestSession.displayedDraft.selection) }
            compose.onNodeWithTag("draft").performTextInput("25.1")
            compose.runOnIdle {
                assertEquals(draftText.replace("24.5", "25.1"), currentTestSession.displayedDraft.text)
            }
            compose.onNodeWithTag("send-draft").assertIsDisplayed()
            screenshot("draft-text-scale-max")
        } finally {
            DraftTextAppearance.save(context, DraftToolSurface.Page, original)
        }
    }

    @Test fun draftPreviewJustifiesChineseSoftWrapAndKeepsParagraphEndRagged() {
        val previous = DraftTextAppearance.settingsFor(DraftToolSurface.Page).value
        try {
            val settings = DraftTextSettings(0.8f, 1.5f, DraftTextAlignment.Justify)
            DraftTextAppearance.save(context, DraftToolSurface.Page, settings)
            compose.setContent {
                val base = LocalContext.current
                val configuration = Configuration(LocalConfiguration.current).apply {
                    setLocales(LocaleList.forLanguageTags("zh-Hans"))
                }
                val localized = remember(base, configuration) { base.createConfigurationContext(configuration) }
                CompositionLocalProvider(LocalResources provides localized.resources) {
                    SayInTheme { DraftSettingsPage(Modifier.fillMaxSize()) }
                }
            }
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("draft-text-preview")
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            val text = layout.layoutInput.text.text
            val firstParagraphLastLine = layout.getLineForOffset(text.indexOf('\n') - 1)
            val beforeLastLine = firstParagraphLastLine - 1
            assertTrue("Test sample must wrap at least twice", beforeLastLine > 0)
            val width = layout.size.width.toFloat()
            val gap = width - layout.getLineRight(beforeLastLine)
            val contents = text.substring(layout.getLineStart(beforeLastLine), layout.getLineEnd(beforeLastLine, true))
            assertTrue("Soft wrap leaves ${gap}px of ${width}px blank after '$contents'", gap <= 2f)
            assertTrue("Paragraph end must retain its short line", width - layout.getLineRight(firstParagraphLastLine) > 20f)
            screenshot("draft-text-justify-mixed")
        } finally {
            DraftTextAppearance.save(context, DraftToolSurface.Page, previous)
        }
    }

    @Test fun draftJustificationMeasuresCompressedPunctuationBeforeWrapping() {
        lateinit var measurer: TextMeasurer
        lateinit var plain: TextStyle
        lateinit var aligned: TextStyle
        compose.setContent {
            SayInTheme {
                val textMeasurer = rememberTextMeasurer()
                val leftStyle = draftTextStyle(false, DraftTextSettings())
                val justifyStyle = draftTextStyle(false, DraftTextSettings(alignment = DraftTextAlignment.Justify))
                SideEffect {
                    measurer = textMeasurer
                    plain = leftStyle
                    aligned = justifyStyle
                }
            }
        }
        compose.runOnIdle {
            val justifySettings = DraftTextSettings(alignment = DraftTextAlignment.Justify)
            val fixedSpaceStyle = measurer.measureFixedScriptSpaceStyle(aligned)
            val formatting = DraftTextFormatting(justifySettings, fixedSpaceStyle = fixedSpaceStyle)
            val naturalFormatting = DraftTextFormatting(DraftTextSettings())
            val spacedHead = "今天下午我们在 B 区开会"
            val variants = listOf(spacedHead, spacedHead.replace(" ", "")).map { head ->
                buildAnnotatedString {
                    append(head)
                    append("明天再确认")
                    val letter = head.indexOf('B')
                    addStyle(SpanStyle(color = Color.Red), letter, letter + 1)
                }
            }
            val baseline = gapsAroundRedLetter(measurer.measure(variants.first(), plain))
            val headWidth = measurer.measure(spacedHead, plain).getLineRight(0)
            val wordWidth = ceil(headWidth + measurer.measure("会", plain).size.width * 0.6).toInt()
            val wordConstraints = Constraints.fixedWidth(wordWidth)
            val fontSize = with(compose.density) { aligned.fontSize.toPx() }
            for (algorithm in DraftLineBreakAlgorithm.entries) {
                val style = if (algorithm == DraftLineBreakAlgorithm.HighQuality) {
                    aligned.copy(lineBreak = aligned.lineBreak.copy(
                        strategy = androidx.compose.ui.text.style.LineBreak.Strategy.HighQuality,
                    ))
                } else aligned
                val mixedFormatting = DraftTextFormatting(
                    justifySettings.copy(lineBreakAlgorithm = algorithm),
                    DraftLineJustification(measurer, style, wordWidth, fontSize),
                    fixedSpaceStyle,
                    if (algorithm == DraftLineBreakAlgorithm.KnuthPlass) {
                        DraftKnuthPlassLayout(measurer, style, wordWidth, fontSize)
                    } else null,
                )
                for (variant in variants) {
                    val natural = measurer.measure(naturalFormatting.filter(variant).text, plain)
                    assertEquals("Natural spacing for ${variant.text}", baseline, gapsAroundRedLetter(natural))
                    val result = mixedFormatting.filter(variant)
                    val wrapped = measurer.measure(result.text, style, constraints = wordConstraints)
                    assertTrue("The mixed paragraph must wrap", wrapped.lineCount > 1)
                    if (algorithm == DraftLineBreakAlgorithm.KnuthPlass) {
                        assertTrue("Knuth–Plass must supply the breakpoints", '\n' in result.text.text)
                    }
                    for (offset in 0..variant.length) {
                        val mapped = result.offsetMapping.originalToTransformed(offset)
                        assertEquals(offset, result.offsetMapping.transformedToOriginal(mapped))
                        if (offset < variant.length) {
                            val expected = if (variant[offset] == ' ') FIXED_SCRIPT_SPACE else variant[offset]
                            assertEquals(expected, result.text[mapped])
                        }
                    }
                    val gaps = gapsAroundRedLetter(wrapped)
                    val spacingDetails = "$algorithm ${variant.text}: ordinary=$baseline final=$gaps"
                    assertEquals("Space before B in $spacingDetails",
                        baseline.first.toFloat(), gaps.first.toFloat(), 2f)
                    assertEquals("Space after B in $spacingDetails",
                        baseline.second.toFloat(), gaps.second.toFloat(), 2f)
                    val rightGap = wordWidth - wrapped.getLineRight(0)
                    assertTrue("Justified line leaves ${rightGap}px for $spacingDetails", rightGap <= 3f)
                }
            }

            val mixed = AnnotatedString("使用SayIn测试，延迟24.5毫秒")
            val spaced = naturalFormatting.filter(mixed)
            val original = measurer.measure(mixed, plain)
            val formattedMixed = measurer.measure(spaced.text, plain)
            for (index in 0 until mixed.length - 1) {
                val left = spaced.offsetMapping.originalToTransformed(index)
                val right = spaced.offsetMapping.originalToTransformed(index + 1)
                val originalDistance = original.getBoundingBox(index + 1).left - original.getBoundingBox(index).left
                val formattedDistance = formattedMixed.getBoundingBox(right).left - formattedMixed.getBoundingBox(left).left
                val pair = mixed.text.substring(index, index + 2)
                if (pair in listOf("用S", "n测", "迟2", "5毫")) {
                    assertTrue("Expected a space at $pair", formattedDistance > originalDistance + 2f)
                } else {
                    assertEquals("Unexpected spacing at $pair", originalDistance, formattedDistance, 0.2f)
                }
            }
            val sample = AnnotatedString("检查 SayIn（测试）。")
            val compact = formatting.filter(sample).text
            val natural = measurer.measure(sample, plain).getLineRight(0)
            val compressed = measurer.measure(compact, aligned).getLineRight(0)
            assertTrue("Punctuation advance must shrink: $natural → $compressed", compressed + 1f < natural)
            val width = Constraints.fixedWidth(ceil(compressed.toDouble()).toInt())
            assertTrue(measurer.measure(sample, plain, constraints = width).lineCount > 1)
            assertEquals(1, measurer.measure(compact, aligned, constraints = width).lineCount)

            val text = "明天在 B 区开会（先检查 SayIn），负责人说：「延迟 24.5 ms。」"
            val formatted = formatting.filter(AnnotatedString(text)).text
            val decimal = text.indexOf("24.5")
            val em = measurer.measure("会", plain).size.width
            for (columns in 6..12) {
                val layout = measurer.measure(formatted, aligned, constraints = Constraints.fixedWidth(em * columns))
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line, visibleEnd = true)
                    val next = layout.getLineStart(line + 1)
                    assertTrue("Opening punctuation at line end: ${text.take(end)}",
                        text[end - 1] !in "（《【「『")
                    assertTrue("Closing punctuation at line start: ${text.drop(next)}",
                        text[next] !in "，。！？、；：）》】」』")
                    assertTrue("Decimal split at $next", next !in decimal + 1..decimal + 3)
                }
            }
        }
    }

    private fun gapsAroundRedLetter(layout: TextLayoutResult): Pair<Int, Int> {
        val width = layout.size.width
        val height = ceil(layout.getLineBottom(0)).toInt()
        val image = ImageBitmap(width, height)
        layout.multiParagraph.paint(Canvas(image), color = Color.Black)
        val bitmap = image.asAndroidBitmap()
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val occupied = BooleanArray(width)
        val red = BooleanArray(width)
        for ((offset, color) in pixels.withIndex()) {
            if (android.graphics.Color.alpha(color) < 128) continue
            val x = offset % width
            occupied[x] = true
            if (android.graphics.Color.red(color) > 128 && android.graphics.Color.green(color) < 64) red[x] = true
        }
        val left = red.indexOfFirst { it }
        val right = red.indexOfLast { it }
        return (left - (0 until left).last { occupied[it] } - 1) to
            ((right + 1 until width).first { occupied[it] } - right - 1)
    }

    private fun openRecognitionSettings() {
        compose.onNodeWithTag("nav-Settings").performClick()
        compose.onNode(
            (hasText("语音识别") or hasText("Voice recognition")) and hasClickAction()
        ).performClick()
    }

    private fun enableAutomaticSending() {
        compose.runOnIdle { currentTestSession.changeSendMode(SpeakSendMode.Automatic) }
        awaitConfigurationWrites()
    }

    private fun selectRecognitionEngine(source: SpeakInputSource) {
        val label = if (source == SpeakInputSource.Cloud) R.string.settings_engine_cloud else R.string.settings_engine_local
        compose.onNode(hasText(context.getString(label)) and hasClickAction()).performClick()
        awaitConfigurationWrites()
    }

    private lateinit var currentTestSession: SpeakSession

    @Composable
    private fun TestSayInContent(state: ClientState, draft: TextFieldValue,
        onDraftChange: (TextFieldValue) -> Unit, onSend: () -> Unit,
        onHistoryAction: (OutboxKey, String) -> Unit, connectionActions: @Composable () -> Unit,
        onReconnect: () -> Unit = {}, sharedText: String? = null, shareVersion: Int = 0,
        translationModel: seeyuer.sayin.translation.TranslationModel? = null) {
        val context = LocalContext.current
        val callback by rememberUpdatedState(onDraftChange)
        val session = remember {
            (if (translationModel == null) SpeakSession(context, draft, { callback(it) })
            else SpeakSession(context, draft, { callback(it) }, translationModel = translationModel))
                .also { it.selectSource(SpeakInputSource.Keyboard) }
        }
        currentTestSession = session
        val externalDraft by rememberUpdatedState(draft)
        LaunchedEffect(draft) { session.changeDraft(externalDraft) }
        SideEffect { session.onSendReady = { _, _ -> onSend() } }
        DisposableEffect(session) { onDispose { session.close() } }
        val phrases = rememberTestPhraseLibrary()
        SayInContent(state, session, phrases, onSend, onHistoryAction, { pairedHelp, _ ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                pairedHelp()
                connectionActions()
            }
        }, onReconnect,
            sharedText = sharedText, shareVersion = shareVersion)
    }

    @Composable
    private fun TestSpeakPage(state: ClientState, draft: TextFieldValue, onDraftChange: (TextFieldValue) -> Unit,
        onSend: () -> Unit, source: SpeakInputSource, onSourceChange: (SpeakInputSource) -> Unit,
        sendMode: SpeakSendMode, onConnect: () -> Unit,
        cloudConfig: seeyuer.sayin.asr.CloudConfiguration? = null, onConfigureCloud: () -> Unit = {}, quick: Boolean = false) {
        val context = LocalContext.current
        val session = remember { SpeakSession(context, draft, onDraftChange).also { it.selectSource(source); it.changeSendMode(sendMode) } }
        currentTestSession = session
        SideEffect { session.updateReceiver(state); session.onSendReady = { _, _ -> onSend() } }
        DisposableEffect(session) { onDispose { session.close() } }
        SpeakPage(state, session, rememberTestPhraseLibrary(), onSend, onConnect, cloudConfig, onConfigureCloud, quick = quick)
    }

    private fun setTestContent(modelRoot: File? = null, content: @Composable () -> Unit) {
        compose.setContent {
            testFocusManager = LocalFocusManager.current
            // UI preferences belong to an isolated test namespace, never the user settings.
            val isolated = remember {
                object : android.content.ContextWrapper(compose.activity) {
                    override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("ui-test-$name", mode)
                    override fun getNoBackupFilesDir() = modelRoot ?: super.getNoBackupFilesDir()
                }.also { it.getSharedPreferences("presentation", 0).edit().clear().commit() }
            }
            CompositionLocalProvider(LocalContext provides isolated,
                LocalActivityResultRegistryOwner provides compose.activity, content = content)
        }
    }

    private fun keyboardVisible() = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun closeKeyboard() {
        // A text-input action can enqueue IME show after the test becomes idle.
        // Observe that show before requesting hide, so the two requests cannot race.
        compose.waitUntil(10_000) { keyboardVisible() }
        compose.runOnIdle { testFocusManager.clearFocus(force = true) }
        compose.runOnUiThread {
            androidx.core.view.WindowInsetsControllerCompat(compose.activity.window, compose.activity.window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitUntil(10_000) { !keyboardVisible() }
        compose.waitForIdle()
    }

    private fun screenshot(name: String) {
        val output = File(context.filesDir, "ui-verification").apply { mkdirs() }
        File(output, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun ready() = ClientState(connection = Connection.ONLINE, paired = true, address = "192.168.1.23:7788",
        paused = false, target = "scope", active = true, autoTextSupported = true,
        foregroundApplication = ForegroundApplication("Test editor"))
    private fun item(state: String, id: String) = OutboxItem(id, "host", "device", "scope", null, 0,
        state, null, null, 1794480000000L)
}
