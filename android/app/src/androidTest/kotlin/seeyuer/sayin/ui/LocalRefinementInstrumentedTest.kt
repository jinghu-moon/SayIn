package seeyuer.sayin.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import seeyuer.sayin.asr.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import seeyuer.sayin.config.RefinementProcessing
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration
import seeyuer.sayin.models.LocalModelCatalog
import seeyuer.sayin.models.LocalModelStorage
import seeyuer.sayin.models.ModelCandidate
import seeyuer.sayin.polish.*
import seeyuer.sayin.translation.TranslationCatalog

class LocalRefinementInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun realModelRunsThroughTheDraftSessionWithoutCloudSideEffects() {
        val network = InstrumentationRegistry.getArguments().getString("refinementNetwork")
        assumeTrue(network == "online" || network == "offline")
        val context = instrumentation.targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun internetAvailable() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        assertEquals(network == "online", internetAvailable())
        val repository = context.userConfiguration
        val original = runBlocking { repository.readCommittedSnapshot().await().getOrThrow().config }
        val catalog = LocalModelCatalog(context, TranslationCatalog.read(context))
        val model = catalog.refinement.single()
        val fileName = model.files.single().path
        val folder = File(checkNotNull(context.getExternalFilesDir(null)), "p3-model-source")
        val file = File(folder, fileName)
        val temporarilyMoved = File(folder, "$fileName.moved-for-test")
        check(file.isFile && !temporarilyMoved.exists())
        val storage = LocalModelStorage(context, catalog)
        check(!storage.directory(model).exists() && !storage.isReference(model))
        val calls = AtomicInteger()
        val sends = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"choices":[{"message":{"content":"请把文档发给我。"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":8}}""".toResponseBody())
                .build()
        }.build()
        val cloud = PolishConfig(
            PolishProvider.Custom, PolishProtocol.Chat, "https://refinement.invalid/v1", "fixture-model", "fixture-key",
            PolishAuth.Bearer, "", PolishMaxTokensField.MaxTokens, PolishThinking.None,
        )
        val owner = Any()
        lateinit var session: SpeakSession
        var closeSession: (() -> Unit)? = null
        val recognition = RecordedSpeech()
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        fun run(mode: PolishMode, phrase: String, target: String? = null): PolishOutcome {
            val initial = TextFieldValue("前｜$phrase｜后", TextRange(2, 2 + phrase.length))
            main {
                session.changeDraft(initial)
                assertTrue(session.canPolish)
                session.startPolish(mode, target)
                assertTrue(session.polishState.running)
            }
            waitFor { !session.polishState.running }
            var outcome: PolishOutcome? = null
            main {
                outcome = checkNotNull(session.polishState.outcome)
                when (outcome) {
                    is PolishOutcome.Success -> {
                        assertTrue(session.draft.text.startsWith("前｜") && session.draft.text.endsWith("｜后"))
                        assertTrue(session.polishConfirmationPending)
                        assertTrue(session.canUndo)
                        session.undo()
                        assertEquals(initial, session.draft)
                    }
                    else -> assertEquals(initial, session.draft)
                }
            }
            val label = (outcome as? PolishOutcome.Failure)?.kind?.name ?: outcome!!::class.simpleName
            Log.i("RefinementP4", "network=$network mode=${mode.id} outcome=$label")
            return checkNotNull(outcome)
        }
        try {
            resetIsolatedConfiguration()
            runBlocking {
                storage.reference(ModelCandidate(model, mapOf(fileName to Uri.fromFile(file)), sourceDirectory = folder), {}, {})
            }
            main {
                session = SpeakSession(context, recognition = recognition, polishClient = { PolishClient(it, http) })
                closeSession = session::close
                session.onSendReady = { _, _ -> sends.incrementAndGet() }
                session.selectSource(SpeakInputSource.Keyboard)
                session.setVisible(owner, true)
            }
            waitFor { session.canChangeModels && session.refinementProcessing == RefinementProcessing.Local }
            main { assertTrue(session.selectRefinementModel(model.id)) }
            waitFor { session.refinementReady && !session.changingModel }
            val usageBefore = runBlocking { session.polish.usageReport(1).totals.calls }
            val voice = run(PolishMode.Voice, "嗯那个，明天下午四点左右吧，先别通知大家。")
            assertTrue("The offline voice sample must result in a draft edit: $voice", voice is PolishOutcome.Success)
            main {
                session.selectSource(SpeakInputSource.Local)
                session.setAutoLocalRefinement(true)
                session.changeDraft(TextFieldValue())
            }
            waitFor { session.source == SpeakInputSource.Local && session.autoRefinementEnabled }
            main { session.start(null) }
            waitFor { session.asr.phase == RecognitionPhase.Listening }
            main { session.finishRecording() }
            waitFor { session.polishState.running }
            waitFor { !session.polishState.running }
            main {
                assertTrue(session.polishConfirmationPending)
                assertTrue(session.draft.text.contains("四点左右"))
                assertTrue(session.draft.text.contains("别通知"))
                assertFalse(session.draft.text.contains("嗯那个"))
                session.setAutoLocalRefinement(false)
                session.selectSource(SpeakInputSource.Keyboard)
            }
            if (network == "online") {
                main { session.polish.save(cloud, activateIfUnselected = false) }
                waitFor { !session.polish.saving && session.polish.configurations.any { it.id == cloud.id } }
                main { assertTrue(session.selectRefinementProcessing(RefinementProcessing.Local)); session.polish.selectConfig(cloud.id) }
                waitFor { !session.changingModel && !session.polish.saving && session.polish.activeId == cloud.id }
                main { session.polish.updateCustomRewrite("改为礼貌请求，保留意思。") }
                waitFor { session.polish.customRewrite.isNotBlank() }
                run(PolishMode.Text, "请把文挡发给我。")
                run(PolishMode.List, "先下载日志，再重启程序，最后检查连接。")
                run(PolishMode.Formal, "麻烦你明天把报告发我一下。")
                run(PolishMode.Concise, "请你在明天上午把文档发给我一下，谢谢。")
                run(PolishMode.Custom, "把报告发给我。")
                run(PolishMode.Translate, "请把报告发给我。", "en")
            }
            val large = "请保留每条事实。".repeat(2_000)
            assertEquals(PolishOutcome.Failure(PolishFailure.InputTooLong), run(PolishMode.Text, large))
            val originalDraft = TextFieldValue("请把文挡发给我。")
            main {
                session.changeDraft(originalDraft)
                session.startPolish(PolishMode.Text)
                session.cancelPolish()
            }
            main { assertEquals(PolishOutcome.Cancelled, session.polishState.outcome); assertEquals(originalDraft, session.draft) }
            main {
                session.startPolish(PolishMode.Text)
                session.setVisible(owner, false)
            }
            waitFor { !session.polishState.running }
            main {
                assertEquals(PolishOutcome.Cancelled, session.polishState.outcome)
                assertEquals(originalDraft, session.draft)
                session.setVisible(owner, true)
            }
            check(file.renameTo(temporarilyMoved))
            main { session.startPolish(PolishMode.Text) }
            waitFor { !session.polishState.running }
            main {
                assertEquals(PolishOutcome.Failure(PolishFailure.ModelUnavailable), session.polishState.outcome)
                assertEquals(originalDraft, session.draft)
            }
            check(temporarilyMoved.renameTo(file))
            main { session.startPolish(PolishMode.Text) }
            runBlocking {
                repository.updateCore { it.copy(polish = it.polish.copy(localModelId = "missing-refinement-model", auto = false)) }
                    .await().getOrThrow()
            }
            waitFor { session.selectedRefinementModelId == "missing-refinement-model" && !session.polishState.running }
            main {
                assertEquals(PolishOutcome.Cancelled, session.polishState.outcome)
                assertEquals(originalDraft, session.draft)
                assertTrue(session.selectRefinementModel(model.id))
            }
            waitFor { session.refinementReady && !session.changingModel }
            assertEquals(0, calls.get())
            assertEquals(usageBefore, runBlocking { session.polish.usageReport(1).totals.calls })
            assertEquals(network == "online", internetAvailable())
            if (network == "online") {
                main { assertTrue(session.selectRefinementProcessing(RefinementProcessing.Cloud)) }
                waitFor { session.refinementProcessing == RefinementProcessing.Cloud && session.canPolish }
                assertTrue(run(PolishMode.Text, "请把文挡发给我。") is PolishOutcome.Success)
                assertEquals(1, calls.get())
                assertEquals(usageBefore + 1, runBlocking { session.polish.usageReport(1).totals.calls })
            }
            assertEquals(0, sends.get())
        } finally {
            if (temporarilyMoved.exists()) check(temporarilyMoved.renameTo(file))
            main { closeSession?.invoke() }
            storage.delete(model)
            runBlocking { repository.update { original }.await().getOrThrow() }
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 140_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Refinement state did not settle" }
            Thread.sleep(20)
        }
    }

    private class RecordedSpeech : RecognitionEngine {
        override val state = MutableStateFlow(RecognitionState())
        override val model = MutableStateFlow(LocalModelPhase.Ready)
        override fun prepareLocal() = Unit
        override fun start(cloud: CloudConfiguration?, autoFinish: Boolean, localSilenceMillis: Int) {
            state.value = RecognitionState(session = 1, phase = RecognitionPhase.Listening)
        }
        override fun finish() {
            state.value = RecognitionState(session = 1, finished = true, end = RecordingEnd.Manual,
                transcript = "嗯那个，明天下午四点左右吧，先别通知大家。")
        }
        override fun cancel() = clearResult()
        override fun clearResult() { state.value = RecognitionState() }
        override fun close() = Unit
    }
}
