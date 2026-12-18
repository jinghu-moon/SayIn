package seeyuer.sayin.config

import java.io.ByteArrayInputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import seeyuer.sayin.data.PhraseLibraryState
import seeyuer.sayin.data.StoredPhrase
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.PolishProtocol

class PortableConfigurationTest {
    private val password = "SayIn 密码 e\u0301 🔐123"
    private val header = "534159494e43464701000102030405060708090a0b0c0d0e0f101112131415161718191a1b".hex()
    private val key = "fixture-google-key"
    private val google = ServiceAccount(id(), "Google", AuthScope.Google, ServiceSecret.Key(key))
    private val azure = ServiceAccount(id(), "Azure", AuthScope.Azure("eastus"), ServiceSecret.Key("fixture-azure-key"))
    private val base = AppConfig(
        core = CoreConfig(translation = TranslationConfig(cloud = true, provider = CloudTranslationProvider.Azure,
            accounts = mapOf(CloudTranslationProvider.Google to google.id, CloudTranslationProvider.Azure to azure.id))),
        accounts = listOf(google, azure),
        lexicon = LexiconConfig(phrases = PhraseLibraryState(9, listOf(StoredPhrase(id(), "中文")))),
    ).validatedSnapshot()

    @Test fun independentVectorPinsPlatformKdfAndAad() {
        val plain = """{"schemaVersion":1,"test":"ok"}""".toByteArray()
        val body = "7a3db0077f7937b1bc108a6a6a23d159647d2b4d37185062c54d39cf2aca7a2d96ff77e6e83edda5cbf0cfeab9f599".hex()
        assertArrayEquals(header + body, PortableConfigCodec.encryptBody(plain, password, header))
        assertArrayEquals(plain, PortableConfigCodec.decryptBody(header + body, "SayIn 密码 é 🔐123"))
        rejects(PortableConfigIssue.InvalidPayload) { PortableConfigCodec.decrypt(header + body, password) }
    }

    @Test fun includesKeysAndPreservesUnicodeAndLargestPhraseGroup() {
        val phrases = List(100) { number -> StoredPhrase(id(), "😀".repeat(3997) + number.toString().padStart(3, '0')) }
        val customAccounts = List(32) { index ->
            ServiceAccount(id(), "Account $index", AuthScope.Polish(PolishProvider.Custom, PolishProtocol.Chat,
                PolishAuth.Bearer, "https://models.example/v1"), ServiceSecret.Key("\\".repeat(8192)))
        }
        val otherAccounts = List(6) { google.copy(id = id()) }
        val source = base.copy(accounts = base.accounts + customAccounts + otherAccounts,
            lexicon = base.lexicon.copy(phrases = PhraseLibraryState(1, phrases)))
        val exported = PortableConfiguration.from(source, "zh-Hans", true, true, 100)
        val file = PortableConfigCodec.encrypt(exported, password)
        assertTrue(file.size in 1_600_000..PortableConfigCodec.MAX_FILE_BYTES)
        assertFalse(file.toString(Charsets.ISO_8859_1).contains(key))
        val decoded = PortableConfigCodec.decrypt(PortableConfigCodec.readFile(ByteArrayInputStream(file)), password)
        assertEquals(exported, decoded)
        assertEquals(phrases, decoded.validatedConfig().lexicon.phrases.phrases)
    }

