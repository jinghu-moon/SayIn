package seeyuer.sayin.data

import android.content.Context
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.DoubaoAuth
import seeyuer.sayin.asr.DoubaoCredentials
import seeyuer.sayin.asr.QwenCredentials
import seeyuer.sayin.asr.TencentCredentials
import seeyuer.sayin.asr.cloudProfiles
import seeyuer.sayin.config.*
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishMaxTokensField
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.PolishThinking
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.translation.TranslationApiCredentials

@RunWith(AndroidJUnit4::class)
class UnifiedConfigurationInstrumentedTest {
    @Test fun accountsAndSharedBindingsSurviveEncryptedReadback() = isolated { store, file, _, _ ->
        val initial = store.loadOrCreate()
        val asr = listOf(
            ServiceAccount.from(DoubaoCredentials(DoubaoAuth.AppIdToken, "", "test-app", "fake-doubao-token")),
            ServiceAccount.from(QwenCredentials("fake-qwen-asr-key", "ws-test")),
            ServiceAccount.from(TencentCredentials("10001", "FakeId", "fake-tencent-key")),
        )
        val azure = ServiceAccount.from(checkNotNull(TranslationApiCredentials.create(CloudTranslationProvider.Azure, "fake-azure-key", "eastus")))
        val google = ServiceAccount.from(checkNotNull(TranslationApiCredentials.create(CloudTranslationProvider.Google, "fake-google-key")))
        val qwen = polishAccount(PolishProvider.Qwen, "https://dashscope.aliyuncs.com/compatible-mode/v1", "fake-polish-key")
        val deepSeek = polishAccount(PolishProvider.DeepSeek, "https://api.deepseek.com/v1", "fake-deepseek-key")
        val gateway = polishAccount(PolishProvider.Custom, "https://gateway.example.com/v1", "fake-gateway-key")
        val polish = PolishPreferences(profiles = listOf(polishProfile(qwen, "qwen3.8-flash"),
            polishProfile(deepSeek, "deepseek-chat"), polishProfile(gateway, "gateway-model")), activeId = gateway.id)
        val core = initial.config.core.copy(
            asr = AsrConfig(provider = CloudProvider.Tencent,
                accounts = CloudProvider.entries.take(3).zip(asr.map { it.id }).toMap() + (CloudProvider.DeepSeek to deepSeek.id)),
            polish = polish,
            translation = TranslationConfig(accounts = mapOf(
                CloudTranslationProvider.Qwen to qwen.id, CloudTranslationProvider.Azure to azure.id,
                CloudTranslationProvider.Google to google.id,
            )),
        )
        val next = initial.copy(version = initial.version.copy(revision = 1), config = AppConfig(core,
            asr + listOf(azure, google, qwen, deepSeek, gateway), LexiconConfig(asrHotwords = listOf("SayIn", "语音"))).validatedSnapshot())
        store.commit(initial, next)
        val loaded = store.loadOrCreate()
        assertEquals(next, loaded)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("fake-"))
        val profiles = loaded.config.cloudProfiles()
        assertEquals("fake-doubao-token", profiles.doubao?.accessToken)
        assertEquals("ws-test", profiles.qwen?.workspaceId)
        assertEquals("fake-tencent-key", (profiles.credentials as TencentCredentials).secretKey)
        assertTrue(profiles.deepSeekUsesPolishKey)
        assertEquals("fake-deepseek-key", profiles.deepSeek?.apiKey)
        assertEquals(deepSeek.id, loaded.config.core.asr.accounts[CloudProvider.DeepSeek])
        assertEquals("eastus", loaded.config.account(azure.id)?.translationCredentials()?.region)
        assertEquals("fake-google-key", loaded.config.account(google.id)?.translationCredentials()?.key)
        assertEquals("fake-gateway-key", loaded.config.account(gateway.id)?.polishConfig(polish.profiles.last())?.key)
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            CloudTranslationProvider.Qwen.endpoint(loaded.config.account(qwen.id)?.polishConfig(polish.profiles.first())).toString())
    }

    @Test fun keyLossBlocksOverwriteAndExplicitResetCreatesFreshIdentity() = isolated { store, file, keys, prefix ->
        val original = store.loadOrCreate()
        val before = file.readBytes()
        keys.deleteEntry(prefix + original.version.keyId)
        assertEquals(ConfigIssue.MissingKey, assertThrows(ConfigException::class.java) { store.loadOrCreate() }.issue)
        assertThrows(ConfigException::class.java) { store.commit(original, original.copy(version = original.version.copy(revision = 1))) }
        assertArrayEquals(before, file.readBytes())
        val reset = store.reset()
        assertNotEquals(original.version.keyId, reset.version.keyId)
        assertEquals(reset, store.loadOrCreate())
        assertTrue(store.cleanRetiredStorage(reset))
    }

    @Test fun abandonedWriteAndBackupRecoverOnlyCommittedData() = isolated { store, file, _, _ ->
        val original = store.loadOrCreate()
        val saved = file.readBytes()
        File(file.path + ".new").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(original, store.loadOrCreate())
        assertFalse(File(file.path + ".new").exists())
        File(file.path + ".bak").writeBytes(saved)
        file.writeBytes(byteArrayOf(4, 5, 6))
        assertEquals(original, store.loadOrCreate())
        assertArrayEquals(saved, file.readBytes())
    }

    @Test fun failedAtomicReplacementKeepsAuthenticatedSnapshot() = isolated { store, file, _, _ ->
        val original = store.loadOrCreate()
        val saved = file.readBytes()
        val staging = File(file.path + ".new")
        assertTrue(staging.mkdir())
        val obstruction = File(staging, "write-failure")
        obstruction.writeText("fixture")
        try {
            val next = original.copy(version = original.version.copy(revision = 1))
            assertEquals(ConfigIssue.Storage, assertThrows(ConfigException::class.java) { store.commit(original, next) }.issue)
            assertArrayEquals(saved, file.readBytes())
            assertEquals(original, store.loadOrCreate())
        } finally {
            obstruction.delete()
            staging.delete()
        }
    }

    @Test fun authenticationFailurePreservesFileUntilExplicitReset() = isolated { store, file, _, _ ->
        val original = store.loadOrCreate()
        val altered = file.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(altered)
        assertEquals(ConfigIssue.InvalidFile, assertThrows(ConfigException::class.java) { store.loadOrCreate() }.issue)
        assertArrayEquals(altered, file.readBytes())
        val replacement = store.reset()
        assertNotEquals(original.version.keyId, replacement.version.keyId)
        assertEquals(replacement, store.loadOrCreate())
    }

    @Test fun sameSnapshotWithNewRevisionUsesNewGcmIv() = isolated { store, file, _, _ ->
        val original = store.loadOrCreate()
        val bytes = file.readBytes()
        val updated = original.copy(version = original.version.copy(revision = 1))
        store.commit(original, updated)
        assertFalse(bytes.copyOfRange(33, 45).contentEquals(file.readBytes().copyOfRange(33, 45)))
        assertEquals(updated, store.loadOrCreate())
    }

    @Test fun missingFileWithExistingKeyRequiresRecovery() = isolated { store, file, _, _ ->
        val original = store.loadOrCreate()
        assertTrue(file.delete())
        assertEquals(ConfigIssue.MissingFile, assertThrows(ConfigException::class.java) { store.loadOrCreate() }.issue)
        assertFalse(file.exists())
        val recovered = store.reset()
        assertNotEquals(original.version.keyId, recovered.version.keyId)
        assertTrue(store.cleanRetiredStorage(recovered))
    }

    private fun polishAccount(provider: PolishProvider, url: String, key: String) = ServiceAccount(
        UUID.randomUUID().toString(), provider.name, AuthScope.Polish(provider, PolishProtocol.Chat, PolishAuth.Bearer, url), ServiceSecret.Key(key),
    )

    private fun polishProfile(account: ServiceAccount, model: String) =
        PolishProfile(account.id, model, "", PolishMaxTokensField.MaxTokens, PolishThinking.None, 7L)

    private fun isolated(block: (EncryptedConfigFile, File, KeyStore, String) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = UUID.randomUUID()
        val file = File(context.noBackupFilesDir, "test-config-$marker.bin")
        val prefix = "sayin.test.configuration.$marker."
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try { block(EncryptedConfigFile(context, file.name, prefix) { true }, file, keys, prefix) }
        finally {
            AtomicFile(file).delete()
            keys.aliases().toList().filter { it.startsWith(prefix) }.forEach(keys::deleteEntry)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ConfigurationUpgradeInstrumentedTest {
    @Test fun retiredSettingsAndKeysAreRemovedAfterUnifiedStoreIsReadable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        check(InstrumentationRegistry.getArguments().getString("configurationUpgrade") == "true")
        val ready = withTimeout(10_000) { context.userConfiguration.state.first { it is ConfigStoreState.Ready } } as ConfigStoreState.Ready
        assertFalse(ready.cleanupPending)
        assertEquals(AppConfig(), ready.envelope.config)
        assertEquals(ready.envelope, EncryptedConfigFile(context).loadOrCreate())
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val retired = mapOf("cloud-asr.bin" to "sayin.cloud.asr.v1", "polish-config.bin" to "sayin.ai.polish.v1",
            "azure-translation.bin" to "sayin.translation.azure.v1", "google-translation.bin" to "sayin.translation.google.v1",
            "phrases.bin" to "sayin.phrases.v1")
        for ((file, alias) in retired) {
            assertFalse(keyStore.containsAlias(alias))
            for (suffix in listOf("", ".bak", ".new")) assertFalse(File(context.noBackupFilesDir, file + suffix).exists())
        }
        assertTrue(keyStore.containsAlias("sayin.configuration.v1.${ready.envelope.version.keyId}"))
        assertFalse(context.getSharedPreferences("appearance", Context.MODE_PRIVATE).contains("mode"))
        val presentation = context.getSharedPreferences("presentation", Context.MODE_PRIVATE)
        for (key in listOf("quick_draft_text_scale", "auto_send", "auto_send_seconds")) assertFalse(presentation.contains(key))
    }
}
