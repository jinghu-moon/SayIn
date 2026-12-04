package seeyuer.sayin.ui

import android.content.ContextWrapper
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ExternalResource
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.VoiceLinkTheme
import seeyuer.sayin.models.localModelDirectory
import seeyuer.sayin.ui.settings.StorageManagement
import seeyuer.sayin.ui.settings.StoragePage
import seeyuer.sayin.ui.settings.rememberStorageManagement

@RunWith(AndroidJUnit4::class)
class StorageManagementInstrumentedTest {
    @get:Rule(order = 0) val foreground = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val packageName = instrumentation.targetContext.packageName
            instrumentation.uiAutomation.executeShellCommand("am start -W -n $packageName/androidx.activity.ComponentActivity")
                .use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun clearUpdatesUsageAndPreservesModelAndRecordFiles() {
        val fixture = Files.createTempDirectory(compose.activity.filesDir.toPath(), "storage-test-").toFile()
        val context = object : ContextWrapper(compose.activity) {
            override fun getDataDir() = fixture
            override fun getFilesDir() = File(fixture, "files")
            override fun getNoBackupFilesDir() = File(fixture, "no_backup")
            override fun getCacheDir() = File(fixture, "cache")
            override fun getExternalCacheDir() = File(fixture, "external_cache")
        }
        fun fixtureFile(directory: File, name: String, bytes: Int): File =
            File(directory, name).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(bytes))
            }

        val model = fixtureFile(localModelDirectory(context), "model", 32_000)
        val record = fixtureFile(context.noBackupFilesDir, "history", 4_000)
        val cache = fixtureFile(context.cacheDir, "nested/cache", 2_000)
        val externalCache = fixtureFile(context.externalCacheDir, "cache", 3_000)
        val link = File(context.cacheDir, "record-link").toPath()
        Files.createSymbolicLink(link, record.toPath())
        var storage: StorageManagement? = null
        var modelsOpened = false
        try {
            compose.setContent {
                VoiceLinkTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        val manager = rememberStorageManagement()
                        LaunchedEffect(manager) {
                            storage = manager
                            manager.refresh()
                        }
                        StoragePage(manager, 1, { modelsOpened = true }, Modifier.fillMaxSize(), rememberScrollState(), openData = {})
                    }
                }
            }
            compose.waitUntil(5_000) { storage?.usage?.cache == 5_000L }
            compose.onNodeWithTag("settings-storage-total").assertTextEquals(Formatter.formatShortFileSize(context, 41_000))
            compose.onNodeWithTag("settings-local-models").assertIsDisplayed().performClick()
            compose.runOnIdle { assertTrue(modelsOpened) }
            compose.onNodeWithTag("settings-storage-clear").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { storage?.usage?.cache == 0L }
            compose.onNodeWithTag("settings-storage-total").assertTextEquals(Formatter.formatShortFileSize(context, 36_000))
            compose.onNodeWithTag("settings-storage-clear").assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.settings_storage_empty_cache)).assertIsDisplayed()
            assertFalse(cache.exists())
            assertFalse(externalCache.exists())
            assertFalse(Files.isSymbolicLink(link))
            assertEquals(32_000L, model.length())
            assertEquals(4_000L, record.length())
        } finally {
            fixture.deleteRecursively()
        }
    }
}
