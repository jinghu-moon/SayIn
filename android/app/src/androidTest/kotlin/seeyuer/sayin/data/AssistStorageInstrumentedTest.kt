package seeyuer.sayin.data

import seeyuer.sayin.config.AppConfigRepository
import seeyuer.sayin.config.ConfigException
import seeyuer.sayin.config.ConfigIssue
import seeyuer.sayin.config.EncryptedConfigFile

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistStorageInstrumentedTest {
    // Clipboard reads need the app window to be focused; MIUI also blocks a plain
    // ActivityScenario launch from a background instrumentation process, so first bring
    // the debug-only empty host forward through shell, exactly like MobileShellInstrumentedTest.
    // Every clipboard read below is explicitly one-shot and passes the verified focus flag.
    @get:Rule(order = 0)
    val foregroundHost = object : ExternalResource() {
        override fun before() {
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "am start -W -n ${InstrumentationRegistry.getInstrumentation().targetContext.packageName}/androidx.activity.ComponentActivity",
            ).use { descriptor -> FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val clipboardManager get() = context.getSystemService(ClipboardManager::class.java)

    @After
    fun clearClipboard() {
        clipboardManager.clearPrimaryClip()
    }

    @Test
    fun readsPlainHtmlEmptyImageUriIntentMultipleAndUnfocused() {
        val clipboard = AndroidClipboard(context)

        clipboardManager.setPrimaryClip(ClipData.newPlainText("text", "hello\r\nworld"))
        assertEquals(ClipboardRead.Text("hello\r\nworld", sensitive = false, multiple = false), clipboard.read(true))
        assertEquals(ClipboardRead.Unavailable, clipboard.read(false))

        clipboardManager.setPrimaryClip(ClipData.newHtmlText("html", "styled text", "<b>styled text</b>"))
        assertEquals(ClipboardRead.Text("styled text", sensitive = false, multiple = false), clipboard.read(true))

        clipboardManager.setPrimaryClip(ClipData.newPlainText("empty", ""))
        assertEquals(ClipboardRead.Empty, clipboard.read(true))

        val imageUri = Uri.parse("content://${context.packageName}.fixtures/missing-image.png")
        clipboardManager.setPrimaryClip(ClipData(ClipDescription("image", arrayOf("image/png")), ClipData.Item(imageUri)))
        assertEquals(ClipboardRead.NoText, clipboard.read(true))

        clipboardManager.setPrimaryClip(ClipData.newRawUri("uri", Uri.parse("https://example.com/private")))
        assertEquals(ClipboardRead.NoText, clipboard.read(true))

        clipboardManager.setPrimaryClip(
            ClipData.newIntent("intent", Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))),
        )
        assertEquals(ClipboardRead.NoText, clipboard.read(true))

        val multiple = ClipData.newPlainText("first", "first")
        multiple.addItem(ClipData.Item("second"))
        clipboardManager.setPrimaryClip(multiple)
        assertEquals(ClipboardRead.Text("first", sensitive = false, multiple = true), clipboard.read(true))

        clipboardManager.clearPrimaryClip()
        assertEquals(ClipboardRead.Unavailable, clipboard.read(true))
    }

    @Test
    fun reportsAndroidSensitiveFlagWhenThePlatformSupportsIt() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val description = ClipDescription("sensitive", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))
        description.setExtras(PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) })
        clipboardManager.setPrimaryClip(ClipData(description, ClipData.Item("secret")))
        assertEquals(
            ClipboardRead.Text("secret", sensitive = true, multiple = false),
            AndroidClipboard(context).read(true),
        )
    }

    @Test
    fun encryptedLibraryRoundTripsAndRefusesTamperAndWrongKey() = isolated { file, store, scope ->
        val repository = AppConfigRepository(store, scope)
        val library = PhraseLibrary(repository, scope).apply { start() }
        assertEquals(PhraseWriteResult.SAVED, library.add("私有 phrase\r\nsecond"))
        assertEquals(PhraseWriteResult.SAVED, library.add("😀"))
        val loaded = store.loadOrCreate()
        assertEquals(listOf("私有 phrase\r\nsecond", "😀"), loaded.config.lexicon.phrases.phrases.map { it.text })
        val bytes = file.readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains("私有"))

        isolated { other, otherStore, _ ->
            otherStore.loadOrCreate()
            file.copyTo(other, overwrite = true)
            assertEquals(ConfigIssue.MissingKey, assertThrows(ConfigException::class.java) { otherStore.loadOrCreate() }.issue)
        }
        val tampered = bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(tampered)
        assertEquals(ConfigIssue.InvalidFile, assertThrows(ConfigException::class.java) { store.loadOrCreate() }.issue)
        assertTrue(repository.retryRead().await().isFailure)
        withTimeout(10_000) { library.issue.first { it } }
        assertEquals(PhraseWriteResult.UNAVAILABLE, library.add("new"))
        assertArrayEquals(tampered, file.readBytes())
    }

    @Test
    fun concurrentAddsAreSerializedAndAllPersist() = isolated { _, store, scope ->
        val library = PhraseLibrary(AppConfigRepository(store, scope), scope).apply { start() }
        val results = coroutineScope {
            (1..16).map { index -> async(Dispatchers.Default) { library.add("phrase $index") } }.awaitAll()
        }
        assertTrue(results.all { it == PhraseWriteResult.SAVED })
        val observed = withTimeout(10_000) { library.state.first { it.phrases.size == 16 } }
        assertEquals(16L, observed.revision)
        assertEquals(observed, store.loadOrCreate().config.lexicon.phrases)
    }

    private fun isolated(block: suspend (File, EncryptedConfigFile, CoroutineScope) -> Unit) = runBlocking {
        val suffix = UUID.randomUUID()
        val name = "config-assist-$suffix.bin"
        val prefix = "sayin.test.configuration.assist.$suffix."
        val file = File(context.noBackupFilesDir, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try { block(file, EncryptedConfigFile(context, name, prefix) { true }, scope) }
        finally {
            scope.cancel()
            android.util.AtomicFile(file).delete()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                aliases().toList().filter { it.startsWith(prefix) }.forEach(::deleteEntry)
            }
        }
    }
}
