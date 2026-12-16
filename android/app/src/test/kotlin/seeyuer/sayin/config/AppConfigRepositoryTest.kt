package seeyuer.sayin.config

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.TencentCredentials

class AppConfigRepositoryTest {
    @Test fun removedTencentSelectionReadsAsHunyuanWithTheSameAccount() {
        val account = ServiceAccount.from(TencentCredentials("10001", "FakeId", "fake-secret"))
        val config = AppConfig(
            core = CoreConfig(asr = AsrConfig(provider = CloudProvider.Tencent, accounts = mapOf(CloudProvider.Tencent to account.id))),
            accounts = listOf(account),
        ).validatedSnapshot()
        val envelope = ConfigEnvelope(ConfigVersion(UUID.randomUUID().toString(), 1), config)
        val encoded = configJson.encodeToString(ConfigEnvelope.serializer(), envelope)
        val currentSelection = "\"provider\":\"Tencent\""
        assertTrue(encoded.contains(currentSelection))
        val previous = encoded.replace(currentSelection, "\"provider\":\"TencentGeneral\"")
        val decoded = configJson.decodeFromString(ConfigEnvelope.serializer(), previous)
        assertEquals(config, decoded.config.validatedSnapshot())
        assertEquals(encoded, configJson.encodeToString(ConfigEnvelope.serializer(), decoded))
    }

    @Test fun editingAuthorizationScopeRequiresNewSecretMaterial() {
        val original = ServiceAccount.from(seeyuer.sayin.asr.QwenCredentials("previous", "ws-first"))
        val changed = original.copy(scope = AuthScope.QwenAsr("ws-second"))
        assertNull(changed.forEditedScope(original).secret)
        assertEquals(original.secret, original.copy(name = "renamed").forEditedScope(original).secret)
        val replacement = ServiceSecret.Key("replacement")
        assertEquals(replacement, changed.copy(secret = replacement).forEditedScope(original).secret)

        val signature = ServiceAccount.from(seeyuer.sayin.asr.TencentCredentials("10001", "FirstId", "previous"))
        val edited = signature.copy(scope = AuthScope.TencentAsr("10002"), secret = ServiceSecret.Tencent("SecondId", "previous"))
        assertNull(edited.forEditedScope(signature).secret)
    }

    @Test fun admittedWritesFinishInOrderAfterTheirWaiterLeaves() = withRepository { storage, repo ->
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        storage.beforeCommit = {
            entered.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
        }
        val first = repo.update { config -> config.copy(core = config.core.copy(ui = config.core.ui.copy(keepAwake = true))) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val waiter = async { first.await() }
            waiter.cancel()
            val second = repo.update { config -> config.copy(core = config.core.copy(send = SendConfig(seconds = 5))) }
            val export = repo.readExportSnapshot(allowLastSaved = false)
            assertFalse(export.isCompleted)
            assertFalse(repo.committed!!.config.core.ui.keepAwake)
            resume.countDown()
            assertTrue(second.await().isSuccess)
            val recorded = export.await().getOrThrow()
            assertTrue(recorded.config.core.ui.keepAwake)
            assertEquals(5, recorded.config.core.send.seconds)
            assertEquals(2L, recorded.version.revision)
        } finally { resume.countDown() }
    }

    @Test fun queuedWriteFailureRequiresExplicitPermissionToExportLastSavedSnapshot() = withRepository { storage, repo ->
        val initial = repo.committed!!
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        storage.beforeCommit = {
            entered.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            throw ConfigException(ConfigIssue.Storage)
        }
        val edit = repo.update { it.copy(core = it.core.copy(send = SendConfig(seconds = 5))) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val export = repo.readExportSnapshot(allowLastSaved = false)
            assertFalse(export.isCompleted)
            resume.countDown()
            assertTrue(edit.await().isFailure)
            assertEquals(ConfigIssue.Unsaved, (export.await().exceptionOrNull() as ConfigException).issue)
            assertEquals(initial, repo.readExportSnapshot(allowLastSaved = true).await().getOrThrow())
        } finally { resume.countDown() }
    }

