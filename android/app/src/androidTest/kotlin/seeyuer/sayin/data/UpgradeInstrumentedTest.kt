package seeyuer.sayin.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpgradeInstrumentedTest {
    @Test fun opensV2DataAndQueriesOriginalPairWithoutReplayingRequests() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName == "seeyuer.sayin.imagetest")
        val arguments = InstrumentationRegistry.getArguments()
        val port = checkNotNull(arguments.getString("upgradePort"))
        val withImage = arguments.getString("upgradeImage") == "true"
        val configurationUpgrade = arguments.getString("configurationUpgrade") == "true"
        val receiptCount = if (withImage) 4 else 3
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String) = target.getDatabasePath("v2-upgrade-$name")
            override fun getSharedPreferences(name: String, mode: Int) =
                target.getSharedPreferences("v2-upgrade-$name", mode)
        }
        check(context.getDatabasePath("sayin-outbox.db").isFile)
        val v2DraftStore = SpeakingDraftStore(context, "-v2-upgrade")
        val legacyDraft = checkNotNull(v2DraftStore.readLegacy())
        val legacyContent = v2DraftStore.open(legacyDraft)
        assertEquals("fixture draft", legacyContent.text)
        val draftStore = if (configurationUpgrade) SpeakingDraftStore(context) else v2DraftStore

        val queried = Channel<String>(Channel.UNLIMITED)
        val repository = SayInRepository(context, HostDiscovery { _, _ -> emptyList() }, draftStore = draftStore,
            queryCompleted = { queried.trySend(it) })
        try {
            suspend fun await(stage: String, predicate: (ClientState) -> Boolean): ClientState {
                try {
                    return withTimeout(15_000) {
                        repository.state.first {
                            check(it.storageHealthy && it.issue == null) { "Upgrade client failed at $stage: ${it.issue}" }
                            predicate(it)
                        }
                    }
                } catch (timeout: TimeoutCancellationException) {
                    val state = repository.state.value
                    throw AssertionError("Upgrade timed out at $stage: paired=${state.paired}, " +
                        "rows=${state.history.size}, decrypted=${state.historyText.size}, " +
                        "connection=${state.connection}", timeout)
                }
            }

            val before = await("load retained data") { it.paired && it.history.size == receiptCount && it.historyText.size == 3 }
            val draft = if (configurationUpgrade) checkNotNull(repository.loadSpeakingDraft()) else legacyContent
            val identity = before.pairedTargets.single()
            assertEquals(identity.hostId, before.selectedHostId)
            assertTrue(before.history.all { it.hostId == identity.hostId && it.deviceId == identity.pairId })
            assertEquals(setOf("expired", "injected", "uncertain"), before.history.map { it.state }.toSet())
            val injected = before.history.single { it.kind == "text" && it.state == "injected" }
            if (withImage) {
                val image = before.history.single { it.kind == "image" }
                assertEquals("injected", image.state)
                val metadata = checkNotNull(before.historyImages[image.key])
                assertEquals(32, metadata.width)
                assertEquals(32, metadata.height)
                val bitmap = checkNotNull(repository.historyImage(image.key, 256))
                try { assertEquals(0xff2277aa.toInt(), bitmap.getPixel(16, 16)) }
                finally { bitmap.recycle() }
            }
            val uncertain = before.history.single { it.state == "uncertain" }
            if (configurationUpgrade) {
                assertEquals("fixture: uncertain", draft.text)
                assertEquals(uncertain.id, draft.requestId)
            }
            assertEquals("中文 😀 {ENTER}", before.historyText[injected.key])
            assertEquals("Fixture Editor", before.historyApplications[injected.key]?.name)
            assertTrue(uncertain.historyHidden)

            // Replace the ephemeral loopback route only. Authenticating on the
            // upgraded server proves that the original certificate and token work.
            repository.updateAddress("127.0.0.1", port)
            await("update route") { it.port.toString() == port }
            repository.foreground(true)
            val online = await("authenticate original pair") { it.connection == Connection.ONLINE && !it.recovering }
            assertEquals("outcome_review_required", online.pauseReason)
            assertFalse(online.ready)
            assertEquals(identity.copy(port = port.toInt()), online.pairedTargets.single())

            while (queried.tryReceive().isSuccess) Unit
            before.history.forEach {
                repository.action(it.key, "query")
                withTimeout(15_000) { check(queried.receive().isNotEmpty()) }
            }
            val after = await("query original receipts") { state ->
                state.history.size == receiptCount && !state.recovering &&
                    (configurationUpgrade || state.history.all { it.requestRev == "0" })
            }
            assertEquals(before.history.associate { it.id to it.state }, after.history.associate { it.id to it.state })
            assertEquals(before.history.associate { it.id to it.order }, after.history.associate { it.id to it.order })
            assertEquals(before.historyText, after.historyText)
            assertEquals(before.historyImages, after.historyImages)
            if (configurationUpgrade) {
                fun receiptMetadata(state: ClientState) = state.history.associate { item ->
                    item.id to listOf(item.requestRev, item.executionStage, item.uncertainScope, item.confirmed,
                        item.method, item.reason, item.historyHidden)
                }
                assertEquals(receiptMetadata(before), receiptMetadata(after))
                assertEquals(before.historyApplications, after.historyApplications)
            } else {
                assertNull(after.history.single { it.id == injected.id }.executionStage)
                assertEquals("global", after.history.single { it.id == uncertain.id }.uncertainScope)
            }
            assertTrue(after.history.single { it.id == uncertain.id }.historyHidden)
            assertTrue(after.paused)
            assertEquals(draft, repository.loadSpeakingDraft())
            if (configurationUpgrade) assertEquals(legacyContent, v2DraftStore.open(checkNotNull(v2DraftStore.readLegacy())))
            else assertNull(draftStore.readLegacy())
        } finally {
            repository.close()
        }
    }
}
