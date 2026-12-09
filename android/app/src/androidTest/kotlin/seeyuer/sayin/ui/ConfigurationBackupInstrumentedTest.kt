package seeyuer.sayin.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import seeyuer.sayin.MainActivity
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import seeyuer.sayin.config.*
import seeyuer.sayin.data.PhraseLibraryState
import seeyuer.sayin.data.StoredPhrase
import seeyuer.sayin.ui.localization.AppLanguage
import seeyuer.sayin.ui.localization.AppLanguages
import seeyuer.sayin.ui.settings.ConfigurationBackupActivity

class ConfigurationBackupInstrumentedTest {
    @get:Rule(order = 0)
    val foregroundHost = object : ExternalResource() {
        override fun before() {
            val component = "${context.packageName}/androidx.activity.ComponentActivity"
            instrumentation.uiAutomation.executeShellCommand("am start -W -n $component").use {
                FileInputStream(it.fileDescriptor).use { stream -> stream.readBytes() }
            }
        }
    }

    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = context.userConfiguration
    private val session get() = (context.applicationContext as seeyuer.sayin.SayInApplication).model.speaking
    private val passphrase = "SayIn 密码 e\u0301 🔐123"
    private val crossDeviceMode get() = InstrumentationRegistry.getArguments().getString("portableCrossDevice")
    private val transferDirectory get() = File(context.filesDir, "configuration-fixtures").apply { mkdirs() }

    @Before fun reset() {
        resetIsolatedConfiguration()
        compose.activityRule.scenario.onActivity {
            it.startActivity(Intent(it, ConfigurationBackupActivity::class.java))
        }
        waitFor("configuration-home")
    }

