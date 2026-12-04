package seeyuer.sayin.config

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.CharBuffer
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

internal enum class PortableConfigIssue { FileType, Version, TooLarge, Password, Authentication, InvalidPayload }

internal class PortableConfigException(val issue: PortableConfigIssue) : Exception(issue.name)

@Serializable
internal data class PortableCore(val settings: CoreConfig, val accounts: List<AccountDescription>, val appLanguage: String)

@Serializable
internal data class AccountDescription(val id: String, val name: String, val scope: AuthScope) {
    override fun toString() = "AccountDescription(id=$id)"
}

@Serializable
internal data class ExportedCredential(val accountId: String, val secret: ServiceSecret)

@Serializable
internal data class PortableConfiguration(
    val schemaVersion: Int,
    val exportedAtEpochMs: Long,
    val coreSettings: PortableCore,
    val credentials: List<ExportedCredential>? = null,
    val lexicon: LexiconConfig? = null,
) {
    override fun toString() = "PortableConfiguration(schema=$schemaVersion)"

    fun validatedConfig(): AppConfig {
        require(schemaVersion == 1 && exportedAtEpochMs >= 0)
        require(coreSettings.appLanguage in setOf("", "zh-Hans", "en"))
        val secrets = credentials.orEmpty().associateBy(ExportedCredential::accountId)
        require(secrets.size == credentials.orEmpty().size)
        require(secrets.keys.all { id -> coreSettings.accounts.any { it.id == id } })
        return AppConfig(coreSettings.settings, coreSettings.accounts.map {
            ServiceAccount(it.id, it.name, it.scope, secrets[it.id]?.secret)
        }, lexicon ?: LexiconConfig()).validatedSnapshot()
    }

    companion object {
        fun from(config: AppConfig, language: String, includeSecrets: Boolean, includeLexicon: Boolean, exportedAt: Long) =
            PortableConfiguration(1, exportedAt, PortableCore(config.core,
                config.accounts.map { AccountDescription(it.id, it.name, it.scope) }, language),
                credentials = if (includeSecrets) config.accounts.mapNotNull { account ->
                    account.secret?.let { ExportedCredential(account.id, it) }
                } else null,
                lexicon = config.lexicon.takeIf { includeLexicon }?.let { it.copy(phrases = it.phrases.copy(revision = 0)) },
            )
    }
}

