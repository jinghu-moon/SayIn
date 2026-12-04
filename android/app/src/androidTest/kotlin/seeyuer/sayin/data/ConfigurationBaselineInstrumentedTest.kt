package seeyuer.sayin.data

import android.os.Bundle
import android.os.SystemClock
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.SayInApplication
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.asr.DoubaoAuth
import seeyuer.sayin.asr.DoubaoCredentials
import seeyuer.sayin.asr.QwenCredentials
import seeyuer.sayin.asr.TencentCredentials
import seeyuer.sayin.designsystem.Appearance
import seeyuer.sayin.designsystem.AppearanceMode
import seeyuer.sayin.polish.PolishAuth
import seeyuer.sayin.polish.PolishConfig
import seeyuer.sayin.polish.PolishMaxTokensField
import seeyuer.sayin.polish.PolishProtocol
import seeyuer.sayin.polish.PolishProvider
import seeyuer.sayin.polish.PolishThinking
import seeyuer.sayin.translation.CloudTranslationProvider
import seeyuer.sayin.translation.TranslationApiCredentials
import seeyuer.sayin.ui.DraftTextAppearance
import seeyuer.sayin.ui.DraftToolSurface
import seeyuer.sayin.ui.SpeakSendMode
import kotlin.coroutines.resume

/** Run against the archived isolated APK before replacing it with the unified-store build. */
@RunWith(AndroidJUnit4::class)
class ConfigurationBaselineInstrumentedTest {
    @Test fun retainNonDefaultSettingsAndCloudAccountsForUpgrade() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SayInApplication
        check(app.packageName == "seeyuer.sayin.imagetest")
        val started = SystemClock.elapsedRealtimeNanos()
        val cloud = withContext(Dispatchers.Main) { app.cloudSettings }
        withTimeout(10_000) { cloud.state.first { !it.busy } }
        val asrLoadMicros = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
        withContext(Dispatchers.Main) {
            cloud.saveCredentials(CloudProvider.Doubao) {
                DoubaoCredentials(DoubaoAuth.AppKey, "fixture-doubao-key", "", "")
            }
        }
        assertTrue(withTimeout(10_000) { cloud.state.first { !it.busy } }.configFor(CloudProvider.Doubao) != null)
        withContext(Dispatchers.Main) {
            cloud.saveCredentials(CloudProvider.Qwen) { QwenCredentials("fixture-qwen-asr-key", "ws-fixture") }
        }
        assertTrue(withTimeout(10_000) { cloud.state.first { !it.busy } }.configFor(CloudProvider.Qwen) != null)
        withContext(Dispatchers.Main) {
            cloud.saveCredentials(CloudProvider.Tencent) { TencentCredentials("10001", "FixtureId", "FixtureKey") }
        }
        val asr = withTimeout(10_000) { cloud.state.first { !it.busy } }
        assertTrue(asr.configFor(CloudProvider.Tencent) != null)
        assertTrue(asr.configFor(CloudProvider.TencentGeneral) != null)

        val speaking = withContext(Dispatchers.Main) { app.model.speaking }
        withContext(Dispatchers.Main) {
            withTimeout(10_000) {
                while (!speaking.canChangeModels || speaking.polish.saving) delay(10)
            }
            Appearance.set(app, AppearanceMode.DARK)
            DraftTextAppearance.setScale(app, DraftToolSurface.Quick, 1.3f)
            speaking.changeSendMode(SpeakSendMode.Automatic)
            speaking.changeAutoSendSeconds(6)
            assertEquals(SpeakSendMode.Automatic, speaking.sendMode)
            assertEquals(6, speaking.autoSendSeconds)

            for (provider in listOf(CloudTranslationProvider.Azure, CloudTranslationProvider.Google)) {
                val settings = checkNotNull(speaking.translationApiSettingsFor(provider))
                withTimeout(10_000) { while (settings.busy) delay(10) }
                val credentials = checkNotNull(TranslationApiCredentials.create(provider, "fixture-translation-key"))
                val saved = withTimeout(10_000) {
                    suspendCancellableCoroutine { done ->
                        speaking.saveTranslationApiCredentials(provider, credentials) { done.resume(it) }
                    }
                }
                assertTrue(saved)
                assertTrue(speaking.translationServiceReady(provider))
            }
            // A synthetic custom gateway avoids any automatic provider metadata request.
            val polish = PolishConfig(
                PolishProvider.Custom, PolishProtocol.Chat, "https://config-fixture.invalid/v1", "fixture-model",
                "fixture-polish-key", PolishAuth.Bearer, "", PolishMaxTokensField.MaxTokens, PolishThinking.None,
                name = "Fixture gateway",
            )
            val saved = withTimeout(10_000) {
                suspendCancellableCoroutine { done -> speaking.polish.save(polish) { done.resume(it == null) } }
            }
            assertTrue(saved)
            assertTrue(speaking.polish.ready)
        }

        withTimeout(10_000) { app.phrases.ready.first { it } }
        assertFalse(app.phrases.issue.value)
        val adding = SystemClock.elapsedRealtimeNanos()
        val result = app.phrases.add("配置升级夹具")
        val phraseWriteMicros = (SystemClock.elapsedRealtimeNanos() - adding) / 1_000
        assertTrue(result == PhraseWriteResult.SAVED || result == PhraseWriteResult.DUPLICATE)

        val expected = mapOf(
            "cloud-asr.bin" to "sayin.cloud.asr.v1",
            "polish-config.bin" to "sayin.ai.polish.v1",
            "azure-translation.bin" to "sayin.translation.azure.v1",
            "google-translation.bin" to "sayin.translation.google.v1",
            "phrases.bin" to "sayin.phrases.v1",
        )
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        var encryptedBytes = 0L
        for ((fileName, alias) in expected) {
            val bytes = File(app.noBackupFilesDir, fileName).length()
            assertTrue(bytes > 28)
            assertEquals(KeyProperties.KEY_ALGORITHM_AES, keys.getKey(alias, null)?.algorithm)
            encryptedBytes += bytes
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putLong("baselineAsrLoadMicros", asrLoadMicros)
            putLong("baselinePhraseWriteMicros", phraseWriteMicros)
            putLong("baselineEncryptedConfigBytes", encryptedBytes)
        })
    }
}
