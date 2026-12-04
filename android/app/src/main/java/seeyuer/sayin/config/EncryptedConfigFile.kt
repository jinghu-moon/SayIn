package seeyuer.sayin.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.SerializationException

internal class EncryptedConfigFile(
    private val context: Context,
    private val name: String = "configuration.bin",
    private val keyPrefix: String = "sayin.configuration.v1.",
    private val cleanup: () -> Boolean = { clearRetiredConfiguration(context) },
) : ConfigPersistence {
    private val file = AtomicFile(File(context.noBackupFilesDir, name))

    override fun loadOrCreate(): ConfigEnvelope = storageOperation {
        val keys = openKeys()
        val bytes = readBytes()
        if (bytes != null) decode(bytes, keys)
        else {
            if (configurationAliases(keys).isNotEmpty() || hasArtifact()) throw ConfigException(ConfigIssue.MissingFile)
            replaceWithDefaults()
        }
    }

    override fun commit(before: ConfigEnvelope, after: ConfigEnvelope) = storageOperation {
        val keys = openKeys()
        val old = try { readBytes() } catch (_: Exception) { throw ConfigException(ConfigIssue.Readback) }
            ?: throw ConfigException(ConfigIssue.Readback)
        val observed = try { decode(old, keys) } catch (_: Exception) { throw ConfigException(ConfigIssue.Readback) }
        if (observed != before) throw ConfigException(ConfigIssue.Readback)
        writeAndVerify(encode(after, key(keys, UUID.fromString(after.version.keyId))), old)
    }

    override fun reset(): ConfigEnvelope = storageOperation(::replaceWithDefaults)

    override fun cleanRetiredStorage(current: ConfigEnvelope): Boolean {
        val currentAlias = alias(UUID.fromString(current.version.keyId))
        val keysClean = runCatching {
            val keys = openKeys()
            val retired = configurationAliases(keys).filter { it != currentAlias }
            var clean = true
            for (alias in retired) {
                if (runCatching { keys.deleteEntry(alias); !keys.containsAlias(alias) }.getOrDefault(false).not()) clean = false
            }
            clean
        }.getOrDefault(false)
        return cleanup() && keysClean
    }

    private fun replaceWithDefaults(): ConfigEnvelope {
        val keyId = UUID.randomUUID()
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias(keyId), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()
        val value = ConfigEnvelope(ConfigVersion(keyId.toString(), 0), AppConfig().validatedSnapshot())
        writeAndVerify(encode(value, key), previous = null)
        return value
    }

    private fun encode(value: ConfigEnvelope, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val id = UUID.fromString(value.version.keyId)
        require(cipher.iv.size == IV_BYTES)
        val header = ByteBuffer.allocate(HEADER_BYTES).put(MAGIC).put(1)
            .putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
            .putLong(value.version.revision).put(cipher.iv).array()
        cipher.updateAAD(DOMAIN)
        cipher.updateAAD(header)
        val plain = configJson.encodeToString(ConfigEnvelope.serializer(), value).toByteArray(Charsets.UTF_8)
        return try {
            require(plain.size <= CONFIG_MAX_PAYLOAD_BYTES)
            header + cipher.doFinal(plain)
        } finally { plain.fill(0) }
    }

    private fun decode(bytes: ByteArray, keys: KeyStore): ConfigEnvelope {
        if (bytes.size !in HEADER_BYTES + TAG_BYTES + 1..MAX_FILE_BYTES ||
            !bytes.copyOf(MAGIC.size).contentEquals(MAGIC) || bytes[MAGIC.size] != 1.toByte()) {
            throw ConfigException(ConfigIssue.InvalidFile)
        }
        val reader = ByteBuffer.wrap(bytes).apply { position(MAGIC.size + 1) }
        val keyId = UUID(reader.long, reader.long)
        val revision = reader.long
        if (keyId.version() != 4 || keyId.variant() != 2 || revision < 0) throw ConfigException(ConfigIssue.InvalidFile)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(keys, keyId), GCMParameterSpec(128, bytes, reader.position(), IV_BYTES))
        cipher.updateAAD(DOMAIN)
        cipher.updateAAD(bytes, 0, HEADER_BYTES)
        val plain = try { cipher.doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES) }
        catch (_: AEADBadTagException) { throw ConfigException(ConfigIssue.InvalidFile) }
        return try {
            val decoded = configJson.decodeFromString(ConfigEnvelope.serializer(), plain.decodeToString(throwOnInvalidSequence = true))
            require(decoded.schemaVersion == 1 && decoded.version == ConfigVersion(keyId.toString(), revision))
            decoded.copy(config = decoded.config.validatedSnapshot())
        } catch (_: SerializationException) {
            throw ConfigException(ConfigIssue.InvalidFile)
        } catch (_: IllegalArgumentException) {
            throw ConfigException(ConfigIssue.InvalidFile)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw ConfigException(ConfigIssue.InvalidFile)
        } catch (_: seeyuer.sayin.data.PhraseLibraryOverflow) {
            throw ConfigException(ConfigIssue.InvalidFile)
        } finally { plain.fill(0) }
    }

    private fun writeAndVerify(expected: ByteArray, previous: ByteArray?) {
        try {
            val stream = file.startWrite()
            try {
                stream.write(expected)
                stream.fd.sync()
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
        } catch (_: IOException) {
            // AtomicFile can report an error after the file changed. The readback decides.
        }
        val actual = try { readBytes() } catch (_: Exception) { throw ConfigException(ConfigIssue.Readback) }
        if (actual != null && actual.contentEquals(expected)) return
        if (actual != null && previous != null && actual.contentEquals(previous)) throw ConfigException(ConfigIssue.Storage)
        throw ConfigException(ConfigIssue.Readback)
    }

    private fun readBytes(): ByteArray? = try {
        file.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_FILE_BYTES + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
                if (output.size() > MAX_FILE_BYTES) throw ConfigException(ConfigIssue.InvalidFile)
            }
            output.toByteArray()
        }
    } catch (error: FileNotFoundException) {
        if (file.baseFile.exists()) throw error
        null
    }

    private fun hasArtifact(): Boolean = listOf("", ".bak", ".new").any { File(file.baseFile.path + it).exists() }

    private fun openKeys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(keyId: UUID) = "$keyPrefix$keyId"
    private fun key(keys: KeyStore, keyId: UUID): SecretKey =
        (keys.getKey(alias(keyId), null) as? SecretKey) ?: throw ConfigException(ConfigIssue.MissingKey)
    private fun configurationAliases(keys: KeyStore) = keys.aliases().toList().filter { it.startsWith(keyPrefix) }

    private inline fun <T> storageOperation(block: () -> T): T = try { block() }
    catch (_: IOException) { throw ConfigException(ConfigIssue.Storage) }
    catch (_: GeneralSecurityException) { throw ConfigException(ConfigIssue.Storage) }
    catch (_: java.security.ProviderException) { throw ConfigException(ConfigIssue.Storage) }
    catch (_: SecurityException) { throw ConfigException(ConfigIssue.Storage) }

    companion object {
        private val MAGIC = "SAYINAPP".toByteArray(Charsets.US_ASCII)
        private val DOMAIN = "SayIn/local-configuration/v1".toByteArray(Charsets.US_ASCII)
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
        private const val HEADER_BYTES = 8 + 1 + 16 + 8 + IV_BYTES
        private const val MAX_FILE_BYTES = HEADER_BYTES + CONFIG_MAX_PAYLOAD_BYTES + TAG_BYTES
    }
}