    @Test fun exportsKeysAndRestoresViaPreviewAcrossActivityRecreation() {
        val mode = crossDeviceMode
        if (mode == "system-picker") {
            roundTripThroughSystemPicker()
            return
        }
        if (mode != null) {
            transferBetweenDevices(mode)
            return
        }
        val file = File(transferDirectory, "configuration-${UUID.randomUUID()}.sayinconfig.bin")
        val account = ServiceAccount(UUID.randomUUID().toString(), "Fixture", AuthScope.Google, ServiceSecret.Key("fake-google-key"))
        val source = AppConfig(core = CoreConfig(send = SendConfig(SpeakSendMode.Automatic, 5)), accounts = listOf(account),
            lexicon = LexiconConfig(phrases = PhraseLibraryState(1, listOf(StoredPhrase(UUID.randomUUID().toString(), "fixture phrase")))))
        runBlocking { repository.update { source }.await().getOrThrow() }
        val savedLanguage = compose.runOnIdle { AppLanguages.current() }
        val importLanguage = if (savedLanguage == AppLanguage.English) AppLanguage.SimplifiedChinese else AppLanguage.English
        val exportMonitor = document(Intent.ACTION_CREATE_DOCUMENT, file)
        val importMonitor = document(Intent.ACTION_OPEN_DOCUMENT, file)
        try {
            click("configuration-export-entry")
            compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
            compose.onNodeWithTag("configuration-confirm-password").performTextInput("SayIn 密码 é 🔐123")
            click("configuration-include-lexicon")
            click("configuration-choose-destination")
            waitFor("configuration-done")
            assertEquals(1, exportMonitor.hits)
            assertTrue(file.isFile && file.length() > 53)
            val exported = PortableConfigCodec.decrypt(file.readBytes(), passphrase)
            assertEquals(source.accounts, exported.validatedConfig().accounts)
            assertEquals(source.lexicon.phrases.phrases, exported.validatedConfig().lexicon.phrases.phrases)

            runBlocking { repository.update { AppConfig() }.await().getOrThrow() }
            onBackupActivity { it.recreate() }
            waitFor("configuration-done")
            // Pick a different app language before importing, so applying the file rebuilds the result page.
            compose.runOnIdle { AppLanguages.select(importLanguage) }
            waitFor("configuration-done")
            onBackupActivity { it.onBackPressedDispatcher.onBackPressed() }
            click("configuration-import-entry")
            click("configuration-open-file")
            waitFor("configuration-password")
            assertEquals(1, importMonitor.hits)
            compose.onNodeWithTag("configuration-password").performTextInput("incorrect passphrase")
            click("configuration-unlock")
            waitFor("configuration-error")
            compose.onNodeWithTag("configuration-password").performTextClearance()
            compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
            click("configuration-unlock")
            waitFor("configuration-preview")
            assertEquals(AppConfig(), repository.committed?.config)
            compose.onAllNodesWithTag("configuration-model-needed").assertCountEquals(0)
            onBackupActivity { activity ->
                val savedState = Bundle()
                instrumentation.callActivityOnSaveInstanceState(activity, savedState)
                val parcel = Parcel.obtain()
                val bytes = try {
                    parcel.writeBundle(savedState)
                    parcel.marshall()
                } finally { parcel.recycle() }
                val restored = ConfigurationTransferViewModel(
                    activity.application, SavedStateHandle(mapOf("step" to ConfigurationTransferStep.Preview.name)),
                )
                assertEquals(ConfigurationTransferStep.Import, restored.step)
                assertNull(restored.plan)
                assertFalse(restored.fileSelected)
                assertTrue(restored.password.isEmpty())
                assertTrue(bytes.size < 32_768)
                val utf16 = bytes.toString(Charsets.UTF_16LE)
                for (sensitive in listOf(passphrase, "fake-google-key", "fixture phrase", "SAYINCFG")) {
                    assertFalse(sensitive in utf16)
                    assertFalse(sensitive in bytes.toString(Charsets.UTF_8))
                }
                activity.recreate()
            }
            waitFor("configuration-preview")
            click("configuration-apply")
            // Applying the saved locale recreates both Activities. Espresso can remain
            // attached to the old Compose roots during that handoff.
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var applied = false
            while (!applied && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ConfigurationBackupActivity>().singleOrNull()
                    if (activity?.hasWindowFocus() == true) {
                        val transfer = ViewModelProvider(activity)[ConfigurationTransferViewModel::class.java]
                        applied = transfer.step == ConfigurationTransferStep.Done && transfer.importedResult &&
                            AppLanguages.current() == savedLanguage
                    }
                }
                if (!applied) SystemClock.sleep(50)
            }
            assertTrue("The recreated backup page must show that the configuration was applied", applied)
            val restored = repository.committed!!.config
            var restoredLanguage: AppLanguage? = null
            instrumentation.runOnMainSync { restoredLanguage = AppLanguages.current() }
            assertEquals(savedLanguage, restoredLanguage)
            assertEquals(source.core, restored.core)
            assertEquals(source.accounts, restored.accounts)
            assertEquals(source.lexicon.phrases.phrases, restored.lexicon.phrases.phrases)
        } finally {
            instrumentation.removeMonitor(exportMonitor)
            instrumentation.removeMonitor(importMonitor)
            file.delete()
            if (savedLanguage != null) instrumentation.runOnMainSync { AppLanguages.select(savedLanguage) }
        }
    }

    @Test fun cancelledPickerLeavesTheExportFormAvailable() {
        val monitor = instrumentation.addMonitor(documentFilter(Intent.ACTION_CREATE_DOCUMENT),
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            click("configuration-export-entry")
            compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
            compose.onNodeWithTag("configuration-confirm-password").performTextInput(passphrase)
            click("configuration-choose-destination")
            compose.waitUntil(15_000) { monitor.hits == 1 }
            compose.onNodeWithTag("configuration-export").assertExists()
            compose.onNodeWithTag("configuration-choose-destination").assertIsEnabled()
        } finally { instrumentation.removeMonitor(monitor) }

        val unwritable = File(transferDirectory, "export-failure-${UUID.randomUUID()}").apply { check(mkdir()) }
        val failure = document(Intent.ACTION_CREATE_DOCUMENT, unwritable)
        try {
            click("configuration-choose-destination")
            waitFor("configuration-error")
            assertEquals(1, failure.hits)
            assertTrue(unwritable.isDirectory)
            compose.onNodeWithTag("configuration-done").assertDoesNotExist()
            compose.onNodeWithTag("configuration-choose-destination").assertIsEnabled()
        } finally {
            instrumentation.removeMonitor(failure)
            unwritable.delete()
        }
    }

    @Test fun keyLossResetAndNoKeyImportNeverReuseCredentialsAtNewScope() {
        assertEquals("seeyuer.sayin.imagetest", context.packageName)
        val file = File(transferDirectory, "configuration-recovery-${UUID.randomUUID()}.sayinconfig")
        val source = ServiceAccount(UUID.randomUUID().toString(), "Azure fixture", AuthScope.Azure("eastus"),
            ServiceSecret.Key("fake-portable-azure-key"))
        val original = AppConfig(accounts = listOf(source))
        val old = runBlocking { repository.update { original }.await().getOrThrow() }
        val language = compose.runOnIdle { requireNotNull(AppLanguages.current()).tag }
        file.writeBytes(PortableConfigCodec.encrypt(PortableConfiguration.from(original, language, true, false, 1), passphrase))
        val monitor = document(Intent.ACTION_OPEN_DOCUMENT, file)
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("sayin.configuration.v1.${old.version.keyId}") }
            runBlocking { assertTrue(repository.retryRead().await().isFailure) }
            waitFor("configuration-recovery")
            click("configuration-reset")
            compose.onNodeWithTag("configuration-confirm-reset").performClick()
            compose.waitUntil(15_000) { repository.committed?.version?.keyId?.let { it != old.version.keyId } == true }

            click("configuration-import-entry")
            openAndUnlock()
            click("configuration-apply")
            waitFor("configuration-done")
            assertEquals(original, repository.committed?.config)
            onBackupActivity { it.onBackPressedDispatcher.onBackPressed() }

            val redirected = original.copy(accounts = listOf(source.copy(scope = AuthScope.Azure("westus"))))
            file.writeBytes(PortableConfigCodec.encrypt(PortableConfiguration.from(redirected, language, false, false, 2), passphrase))
            click("configuration-import-entry")
            openAndUnlock()

            compose.runOnIdle { assertTrue(session.beginConfigurationApply()) }
            try {
                click("configuration-apply")
                waitFor("configuration-error")
                assertEquals(source, repository.committed?.config?.account(source.id))
            } finally {
                val current = kotlinx.coroutines.CompletableDeferred(Result.failure<ConfigEnvelope>(ConfigException(ConfigIssue.Busy)))
                compose.runOnIdle { session.finishConfigurationOperation(current) }
            }

            runBlocking { repository.updateCore { it.copy(send = SendConfig(seconds = 7)) }.await().getOrThrow() }
            click("configuration-apply")
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("configuration-working").fetchSemanticsNodes().isEmpty() }
            assertEquals(7, repository.committed?.config?.core?.send?.seconds)
            click("configuration-apply")
            waitFor("configuration-done")
            assertEquals(redirected.accounts.single().copy(secret = null), repository.committed?.config?.account(source.id))
            assertEquals(2, monitor.hits)
            runBlocking { assertEquals(repository.committed, repository.retryRead().await().getOrThrow()) }
            compose.onNodeWithTag("configuration-missing-key-summary").assertExists()

            val export = document(Intent.ACTION_CREATE_DOCUMENT, file)
            try {
                onBackupActivity { it.onBackPressedDispatcher.onBackPressed() }
                click("configuration-export-entry")
                compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
                compose.onNodeWithTag("configuration-confirm-password").performTextInput(passphrase)
                click("configuration-choose-destination")
                waitFor("configuration-done")
                assertEquals(1, export.hits)
                compose.onNodeWithTag("configuration-missing-key-summary").assertDoesNotExist()
            } finally { instrumentation.removeMonitor(export) }
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
        }
    }

    @Test fun androidKdfMatchesTheIndependentVector() {
        fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val header = "534159494e43464701000102030405060708090a0b0c0d0e0f101112131415161718191a1b".hex()
        val body = "7a3db0077f7937b1bc108a6a6a23d159647d2b4d37185062c54d39cf2aca7a2d96ff77e6e83edda5cbf0cfeab9f599".hex()
        val plain = """{"schemaVersion":1,"test":"ok"}""".toByteArray()
        assertArrayEquals(header + body, PortableConfigCodec.encryptBody(plain, passphrase, header))
        assertArrayEquals(plain, PortableConfigCodec.decryptBody(header + body, "SayIn 密码 é 🔐123"))
    }

    private fun roundTripThroughSystemPicker() {
        val before = runBlocking { repository.updateCore { it.copy(send = SendConfig(seconds = 5)) }.await().getOrThrow() }
        click("configuration-export-entry")
        compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
        compose.onNodeWithTag("configuration-confirm-password").performTextInput(passphrase)
        click("configuration-choose-destination")
        val name = "SayIn-system-${UUID.randomUUID().toString().take(8)}.sayinconfig"
        val title = awaitDocumentControl { it.className == "android.widget.EditText" }
        assertTrue(title.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name)
        }))
        val save = awaitDocumentControl {
            it.viewIdResourceName?.substringAfterLast('/') in setOf("action_menu_save", "button_save") ||
                it.text?.toString().equals("Save", ignoreCase = true)
        }
        assertTrue(clickDocumentControl(save))
        waitFor("configuration-done")
        runBlocking { repository.update { AppConfig() }.await().getOrThrow() }
        onBackupActivity { it.onBackPressedDispatcher.onBackPressed() }
        click("configuration-import-entry")
        click("configuration-open-file")
        val item = awaitDocumentControl { it.text?.toString()?.startsWith(name) == true }
        assertTrue(clickDocumentControl(item))
        waitFor("configuration-password")
        compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
        click("configuration-unlock")
        waitFor("configuration-preview")
        click("configuration-apply")
        waitFor("configuration-done")
        assertEquals(before.config, repository.committed?.config)
    }

    private fun awaitDocumentControl(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            node ?: return null
            if (node.isVisibleToUser && matches(node)) return node
            for (index in 0 until node.childCount) search(node.getChild(index))?.let { return it }
            return null
        }
        var found: AccessibilityNodeInfo? = null
        compose.waitUntil(20_000) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            found = if (root?.packageName?.contains("documentsui") == true) search(root) else null
            found != null
        }
        return checkNotNull(found)
    }

    private fun clickDocumentControl(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null) {
            if (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            target = target.parent
        }
        return false
    }

    private fun transferBetweenDevices(mode: String) {
        val sourceAccount = ServiceAccount("7b470c72-963b-467f-af8c-facfa688d2e4", "Cross-device fixture", AuthScope.Google,
            ServiceSecret.Key("fake-cross-device-google-key"))
        val source = AppConfig(core = CoreConfig(send = SendConfig(SpeakSendMode.Automatic, 5)), accounts = listOf(sourceAccount),
            lexicon = LexiconConfig(phrases = PhraseLibraryState(1,
                listOf(StoredPhrase("1702ecd8-93fa-4f04-9b43-e0228e29d388", "Cross device 往返")))))
        val before = requireNotNull(repository.committed).version
        val originLanguage = compose.runOnIdle { requireNotNull(AppLanguages.current()) }
        try {
            compose.runOnIdle { AppLanguages.select(AppLanguage.English) }
            waitFor("configuration-home")
            for (withKeys in listOf(true, false)) {
                val name = if (withKeys) "with-keys.sayinconfig" else "without-keys.sayinconfig.bin"
                val file = File(transferDirectory, name)
                if (mode == "export") {
                    runBlocking { repository.update { source }.await().getOrThrow() }
                    val monitor = document(Intent.ACTION_CREATE_DOCUMENT, file)
                    try {
                        click("configuration-export-entry")
                        if (!withKeys) click("configuration-include-keys")
                        click("configuration-include-lexicon")
                        compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
                        compose.onNodeWithTag("configuration-confirm-password").performTextInput(passphrase)
                        click("configuration-choose-destination")
                        waitFor("configuration-done")
                        assertEquals(1, monitor.hits)
                        assertTrue(file.length() > 53)
                    } finally { instrumentation.removeMonitor(monitor) }
                } else {
                    check(mode == "import")
                    assertTrue(file.isFile)
                    runBlocking { repository.update { AppConfig() }.await().getOrThrow() }
                    val monitor = document(Intent.ACTION_OPEN_DOCUMENT, file)
                    try {
                        click("configuration-import-entry")
                        openAndUnlock()
                        click("configuration-apply")
                        waitFor("configuration-done")
                        val restored = runBlocking { repository.retryRead().await().getOrThrow() }
                        assertEquals(before.keyId, restored.version.keyId)
                        assertEquals(source.core, restored.config.core)
                        assertEquals(source.lexicon.phrases.phrases, restored.config.lexicon.phrases.phrases)
                        assertEquals(sourceAccount.copy(secret = sourceAccount.secret.takeIf { withKeys }),
                            restored.config.account(sourceAccount.id))
                        assertEquals(1, monitor.hits)
                    } finally { instrumentation.removeMonitor(monitor) }
                }
                onBackupActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor("configuration-home")
            }
            instrumentation.sendStatus(2, android.os.Bundle().apply { putString("configurationFixtureKeyId", before.keyId) })
        } finally { compose.runOnIdle { AppLanguages.select(originLanguage) } }
    }

    private fun onBackupActivity(action: (ConfigurationBackupActivity) -> Unit) {
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<ConfigurationBackupActivity>().single()
            action(activity)
        }
    }

    private fun openAndUnlock() {
        click("configuration-open-file")
        waitFor("configuration-password")
        compose.onNodeWithTag("configuration-password").performTextInput(passphrase)
        click("configuration-unlock")
        waitFor("configuration-preview")
    }

    private fun document(action: String, file: File): Instrumentation.ActivityMonitor =
        instrumentation.addMonitor(documentFilter(action), Instrumentation.ActivityResult(
            Activity.RESULT_OK, Intent().setData(FileProvider.getUriForFile(context, "${context.packageName}.fixtures", file))), true)

    private fun documentFilter(action: String) = IntentFilter(action).apply {
        addDataType("*/*")
        addCategory(Intent.CATEGORY_OPENABLE)
    }

    private fun click(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().assertIsEnabled().performClick()
    }

    private fun waitFor(tag: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    }
}
