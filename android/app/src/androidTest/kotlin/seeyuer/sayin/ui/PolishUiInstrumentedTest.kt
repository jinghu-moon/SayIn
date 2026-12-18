package seeyuer.sayin.ui

import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.runBlocking
import seeyuer.sayin.config.userConfiguration
import seeyuer.sayin.config.RefinementProcessing

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import seeyuer.sayin.designsystem.SayInTheme
import seeyuer.sayin.data.ClientState
import seeyuer.sayin.models.LocalModelCatalog
import seeyuer.sayin.models.LocalModelStorage
import seeyuer.sayin.models.ModelCandidate
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishClient
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.polish.PolishFailure
import seeyuer.sayin.polish.PolishMaxTokensField
import seeyuer.sayin.polish.PolishMode
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.PolishThinking
import seeyuer.sayin.ui.settings.PolishSettingsPage
import seeyuer.sayin.ui.settings.PolishServicesPage
import seeyuer.sayin.ui.settings.PolishUsagePage
import seeyuer.sayin.translation.TranslationCatalog
import top.yukonga.miuix.kmp.basic.Scaffold

class PolishUiInstrumentedTest {
    @get:Rule(order = 0) val foregroundHost = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val host = "${instrumentation.targetContext.packageName}/androidx.activity.ComponentActivity"
            instrumentation.uiAutomation.executeShellCommand("am start -W -n $host").use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
            }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun settingsExposeServiceAndAutomaticControls() {
        val session = SpeakSession(compose.activity)
        try {
            compose.waitUntil(5_000) { session.canChangeModels && !session.polish.saving }
            compose.runOnIdle { assertTrue(session.selectRefinementProcessing(RefinementProcessing.Cloud)) }
            compose.waitUntil(5_000) { session.refinementProcessing == RefinementProcessing.Cloud }
            compose.setContent {
                SayInTheme {
                    PolishSettingsPage(session, Modifier.fillMaxSize(), rememberScrollState(), {}, {}, {})
                }
            }
            compose.onNodeWithTag("polish-services").assertExists()
            compose.onNodeWithTag("polish-usage").assertExists()
            compose.onNodeWithTag("polish-auto").assertExists()
            compose.onNodeWithTag("polish-app-rules").assertExists()
            captureBaseline("cloud-settings")
        } finally {
            session.close()
        }
    }

    @Test fun switchingRefinementSourcePreservesIndependentSelectionsAndSharedPreferences() {
        val session = SpeakSession(compose.activity)
        val repository = compose.activity.userConfiguration
        val original = repository.committed?.config
        try {
            resetIsolatedConfiguration()
            compose.waitUntil(5_000) { session.canChangeModels && !session.polish.saving }
            val fixture = PolishConfig.preset(PolishProvider.DeepSeek).copy(key = "fixture-key")
            compose.runOnIdle { session.polish.save(fixture) }
            compose.waitUntil(5_000) { session.polish.ready && !session.polish.saving }
            compose.runOnIdle {
                session.polish.updateHotwords("说印=SayIn")
                session.polish.updateStreamingPreview(true)
                assertTrue(session.selectRefinementProcessing(RefinementProcessing.Local))
            }
            compose.waitUntil(5_000) { session.refinementProcessing == RefinementProcessing.Local && !session.changingModel }
            compose.runOnIdle {
                assertEquals(fixture.id, session.polish.activeId)
                assertFalse(session.polish.ready)
                assertEquals("说印=SayIn", session.polish.hotwords)
                assertTrue(session.polish.streamingPreview)
                assertTrue(session.selectRefinementProcessing(RefinementProcessing.Cloud))
            }
            compose.waitUntil(5_000) { session.polish.ready && session.refinementProcessing == RefinementProcessing.Cloud }
            assertEquals(fixture.id, session.polish.activeId)
        } finally {
            original?.let { runBlocking { repository.update { _ -> it }.await().getOrThrow() } }
            session.close()
        }
    }

    @Test fun settingsShowSourceEmptyStateAndSeparateAccountsFromOneProvider() {
        val repository = compose.activity.userConfiguration
        val original = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
        resetIsolatedConfiguration()
        val session = SpeakSession(compose.activity)
        try {
            val first = PolishConfig.custom(PolishProtocol.Chat).copy(baseUrl = "https://fixture.invalid/v1",
                model = "fixture-model", key = "fixture-key", name = "Fixture One")
            val second = first.copy(id = java.util.UUID.randomUUID().toString(), name = "Fixture Two")
            var edited: String? = null
            var openedModels = 0
            val dark = mutableStateOf(false)
            compose.setContent {
                SayInTheme(dark = dark.value) {
                    PolishSettingsPage(session, Modifier.fillMaxSize(), rememberScrollState(),
                        { openedModels++ }, {}, {}, openAccount = { edited = it })
                }
            }
            compose.waitUntil(5_000) { session.canChangeModels && !session.polish.saving }
            compose.onNodeWithText(compose.activity.getString(seeyuer.sayin.R.string.refinement_source_local)).assertIsSelected()
            compose.onNodeWithTag("polish-auto").assertIsNotEnabled()
            compose.onNodeWithTag("refinement-manage-models").performClick()
            assertEquals(1, openedModels)
            captureBaseline("offline-empty-light")
            compose.runOnIdle {
                dark.value = true
                session.polish.save(first, activateIfUnselected = false)
            }
            captureBaseline("offline-empty-dark")
            compose.waitUntil(5_000) { !session.polish.saving && session.polish.configurations.any { it.id == first.id } }
            compose.runOnIdle { session.polish.save(second, activateIfUnselected = false) }
            compose.waitUntil(5_000) { !session.polish.saving && session.polish.configurations.any { it.id == second.id } }
            compose.onNodeWithText(compose.activity.getString(seeyuer.sayin.R.string.refinement_source_cloud)).performClick()
            compose.waitUntil(5_000) { session.refinementProcessing == RefinementProcessing.Cloud }
            compose.onNodeWithTag("refinement-account-${first.id}").assertExists()
            compose.onNodeWithTag("refinement-account-${second.id}").assertExists()
            compose.onNodeWithTag("refinement-use-${second.id}").performScrollTo().performClick()
            compose.waitUntil(5_000) { session.polish.activeId == second.id }
            compose.onNodeWithTag("refinement-edit-${second.id}").performScrollTo().performClick()
            assertEquals(second.id, edited)
            captureBaseline("cloud-configured-dark")
            compose.runOnIdle { dark.value = false }
            captureBaseline("cloud-configured-light")
        } finally {
            session.close()
            runBlocking { repository.update { original }.await().getOrThrow() }
        }
    }

    @Test fun realRefinementModelCanBeCopiedReferencedSelectedAndDeletedWithoutACloudKey() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("refinementStorage") == "true")
        val context = instrumentation.targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        val catalog = LocalModelCatalog(context, TranslationCatalog.read(context))
        val model = catalog.refinement.single { it.id == "qwen35-08b" }
        val fileName = model.files.single().path
        val source = File(checkNotNull(context.getExternalFilesDir(null)), "p3-model-source")
        val originalFile = File(source, fileName)
        assertTrue(originalFile.isFile)
        val storage = LocalModelStorage(context, catalog)
        val repository = context.userConfiguration
        val original = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
        val candidate = ModelCandidate(model, mapOf(fileName to Uri.fromFile(originalFile)), sourceDirectory = source)
        check(!storage.directory(model).exists() && !storage.isReference(model))
        try {
            resetIsolatedConfiguration()
            runBlocking { storage.install(candidate, {}, {}) }
            assertEquals(model.bytes, storage.installed()[model.id])
            storage.delete(model)
            assertTrue(originalFile.isFile)
            runBlocking { storage.reference(candidate, {}, {}) }
            assertEquals(0L, storage.installed()[model.id])
            val session = SpeakSession(context)
            try {
                compose.waitUntil(5_000) { session.canChangeModels && !session.polish.saving }
                compose.runOnIdle { assertTrue(session.selectRefinementModel(model.id)) }
                compose.waitUntil(5_000) { session.selectedRefinementModel == model && !session.changingModel }
                if (InstrumentationRegistry.getArguments().getString("refinementBaseline") == "true") {
                    val showStatus = mutableStateOf(false)
                    compose.setContent {
                        SayInTheme {
                            Scaffold {
                                if (showStatus.value) PolishStatus(session) else {
                                    PolishSettingsPage(session, Modifier.fillMaxSize(), rememberScrollState(),
                                        {}, {}, {}, openModelDetails = {})
                                }
                            }
                        }
                    }
                    compose.onNodeWithTag("local-model-details-${model.id}").assertExists()
                    captureBaseline("offline-configured")
                    compose.runOnIdle {
                        showStatus.value = true
                        session.setVisible(this, true)
                        session.changeDraft(TextFieldValue("请保留每条事实。".repeat(2_000)))
                        session.startPolish(PolishMode.Text)
                    }
                    compose.onNodeWithTag("polish-stop").assertExists()
                    captureBaseline("offline-busy")
                    compose.waitUntil(20_000) { session.polishState.outcome == PolishOutcome.Failure(PolishFailure.InputTooLong) }
                    compose.onNodeWithTag("polish-status").assertExists()
                    captureBaseline("offline-failure")
                }
                compose.runOnIdle {
                    assertTrue(session.polish.configurations.isEmpty())
                    session.deleteLocalModel(model)
                }
                compose.waitUntil(5_000) {
                    !session.localModels.busy && session.selectedRefinementModelId == null && model.id !in session.localModels.installed
                }
                assertFalse(storage.isReference(model))
                assertEquals(model.bytes, originalFile.length())
            } finally { session.close() }
        } finally {
            storage.delete(model)
            runBlocking { repository.update { original }.await().getOrThrow() }
        }
    }

    @Test fun missingConfigurationOffersTheSettingsEntryFromHomeSheet() {
        val session = SpeakSession(compose.activity)
        try {
            check(compose.activity.packageName == "seeyuer.sayin.imagetest")
            compose.waitUntil(5_000) { !session.polish.saving }
            session.polish.configurations.map { it.id }.forEach { id ->
                compose.runOnIdle { session.polish.deleteConfig(id) }
                compose.waitUntil(5_000) { !session.polish.saving }
            }
            val show = mutableStateOf(false)
            compose.setContent {
                SayInTheme {
                    Scaffold { PolishSheet(session, show = show.value, onDismiss = {}, onConfigure = {}) }
                }
            }
            compose.runOnIdle { show.value = true }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("polish-open-settings").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("polish-open-settings").assertExists()
            compose.onNodeWithTag("refinement-target").assertExists()
            captureBaseline("missing-account-sheet", wholeWindow = true)
        } finally {
            session.close()
        }
    }

    @Test fun fullPageAndQuickCardOpenRefinementForTheSameDraft() {
        val session = SpeakSession(compose.activity, TextFieldValue("Keep this draft"))
        val quick = mutableStateOf(false)
        try {
            resetIsolatedConfiguration()
            compose.setContent {
                val phrases = rememberTestPhraseLibrary()
                DisposableEffect(session) { onDispose { session.close() } }
                SayInTheme {
                    SayInContent(ClientState(), session, phrases, {}, { _, _ -> }, { _, _ -> }, quick = quick.value)
                }
            }
            for (compact in listOf(false, true)) {
                compose.runOnIdle { quick.value = compact }
                compose.onNodeWithTag("polish-draft").performClick()
                compose.onNodeWithTag("refinement-target").assertExists()
                captureBaseline(if (compact) "quick-refinement-sheet" else "full-refinement-sheet", wholeWindow = true)
                compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("refinement-target").fetchSemanticsNodes().isEmpty() }
                compose.runOnIdle { assertEquals("Keep this draft", session.draft.text) }
            }
        } finally { session.close() }
    }

    @Test fun consecutiveAddsKeepBothServicesAndRestoreAfterReload() {
        check(compose.activity.packageName == "seeyuer.sayin.imagetest")
        val session = SpeakSession(compose.activity)
        try {
            compose.setContent {
                SayInTheme { PolishServicesPage(session, Modifier.fillMaxSize(), rememberScrollState()) }
            }
            compose.waitUntil(5_000) { !session.polish.saving }
            val before = session.polish.configurations.size
            listOf("Audit A" to "first-key", "Audit B" to "second-key").forEachIndexed { index, (name, key) ->
                compose.onNodeWithTag("polish-add").performScrollTo().performClick()
                compose.onNodeWithTag("polish-config-name").performScrollTo().performTextReplacement(name)
                compose.onNodeWithTag("polish-key").performScrollTo().performTextReplacement(key)
                compose.onNodeWithTag("polish-save").performScrollTo().performClick()
                compose.waitUntil(5_000) { session.polish.configurations.size == before + index + 1 && !session.polish.saving }
            }
            val loaded = runBlocking { compose.activity.userConfiguration.retryRead().await().getOrThrow().config }
            val descriptions = loaded.core.polish.profiles.takeLast(2).map { loaded.account(it.accountId)!!.polishConfig(it)!! }
            assertEquals(listOf("Audit A", "Audit B"), descriptions.map { it.name })
            assertEquals(listOf("first-key", "second-key"), descriptions.map { it.key })
        } finally {
            session.close()
        }
    }

    @Test fun noChangeKeepsThePriorComparisonAndPendingConfirmation() {
        check(compose.activity.packageName == "seeyuer.sayin.imagetest")
        val calls = AtomicInteger()
        val responseReady = CountDownLatch(1)
        val staleSelectionReady = CountDownLatch(1)
        val revised = "把文档发给我。"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val attempt = calls.incrementAndGet()
            if (attempt == 4) check(responseReady.await(10, TimeUnit.SECONDS))
            if (attempt == 5) check(staleSelectionReady.await(10, TimeUnit.SECONDS))
            val reply = when (attempt) {
                3 -> "<think>private reasoning</think>"
                4, 5 -> "先把文档发给我。"
                else -> revised
            }
            val body = JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("content", reply))
                .put("finish_reason", "stop")))
                .put("usage", JSONObject().put("prompt_tokens", 10).put("completion_tokens", 8))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(body.toString().toResponseBody()).build()
        }.build()
        val original = "开头｜把文挡发给我。｜结尾"
        val result = "开头｜把文档发给我。｜结尾"
        val selected = TextRange(3, original.length - 3)
        val fixture = PolishConfig(
            PolishProvider.Custom, PolishProtocol.Chat, "https://refinement.invalid/v1",
            "refinement-fixture", "synthetic-key", PolishAuth.Bearer, "",
            PolishMaxTokensField.MaxTokens, PolishThinking.None, name = "Refinement fixture",
        )
        val session = SpeakSession(compose.activity, TextFieldValue(original, selected),
            polishClient = { PolishClient(it, http) })
        compose.waitUntil(5_000) { !session.polish.saving }
        val previous = session.polish.activeId
        val streaming = session.polish.streamingPreview
        try {
            compose.runOnIdle {
                session.setVisible(this, true)
                session.polish.save(fixture)
            }
            compose.waitUntil(5_000) { session.polish.configurations.any { it.id == fixture.id } && !session.polish.saving }
            compose.runOnIdle { session.polish.selectConfig(fixture.id) }
            compose.waitUntil(5_000) { session.polish.activeId == fixture.id && !session.polish.saving }
            compose.runOnIdle { session.polish.updateStreamingPreview(false) }
            compose.waitUntil(5_000) { session.canPolish && !session.polish.streamingPreview && !session.polish.saving }
            compose.runOnIdle { session.startPolish(PolishMode.Text) }
            compose.waitUntil(5_000) { session.polishState.hasResult && !session.polishState.running }
            compose.runOnIdle {
                assertEquals(result, session.draft.text)
                assertTrue(session.polishConfirmationPending)
                session.changeDraft(session.draft.copy(selection = selected))
                session.startPolish(PolishMode.Text)
            }
            compose.waitUntil(5_000) { calls.get() == 2 && session.polishState.outcome == PolishOutcome.NoChange }
            compose.runOnIdle {
                assertEquals(result, session.draft.text)
                assertTrue(session.polishConfirmationPending)
                assertEquals(original, session.polishState.originalText)
                assertEquals(result, session.polishState.resultText)
                session.startPolish(PolishMode.Text)
            }
            compose.waitUntil(5_000) { session.polishState.outcome is PolishOutcome.Failure }
            compose.runOnIdle {
                assertEquals(result, session.draft.text)
                assertTrue(session.polishConfirmationPending)
                session.startPolish(PolishMode.Text)
            }
            compose.waitUntil(5_000) { calls.get() == 4 }
            compose.runOnIdle {
                session.cancelPolish()
                assertTrue(session.polishConfirmationPending)
                session.undo()
                assertEquals(original, session.draft.text)
                session.redo()
                assertEquals(result, session.draft.text)
            }
            responseReady.countDown()
            compose.waitUntil(5_000) {
                runBlocking { session.polish.usageReport(1, configId = fixture.id) }.entries.any { it.outcome == "cancelled" }
            }
            compose.runOnIdle {
                assertEquals(result, session.draft.text)
                session.changeDraft(session.draft.copy(selection = selected))
                session.startPolish(PolishMode.Text)
            }
            compose.waitUntil(5_000) { calls.get() == 5 }
            compose.runOnIdle { session.changeDraft(session.draft.copy(selection = TextRange(0))) }
            staleSelectionReady.countDown()
            compose.waitUntil(5_000) { session.polishState.outcome == PolishOutcome.Cancelled && !session.polishState.running }
            compose.runOnIdle { assertEquals(TextFieldValue(result, TextRange(0)), session.draft) }
            val report = runBlocking { session.polish.usageReport(1, configId = fixture.id) }
            assertEquals(5, report.entries.size)
            assertEquals(3, report.entries.count { it.outcome == "success" })
            assertTrue(report.entries.any { it.outcome == "invalidresponse" })
            compose.setContent { SayInTheme { PolishUsagePage(session, Modifier.fillMaxSize(), rememberScrollState()) } }
            val rowTag = "polish-usage-row-${report.entries.first().callId}"
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty() }
            captureBaseline("cloud-usage")
        } finally {
            responseReady.countDown()
            staleSelectionReady.countDown()
            compose.runOnIdle { previous?.let(session.polish::selectConfig) }
            compose.waitUntil(5_000) { !session.polish.saving }
            compose.runOnIdle { session.polish.deleteConfig(fixture.id) }
            compose.waitUntil(5_000) { !session.polish.saving }
            compose.runOnIdle { session.polish.updateStreamingPreview(streaming) }
            compose.waitUntil(5_000) { !session.polish.saving }
            session.close()
        }
    }

    private fun captureBaseline(name: String, wholeWindow: Boolean = false) {
        if (InstrumentationRegistry.getArguments().getString("refinementBaseline") != "true") return
        val directory = File(compose.activity.filesDir, "refinement-baseline").apply { mkdirs() }
        val screenshot = if (wholeWindow) {
            checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        } else {
            compose.onRoot().captureToImage().asAndroidBitmap()
        }
        try {
            File(directory, "$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            screenshot.recycle()
        }
    }
}