    @Test fun fileErrorsAndAuthenticationAreDistinct() {
        val file = PortableConfigCodec.encrypt(PortableConfiguration.from(base, "", true, false, 1), password)
        rejects(PortableConfigIssue.Authentication) { PortableConfigCodec.decrypt(file, "different password") }
        rejects(PortableConfigIssue.Authentication) { PortableConfigCodec.decrypt(file, " $password") }
        rejects(PortableConfigIssue.Authentication) { PortableConfigCodec.decrypt(file, password.replace("SayIn", "sayin")) }
        for (offset in listOf(9, 25, file.lastIndex)) {
            val changed = file.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() }
            rejects(PortableConfigIssue.Authentication) { PortableConfigCodec.decrypt(changed, password) }
        }
        rejects(PortableConfigIssue.Version) { PortableConfigCodec.validateHeader(file.copyOf().apply { this[8] = 2 }) }
        rejects(PortableConfigIssue.FileType) { PortableConfigCodec.validateHeader(file.copyOf(52)) }
        rejects(PortableConfigIssue.Authentication) { PortableConfigCodec.decrypt(file.copyOf(file.size - 1), password) }
        rejects(PortableConfigIssue.TooLarge) {
            PortableConfigCodec.readFile(ByteArrayInputStream(ByteArray(PortableConfigCodec.MAX_FILE_BYTES + 1)))
        }
        assertNull(PortableConfigCodec.normalizePassword("123456789012\ud800"))
    }

    @Test fun authenticatedMalformedPayloadsAreRejected() {
        val portable = PortableConfiguration.from(base, "", true, true, 1)
        val json = configJson.encodeToString(PortableConfiguration.serializer(), portable)
        val invalid = listOf(
            json.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
            json.replace("\"appearance\":\"SYSTEM\",", ""),
            json.replace("\"modelId\":null,", ""),
            json.replace("\"keepAwake\":false", "\"keepAwake\":null"),
            json.replaceFirst(google.id, google.id.uppercase()),
            json.replace("\"Google\"", "\"bad\\ud800\""),
            configJson.encodeToString(PortableConfiguration.serializer(), portable.copy(coreSettings = portable.coreSettings.copy(
                accounts = portable.coreSettings.accounts + portable.coreSettings.accounts.first()))),
            configJson.encodeToString(PortableConfiguration.serializer(), portable.copy(credentials = portable.credentials!! + portable.credentials.first())),
            configJson.encodeToString(PortableConfiguration.serializer(), portable.copy(credentials = emptyList(), lexicon = null)),
            "{\"x\":" + "[".repeat(25) + "0" + "]".repeat(25) + "}",
        ).map(String::toByteArray) + byteArrayOf(0xc0.toByte(), 0xaf.toByte())
        for ((index, bytes) in invalid.withIndex()) {
            val encrypted = PortableConfigCodec.encryptBody(bytes, password, header)
            assertEquals("invalid case $index", PortableConfigIssue.InvalidPayload,
                assertThrows(PortableConfigException::class.java) { PortableConfigCodec.decrypt(encrypted, password) }.issue)
        }
    }

    @Test fun planRetainsOnlyCorrespondingKeysAndUsesWholeGroups() {
        val removed = ServiceAccount(id(), "Remove", AuthScope.Google, ServiceSecret.Key("unused"))
        val source = base.copy(accounts = listOf(google.copy(name = "New name"), azure.copy(scope = AuthScope.Azure("westus"))),
            lexicon = LexiconConfig())
        val target = ConfigEnvelope(ConfigVersion(id(), 4), base.copy(accounts = base.accounts + removed))
        val file = PortableConfiguration.from(source, "en", false, false, 1)
        val omitted = plan(file, target)
        assertEquals(key, (omitted.config.account(google.id)?.secret as ServiceSecret.Key).value)
        assertNull(omitted.config.account(azure.id)?.secret)
        assertNull(omitted.config.account(removed.id))
        assertEquals(base.lexicon, omitted.config.lexicon)
        assertEquals(listOf(ImportedAccountAction.KeptKey, ImportedAccountAction.ClearedForChangedScope, ImportedAccountAction.Removed),
            omitted.accounts.map { it.action })
        val included = plan(PortableConfiguration.from(source, "en", true, true, 1), target)
        assertEquals(source.account(azure.id)?.secret, included.config.account(azure.id)?.secret)
        assertEquals(10L, included.config.lexicon.phrases.revision)
        assertTrue(included.config.lexicon.phrases.phrases.isEmpty())
        val empty = plan(file, ConfigEnvelope(ConfigVersion(id(), 0), AppConfig()))
        assertEquals(2, empty.missingKeys)
    }

    @Test fun missingLocalModelRetainsItsSelectionAndDoesNotChooseCloud() {
        val source = base.copy(core = base.core.copy(translation = base.core.translation.copy(cloud = false, modelId = "cm-1")))
        val imported = plan(PortableConfiguration.from(source, "", true, false, 1),
            ConfigEnvelope(ConfigVersion(id(), 0), base))
        assertEquals(setOf("cm-1"), imported.unavailableModels)
        assertEquals("cm-1", imported.config.core.translation.modelId)
        assertFalse(imported.config.core.translation.cloud)
    }

    @Test fun offlineRefinementRestoresItsModelAndTurnsOffAutomaticProcessing() {
        val preferences = PolishPreferences(processingOverride = RefinementProcessing.Local,
            localModelId = "qwen35-08b", auto = true, streaming = true, customRewrite = "保持原意")
        val source = base.copy(core = base.core.copy(polish = preferences))
        val file = PortableConfiguration.from(source, "", false, false, 1)
        val decoded = PortableConfigCodec.decrypt(PortableConfigCodec.encrypt(file, password), password)
        val imported = plan(decoded, ConfigEnvelope(ConfigVersion(id(), 0), base))
        assertEquals(setOf("qwen35-08b"), imported.unavailableModels)
        assertEquals(preferences.copy(auto = false), imported.config.core.polish)
        assertTrue(imported.config.core.translation.cloud)
        assertThrows(IllegalArgumentException::class.java) {
            source.copy(core = source.core.copy(polish = preferences.copy(localModelId = null))).validatedSnapshot()
        }
    }

    private fun plan(file: PortableConfiguration, target: ConfigEnvelope) =
        ConfigurationImportPlan.build(file, target, "", emptySet(), "x-asr", "hy-mt3")

    private fun rejects(issue: PortableConfigIssue, action: () -> Unit) =
        assertEquals(issue, assertThrows(PortableConfigException::class.java, action).issue)

    private fun id() = UUID.randomUUID().toString()
    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