    @Test fun knownRejectionKeepsSnapshotAndAmbiguousWriteRequiresReread() = withRepository { storage, repo ->
        val initial = repo.committed!!
        storage.beforeCommit = { throw ConfigException(ConfigIssue.Storage) }
        assertTrue(repo.update { it.copy(core = it.core.copy(send = SendConfig(seconds = 5))) }.await().isFailure)
        assertEquals(initial, repo.committed)
        storage.beforeCommit = { throw ConfigException(ConfigIssue.Readback) }
        assertTrue(repo.update { it.copy(core = it.core.copy(send = SendConfig(seconds = 5))) }.await().isFailure)
        assertEquals(ConfigStoreState.Unavailable(ConfigIssue.Readback), repo.state.value)
        assertTrue(repo.readCommittedSnapshot().await().isFailure)
        assertEquals(initial, repo.retryRead().await().getOrThrow())
    }

    @Test fun resetChangesSnapshotIdentityEvenWhenRevisionReturnsToZero() = withRepository { storage, repo ->
        val version = repo.committed!!.version
        storage.readIssue = ConfigIssue.MissingKey
        assertTrue(repo.retryRead().await().isFailure)
        val new = repo.resetUnavailable { true }.await().getOrThrow()
        assertNotEquals(version.keyId, new.version.keyId)
        assertEquals(version.revision, new.version.revision)
        val result = repo.apply(version, new.config) { true }.await()
        assertEquals(ConfigIssue.Stale, (result.exceptionOrNull() as ConfigException).issue)
    }

    @Test fun cleanupRetriesAfterSuccessfulReadAndNeverAfterReadFailure() = withRepository { storage, repo ->
        storage.clean = false
        repo.retryRead().await().getOrThrow()
        assertTrue((repo.state.value as ConfigStoreState.Ready).cleanupPending)
        val cleaned = storage.cleanupCalls
        storage.readIssue = ConfigIssue.InvalidFile
        assertTrue(repo.retryRead().await().isFailure)
        val reset = repo.resetUnavailable { false }.await()
        assertEquals(ConfigIssue.Busy, (reset.exceptionOrNull() as ConfigException).issue)
        assertEquals(cleaned, storage.cleanupCalls)

        storage.readIssue = null
        storage.clean = true
        repo.retryRead().await().getOrThrow()
        assertFalse((repo.state.value as ConfigStoreState.Ready).cleanupPending)
        assertEquals(cleaned + 1, storage.cleanupCalls)
    }

    private fun withRepository(block: suspend CoroutineScope.(MemoryFile, AppConfigRepository) -> Unit) = runBlocking {
        val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = MemoryFile()
            val repo = AppConfigRepository(storage, applicationScope)
            withTimeout(10_000) {
                repo.state.first { it is ConfigStoreState.Ready }
                block(storage, repo)
            }
        } finally { applicationScope.cancel() }
    }

    private class MemoryFile : ConfigPersistence {
        private var current = defaults()
        var readIssue: ConfigIssue? = null
        var beforeCommit: () -> Unit = {}
        var clean = true
        var cleanupCalls = 0

        override fun loadOrCreate(): ConfigEnvelope {
            readIssue?.let { throw ConfigException(it) }
            return current
        }
        override fun commit(before: ConfigEnvelope, after: ConfigEnvelope) {
            check(before == current)
            beforeCommit()
            current = after
        }
        override fun reset(): ConfigEnvelope {
            readIssue = null
            return defaults().also { current = it }
        }
        override fun cleanRetiredStorage(current: ConfigEnvelope): Boolean {
            cleanupCalls++
            return clean
        }

        private fun defaults() = ConfigEnvelope(ConfigVersion(UUID.randomUUID().toString(), 0), AppConfig().validatedSnapshot())
    }
}
