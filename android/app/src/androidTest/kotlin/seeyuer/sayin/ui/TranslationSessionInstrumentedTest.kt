package seeyuer.sayin.ui

import android.content.ContextWrapper
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import seeyuer.sayin.asr.*
import seeyuer.sayin.data.*
import seeyuer.sayin.translation.*

class TranslationSessionInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Before fun resetConfiguration() = resetIsolatedConfiguration()
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (!condition()) { check(System.nanoTime() < deadline) { "State did not settle" }; Thread.sleep(10) }
    }
    private class Recognition : RecognitionEngine {
        override val state = MutableStateFlow(RecognitionState())
        override val model = MutableStateFlow(LocalModelPhase.Ready)
        var starts = 0
        override fun prepareLocal() {}
        override fun start(cloud: CloudConfiguration?, autoFinish: Boolean, localSilenceMillis: Int) { starts++; state.value = RecognitionState(session = starts.toLong(), phase = RecognitionPhase.Listening) }
        override fun finish() {}
        override fun cancel() { state.value = RecognitionState() }
        override fun clearResult() {}
        override fun close() {}
    }
    private class Engine : Translator {
        var calls = 0
        var direction = TranslationDirection.Default
        var cancelled = false
        var partial: (String) -> Unit = {}
        var result = CompletableDeferred<TranslationResult>()
        var idle = CompletableDeferred<Unit>().apply { complete(Unit) }
        override suspend fun translate(file: File, model: TranslationModel, source: String, threads: Int, outputLimit: Int, timeoutMillis: Int,
            direction: TranslationDirection,
            onProgress: (TranslationProgress) -> Unit, onPartial: (String) -> Unit): TranslationResult {
            calls++; idle = CompletableDeferred(); partial = onPartial; this.direction = direction
            return try { withContext(NonCancellable) { result.await() } } finally { idle.complete(Unit) }
        }
        override fun cancel() { cancelled = true }
        override suspend fun release() { idle.await() }
        override fun close() { result.complete(TranslationResult(TranslationEnd.Cancelled)) }
    }
    private fun session(engine: Engine, recognition: Recognition = Recognition()): SpeakSession {
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("translation-test-${UUID.randomUUID()}-$name", mode)
        }
        return SpeakSession(context, TextFieldValue("原文"), recognition = recognition, translator = engine).apply {
            setVisible(Any(), true)
            updateReceiver(ClientState(connection = Connection.ONLINE, paired = true, address = "127.0.0.1", target = "target", paused = false,
                active = true, revision = "1", connectionEpoch = 1))
        }
    }

    @Test fun switchingDirectionKeepsExistingDraftAndRegeneratesHiddenTranslation() {
        val engine = Engine()
        lateinit var session: SpeakSession
        main { session = session(engine); session.toggleTranslation() }
        try {
            waitFor { engine.calls == 1 }
            val newDirection = TranslationDirection("zh-Hans", "ja")
            main { assertFalse(session.selectTranslationDirection(newDirection)) }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "English"))
            waitFor { session.translation.complete }
            main {
                assertTrue(session.selectTranslationDirection(newDirection))
                assertEquals("English", session.displayedDraft.text)
                assertEquals(TranslationDirection.Default, session.savedState.translationDirection)
            }
            awaitConfigurationWrites()
            main {
                session.toggleTranslation()
                assertEquals("原文", session.displayedDraft.text)
                engine.result = CompletableDeferred()
                session.toggleTranslation()
            }
            waitFor { engine.calls == 2 }
            main { assertEquals(newDirection, engine.direction) }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "日本語"))
            waitFor { session.translation.complete }
            main {
                assertEquals("日本語", session.displayedDraft.text)
                assertEquals("原文", session.draft.text)
                assertEquals(newDirection, session.savedState.translationDirection)
            }
        } finally { main { session.close() } }
    }

    @Test fun partialNeverSendsAndCompletedEditedTranslationPreservesOriginalAndUsesImmutableRequest() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine); session.changeSendMode(SpeakSendMode.Automatic); session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            engine.partial("partial")
            main { assertFalse(session.markSubmitted()); assertNull(session.interaction.countdown) }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "English original"))
            waitFor { session.translation.complete }
            var requestId = ""
            main {
                session.selectSource(SpeakInputSource.Keyboard)
                assertEquals("English original", session.displayedDraft.text)
                session.changeDisplayedDraft(TextFieldValue("Edited English"))
                session.completeInput()
                assertNull(session.interaction.countdown)
                assertTrue(session.markSubmitted())
                assertEquals("Edited English", session.submitted!!.text)
                assertTrue(session.submitted!!.translated)
                assertEquals("原文", session.draft.text)
                requestId = session.submitted!!.id
                val item = OutboxItem(requestId, "host", "device", "target", null, 0, "injected", "1", null, 1L)
                session.updateReceiver(session.receiver.copy(history = listOf(item)))
                assertEquals("原文", session.draft.text)
                assertNotEquals(requestId, session.draftId)
                assertEquals("Edited English", session.translation.value.text)
            }
            val suffix = "-translation-test-${UUID.randomUUID()}"
            val file = File(instrumentation.targetContext.noBackupFilesDir, "speaking$suffix.bin")
            try {
                val store = SpeakingDraftStore(instrumentation.targetContext, suffix)
                lateinit var saved: SavedSpeakingDraft
                main { saved = session.savedState }
                val ciphertext = store.seal(saved, createKey = true)
                val loaded = store.open(ciphertext)
                assertEquals(saved, loaded)
                assertFalse(ciphertext.toString(Charsets.UTF_8).contains("Edited English"))
                main {
                    val restored = session(Engine())
                    try {
                        restored.restore(loaded)
                        assertEquals("原文", restored.draft.text)
                        assertEquals("Edited English", restored.displayedDraft.text)
                        assertNull(restored.interaction.countdown)
                        assertTrue(restored.markSubmitted())
                        assertNotEquals(requestId, restored.submitted!!.id)
                    } finally { restored.close() }
                }
            } finally {
                listOf(file, File(file.path + ".bak"), File(file.path + ".new")).forEach { it.delete() }
                KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("sayin.speaking.v1$suffix") }
            }
        } finally { main { session.close() } }
    }

    @Test fun selectionReceiptRemovesOnlyTheSentTranslationAndPreservesTheOriginal() {
        val engine = Engine()
        lateinit var session: SpeakSession
        main { session = session(engine); session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "one two three"))
            waitFor { session.translation.complete }
            main {
                session.changeDisplayedDraft(TextFieldValue("one two three", TextRange(4, 7)))
                assertEquals("two", session.draftTextToCopy())
                session.removeDraftText()
                assertEquals("原文", session.draft.text)
                assertEquals(TextFieldValue("one  three", TextRange(4)), session.displayedDraft)
                session.undo()
                assertEquals(TextFieldValue("one two three", TextRange(4, 7)), session.displayedDraft)
                session.changeDisplayedDraft(session.displayedDraft.copy(selection = TextRange(4)))
                assertEquals("one two three", session.draftTextToCopy())
                session.removeDraftText()
                assertEquals("原文", session.draft.text)
                assertEquals("", session.displayedDraft.text)
                session.undo()
                assertEquals("one two three", session.displayedDraft.text)
                session.changeDisplayedDraft(session.displayedDraft.copy(selection = TextRange(4, 7)))
                assertTrue(session.markSubmitted(selectionOnly = true))
                assertEquals("two", session.submitted!!.text)
                assertEquals("one two three", session.displayedDraft.text)
                val id = session.draftId
                val item = OutboxItem(id, "host", "device", "target", null, 0, "injected", "1", null, 1L)
                session.updateReceiver(session.receiver.copy(history = listOf(item)))
                assertEquals("原文", session.draft.text)
                assertEquals(TextFieldValue("one  three", TextRange(4)), session.displayedDraft)
                assertNotEquals(id, session.draftId)
            }
        } finally { main { session.close() } }
    }

    @Test fun editClearAndLateCallbacksCannotOverwriteNewDraftOrRestartAutoSend() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine); session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            main { session.changeDraft(TextFieldValue("new")); session.changeDraft(TextFieldValue("原文")); session.clearDraft() }
            engine.partial("obsolete partial")
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "obsolete final"))
            waitFor { !session.translationStopping }
            main {
                assertEquals("", session.draft.text)
                assertNull(session.translation.ticket)
                assertNull(session.interaction.countdown)
                assertTrue(engine.cancelled)
            }
        } finally { main { session.close() } }
    }

    @Test fun newRecordingWaitsForNativeStopBeforeOpeningMicrophone() {
        val engine = Engine(); val recognition = Recognition(); lateinit var session: SpeakSession
        main { session = session(engine, recognition); session.selectSource(SpeakInputSource.Local) }
        awaitConfigurationWrites()
        main { session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            main { session.start(null); assertEquals(0, recognition.starts); assertTrue(session.preparingToRecord) }
            engine.result.complete(TranslationResult(TranslationEnd.Cancelled, "partial"))
            waitFor { recognition.starts == 1 }
            main { assertFalse(session.translationShown); assertEquals("原文", session.draft.text); assertNull(session.interaction.countdown) }
        } finally { main { session.close() } }
    }

    @Test fun translationUndoRedoAndCancelledRecordingRestoreBothRepresentations() {
        val engine = Engine(); val recognition = Recognition(); lateinit var session: SpeakSession
        main { session = session(engine, recognition); session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "Original English"))
            waitFor { session.translation.complete }
            main {
                assertTrue(session.canUndo)
                session.undo(); assertEquals("原文", session.displayedDraft.text); assertNull(session.translation.ticket)
                session.redo(); assertEquals("Original English", session.displayedDraft.text); assertTrue(session.canSendRepresentation)
                session.selectSource(SpeakInputSource.Local)
            }
            awaitConfigurationWrites()
            main { session.start(null) }
            waitFor { recognition.starts == 1 }
            main {
                recognition.state.value = RecognitionState(session = 1, phase = RecognitionPhase.Listening, transcript = "discard")
            }
            waitFor { session.draft.text.contains("discard") }
            main { session.cancelRecording() }
            waitFor { !session.translationStopping }
            main {
                assertEquals("原文", session.draft.text); assertEquals("Original English", session.displayedDraft.text)
                assertTrue(session.canSendRepresentation); assertNull(session.interaction.countdown)
                session.undo(); assertNull(session.translation.ticket); assertEquals("原文", session.draft.text)
            }
        } finally { main { session.close() } }
    }

    @Test fun selectingAnotherCatalogModelKeepsCompletedTranslationAndOnlyAffectsFutureRuns() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine); session.translateDraft() }
        try {
            waitFor { engine.calls == 1 }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "English"))
            waitFor { session.translation.complete }
            val target = session.translationModels.first { it.id != session.currentTranslationModel.id }
            main {
                assertTrue(session.selectTranslationModel(target.id))
            }
            awaitConfigurationWrites()
            main {
                assertEquals(target.id, session.currentTranslationModel.id)
                assertEquals("English", session.displayedDraft.text)
                assertTrue(session.canSendRepresentation)
                assertEquals(1, engine.calls)
                assertTrue(session.selectTranslationModel(target.id))
                assertTrue(session.selectTranslationModel(session.translationModels.first { it.id != target.id }.id))
            }
        } finally { main { session.close() } }
    }

    @Test fun recordingPreventsModelSwitchAndDelete() {
        val engine = Engine(); val recognition = Recognition(); lateinit var session: SpeakSession
        main { session = session(engine, recognition); session.selectSource(SpeakInputSource.Local) }
        awaitConfigurationWrites()
        main { session.start(null) }
        try {
            waitFor { recognition.starts == 1 }
            main {
                val target = session.translationModels.first { it.id != session.currentTranslationModel.id }
                assertFalse(session.selectTranslationModel(target.id))
                assertEquals(session.translationModels.first().id, session.currentTranslationModel.id)
            }
        } finally { main { session.close() } }
    }

    @Test fun imeTransactionClearAndImmutableRequestDoNotResurrectSubmittedText() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine) }
        try {
            main {
                session.changeDraft(TextFieldValue("原文n", composition = androidx.compose.ui.text.TextRange(2,3)))
                session.changeDraft(TextFieldValue("原文ni", composition = androidx.compose.ui.text.TextRange(2,4)))
                assertFalse(session.canUndo)
                session.changeDraft(TextFieldValue("原文你"))
                session.undo(); assertEquals("原文", session.draft.text)
                session.redo(); assertEquals("原文你", session.draft.text)
                session.clearDraft(); session.undo(); assertEquals("原文你", session.draft.text)
                assertTrue(session.markSubmitted()); assertFalse(session.canUndo)
                session.changeDraft(TextFieldValue("must not mutate frozen request")); assertEquals("原文你", session.draft.text)
                val item = OutboxItem(session.draftId, "host", "device", "target", null, 0, "injected", "1", null, 1L)
                session.updateReceiver(session.receiver.copy(history = listOf(item)))
                assertEquals("", session.draft.text); assertFalse(session.canUndo)
                session.undo(); assertEquals("", session.draft.text)
            }
        } finally { main { session.close() } }
    }

    @Test fun quickHandoverSharesTaskAndTruncationErrorsAndRangeChangesCannotSend() {
        for (end in listOf(TranslationEnd.Truncated, TranslationEnd.Error, TranslationEnd.Cancelled, TranslationEnd.Timeout)) {
            val engine = Engine(); lateinit var session: SpeakSession
            main { session = session(engine); session.translateDraft() }
            try {
                waitFor { engine.calls == 1 }
                main {
                    val mainOwner = Any(); val quickOwner = Any()
                    session.setVisible(mainOwner, true); session.setVisible(quickOwner, true); session.setVisible(mainOwner, false)
                    assertEquals(1, engine.calls)
                    session.updateReceiver(session.receiver.copy(paused = true))
                }
                engine.result.complete(TranslationResult(end, "incomplete"))
                waitFor { !session.translation.running }
                main { assertFalse(session.markSubmitted()); assertEquals("原文", session.draft.text); assertNull(session.interaction.countdown) }
            } finally { main { session.close() } }
        }
    }
    @Test fun translationButtonReusesEditedCacheAndNeverReauthorizesAutomaticSend() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine); session.changeSendMode(SpeakSendMode.Automatic); session.toggleTranslation() }
        try {
            waitFor { engine.calls == 1 }
            engine.partial("partial")
            main { assertEquals("原文", session.displayedDraft.text); assertFalse(session.translationShown) }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "English"))
            waitFor { session.translation.complete }
            main {
                session.changeDisplayedDraft(TextFieldValue("Edited English"))
                repeat(3) {
                    session.toggleTranslation(); assertEquals("原文", session.displayedDraft.text)
                    session.toggleTranslation(); assertEquals("Edited English", session.displayedDraft.text)
                    assertNull(session.interaction.countdown)
                }
                assertEquals(1, engine.calls)
                session.toggleTranslation(); session.changeDraft(TextFieldValue("new source"))
                assertNull(session.translation.ticket); assertFalse(session.translationShown)
            }
        } finally { main { session.close() } }
    }

    @Test fun cancelDiscardsPartialAndLateSuccessfulResultCannotSwitchBackToTranslation() {
        val engine = Engine(); lateinit var session: SpeakSession
        main { session = session(engine); session.toggleTranslation() }
        try {
            waitFor { engine.calls == 1 }
            engine.partial("partial English")
            main {
                session.toggleTranslation()
                assertFalse(session.translationShown); assertEquals("原文", session.displayedDraft.text)
                assertTrue(session.translation.value.text.isEmpty()); assertNull(session.translation.ticket)
            }
            engine.result.complete(TranslationResult(TranslationEnd.Complete, "obsolete English"))
            waitFor { !session.translationStopping }
            main {
                assertEquals("原文", session.displayedDraft.text); assertFalse(session.translationShown)
                assertTrue(session.translation.value.text.isEmpty()); assertNull(session.interaction.countdown)
            }
        } finally { main { session.close() } }
    }

}
