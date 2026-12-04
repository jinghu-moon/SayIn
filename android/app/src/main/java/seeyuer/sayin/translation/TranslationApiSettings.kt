package seeyuer.sayin.translation

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class TranslationApiCredentials private constructor(
    val provider: CloudTranslationProvider,
    val key: String,
    val region: String,
) {
    val revision: String = UUID.randomUUID().toString()

    companion object {
        private val regionPattern = Regex("[a-z][a-z0-9]{0,63}")

        fun create(
            provider: CloudTranslationProvider,
            key: String,
            region: String = "",
        ): TranslationApiCredentials? {
            require(provider.usesDedicatedKey)
            val apiKey = key.trim()
            val location = region.trim().lowercase()
            if (apiKey.length !in 1..256 || apiKey.any { it !in '!'..'~' }) return null
            if (location.isNotEmpty() && (provider != CloudTranslationProvider.Azure || !regionPattern.matches(location))) return null
            return TranslationApiCredentials(provider, apiKey, location)
        }
    }
}

internal class TranslationApiSettings(
    context: Context,
    private val scope: CoroutineScope,
    private val provider: CloudTranslationProvider,
) {
    private val store = TranslationApiCredentialStore(context, provider)
    var credentials by mutableStateOf<TranslationApiCredentials?>(null); private set
    var busy by mutableStateOf(true); private set
    var readFailed by mutableStateOf(false); private set

    init {
        scope.launch {
            try {
                credentials = withContext(Dispatchers.IO) { store.load() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                readFailed = true
            } finally {
                busy = false
            }
        }
    }

    fun save(value: TranslationApiCredentials?, onSaved: (Boolean) -> Unit) {
        require(value == null || value.provider == provider)
        if (busy) return
        busy = true
        scope.launch {
            val saved = try {
                withContext(Dispatchers.IO) { store.save(value) }
                credentials = value
                readFailed = false
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                busy = false
            }
            onSaved(saved)
        }
    }
}

private class TranslationApiCredentialStore(context: Context, private val provider: CloudTranslationProvider) {
    private val service = provider.name.lowercase()
    private val file = AtomicFile(File(context.noBackupFilesDir, "$service-translation.bin"))
    private val alias = "sayin.translation.$service.v1"
    private val aad = "SayIn/translation/$service/v1".toByteArray()

    private fun key(create: Boolean): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create && !file.baseFile.exists())
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    fun load(): TranslationApiCredentials? = synchronized(lock) {
        val encrypted = try {
            file.openRead().use { stream ->
                val buffer = ByteArray(maxStoredBytes + 1)
                var size = 0
                while (size < buffer.size) {
                    val count = stream.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                buffer.copyOf(size)
            }
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@synchronized null
        }
        require(encrypted.size in 29..maxStoredBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, encrypted, 0, 12))
        cipher.updateAAD(aad)
        val json = JSONObject(cipher.doFinal(encrypted, 12, encrypted.size - 12).toString(Charsets.UTF_8))
        checkNotNull(TranslationApiCredentials.create(provider, json.getString("key"), json.getString("region")))
    }

    fun save(value: TranslationApiCredentials?) = synchronized(lock) {
        if (value == null) {
            file.delete()
            check(!file.baseFile.exists())
            return@synchronized
        }
        val json = JSONObject().put("key", value.key).put("region", value.region)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(aad)
        val encrypted = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private companion object {
        val lock = Any()
        const val maxStoredBytes = 1024
    }
}