internal object PortableConfigCodec {
    const val MAX_FILE_BYTES = 4 * 1024 * 1024
    private const val HEADER_BYTES = 37
    private const val TAG_BYTES = 16
    private const val KEY_ITERATIONS = 600_000
    private val magic = "SAYINCFG".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    fun generatePassword(): String {
        val bytes = ByteArray(16).also(random::nextBytes)
        return try { Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) }
        finally { bytes.fill(0) }
    }

    fun normalizePassword(password: String): String? {
        if (password.length > 512) return null
        val value = Normalizer.normalize(password, Normalizer.Form.NFC)
        if (value.codePointCount(0, value.length) !in 12..128) return null
        if (!Charsets.UTF_8.newEncoder().canEncode(CharBuffer.wrap(value))) return null
        return value
    }

    fun readFile(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val scratch = ByteArray(8192)
        while (true) {
            val size = input.read(scratch, 0, minOf(scratch.size, MAX_FILE_BYTES + 1 - out.size()))
            if (size < 0) break
            out.write(scratch, 0, size)
            if (out.size() > MAX_FILE_BYTES) throw PortableConfigException(PortableConfigIssue.TooLarge)
        }
        val bytes = out.toByteArray()
        validateHeader(bytes)
        return bytes
    }

    fun encrypt(payload: PortableConfiguration, password: String): ByteArray {
        payload.validatedConfig()
        // Keep nullable fields of included groups explicit. Only the two whole optional groups can be absent.
        val bytes = try {
            payload.toJson().toString().encodeToByteArray(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw PortableConfigException(PortableConfigIssue.InvalidPayload)
        }
        val header = magic + byteArrayOf(1) + ByteArray(28).also(random::nextBytes)
        return try { encryptBody(bytes, password, header) } finally { bytes.fill(0) }
    }

    fun decrypt(bytes: ByteArray, password: String): PortableConfiguration {
        val plain = decryptBody(bytes, password)
        return try {
            val text = plain.decodeToString(throwOnInvalidSequence = true)
            require(boundedJsonDepth(text))
            val element = configJson.parseToJsonElement(text).jsonObject
            require(element["credentials"] !== JsonNull && element["lexicon"] !== JsonNull)
            val payload = configJson.decodeFromJsonElement(PortableConfiguration.serializer(), element)
            require(sameShape(element, payload.toJson()))
            payload.validatedConfig()
            payload
        } catch (_: SerializationException) { throw PortableConfigException(PortableConfigIssue.InvalidPayload) }
        catch (_: java.nio.charset.CharacterCodingException) { throw PortableConfigException(PortableConfigIssue.InvalidPayload) }
        catch (_: IllegalArgumentException) { throw PortableConfigException(PortableConfigIssue.InvalidPayload) }
        catch (_: seeyuer.sayin.data.PhraseLibraryOverflow) { throw PortableConfigException(PortableConfigIssue.InvalidPayload) }
        finally { plain.fill(0) }
    }

    private fun PortableConfiguration.toJson(): JsonObject {
        val element = configJson.encodeToJsonElement(PortableConfiguration.serializer(), this).jsonObject
        return JsonObject(element.filterValues { it !== JsonNull })
    }

    /** The generated serializers own the shape. JSON decoding also accepts quoted numbers,
     * so verify wire types and the presence of every field in the included groups. */
    private fun sameShape(wire: JsonElement, encoded: JsonElement): Boolean = when (encoded) {
        JsonNull -> wire === JsonNull
        is JsonObject -> wire is JsonObject && wire.keys == encoded.keys &&
            encoded.all { (key, value) -> key.isWellFormedUtf16() && sameShape(wire.getValue(key), value) }
        is JsonArray -> wire is JsonArray && wire.size == encoded.size &&
            encoded.indices.all { sameShape(wire[it], encoded[it]) }
        is JsonPrimitive -> wire is JsonPrimitive && wire !== JsonNull &&
            wire.isString == encoded.isString && (wire.booleanOrNull != null) == (encoded.booleanOrNull != null) &&
            (!wire.isString || wire.content.isWellFormedUtf16())
    }

    private fun String.isWellFormedUtf16(): Boolean =
        none(Char::isSurrogate) || Charsets.UTF_8.newEncoder().canEncode(CharBuffer.wrap(this))

    internal fun encryptBody(plain: ByteArray, password: String, header: ByteArray): ByteArray {
        require(header.size == HEADER_BYTES)
        if (plain.size > MAX_FILE_BYTES - HEADER_BYTES - TAG_BYTES) throw PortableConfigException(PortableConfigIssue.TooLarge)
        return header + cipher(Cipher.ENCRYPT_MODE, header, password).doFinal(plain)
    }

    internal fun decryptBody(bytes: ByteArray, password: String): ByteArray {
        validateHeader(bytes)
        return try {
            cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(0, HEADER_BYTES), password)
                .doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
        } catch (_: AEADBadTagException) { throw PortableConfigException(PortableConfigIssue.Authentication) }
    }

    internal fun validateHeader(bytes: ByteArray) {
        if (bytes.size > MAX_FILE_BYTES) throw PortableConfigException(PortableConfigIssue.TooLarge)
        if (bytes.size < HEADER_BYTES + TAG_BYTES + 1 || !bytes.copyOfRange(0, 8).contentEquals(magic)) {
            throw PortableConfigException(PortableConfigIssue.FileType)
        }
        if (bytes[8] != 1.toByte()) throw PortableConfigException(PortableConfigIssue.Version)
    }

    private fun cipher(mode: Int, header: ByteArray, password: String): Cipher {
        val chars = (normalizePassword(password) ?: throw PortableConfigException(PortableConfigIssue.Password)).toCharArray()
        val spec = PBEKeySpec(chars, header.copyOfRange(9, 25), KEY_ITERATIONS, 256)
        chars.fill('\u0000')
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, header, 25, 12))
                updateAAD(header)
            }
        } finally { key.fill(0) }
    }

    private fun boundedJsonDepth(text: String): Boolean {
        var depth = 0
        var insideString = false
        var escaped = false
        for (character in text) {
            if (insideString) {
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') insideString = false
            } else when (character) {
                '"' -> insideString = true
                '{', '[' -> if (++depth > 24) return false
                '}', ']' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !insideString
    }
}
