package io.github.tophtab.lspstore.data.webdav

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Protects local-only secrets (WebDAV app password, AI API key, translation
 * API keys) at rest using a hardware-backed Android KeyStore AES-GCM key.
 *
 * Losing the key (factory reset, backup restore, key invalidation) means the
 * user has to re-enter the affected secret: [decrypt] returns null and
 * [decryptSecret] fails closed to an empty string without crashing.
 */
interface CredentialStore {
    /** Encrypts [plaintext] into Base64 `IV || ciphertext`, or throws on key failure. */
    fun encrypt(plaintext: String): String

    /** Decrypts a stored value; null when the key or the payload is unusable. */
    fun decrypt(stored: String): String?

    /** Main-safe suspending wrapper around [encrypt]. */
    suspend fun encryptAsync(plaintext: String): String = withContext(Dispatchers.IO) { encrypt(plaintext) }

    /** Main-safe suspending wrapper around [decrypt]. */
    suspend fun decryptAsync(stored: String): String? = withContext(Dispatchers.IO) { decrypt(stored) }
}

typealias WebDavCredentialStore = CredentialStore

const val ENCRYPTED_SECRET_PREFIX = "enc:v1:"

fun isLegacyPlaintextSecret(stored: String?): Boolean = !stored.isNullOrBlank() && !stored.startsWith(ENCRYPTED_SECRET_PREFIX)

/**
 * Encrypts a non-blank [plaintext] secret with [ENCRYPTED_SECRET_PREFIX] so
 * readers can distinguish ciphertext from legacy plaintext during migration.
 */
fun CredentialStore.encryptSecret(plaintext: String): String {
    val trimmed = plaintext.trim()
    if (trimmed.isEmpty()) return ""
    return ENCRYPTED_SECRET_PREFIX + encrypt(trimmed)
}

/**
 * Decrypts a value written by [encryptSecret], returning legacy plaintext
 * intact for transparent migration and failing closed to `""` when ciphertext
 * cannot be decrypted (e.g. after keystore invalidation).
 */
fun CredentialStore.decryptSecret(stored: String?): String {
    val trimmed = stored.orEmpty().trim()
    if (trimmed.isEmpty()) return ""
    if (!trimmed.startsWith(ENCRYPTED_SECRET_PREFIX)) return trimmed
    val payload = trimmed.removePrefix(ENCRYPTED_SECRET_PREFIX)
    return runCatching { decrypt(payload) }.getOrNull()?.trim().orEmpty()
}

class AndroidWebDavCredentialStore(
    private val alias: String = ALIAS,
    private val loadSecretKey: () -> SecretKey = { loadOrCreateAndroidKey(alias) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CredentialStore {
    @Volatile
    private var cachedKey: SecretKey? = null

    override suspend fun encryptAsync(plaintext: String): String = withContext(ioDispatcher) { encrypt(plaintext) }

    override suspend fun decryptAsync(stored: String): String? = withContext(ioDispatcher) { decrypt(stored) }

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = secretKey()
        val ciphertext =
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key)
                cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            } catch (e: Exception) {
                invalidateCachedKey(key)
                throw e
            }
        val payload = cipher.iv + ciphertext
        return Base64.getEncoder().encodeToString(payload)
    }

    override fun decrypt(stored: String): String? {
        if (stored.isBlank()) return null
        return try {
            val payload = Base64.getDecoder().decode(stored)
            if (payload.size <= IV_BYTES) return null
            val iv = payload.copyOfRange(0, IV_BYTES)
            val ciphertext = payload.copyOfRange(IV_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = secretKey()
            val plaintext =
                try {
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        key,
                        GCMParameterSpec(TAG_BITS, iv),
                    )
                    cipher.doFinal(ciphertext)
                } catch (e: Exception) {
                    invalidateCachedKey(key)
                    throw e
                }
            String(plaintext, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun secretKey(): SecretKey = cachedKey ?: loadAndCacheSecretKey()

    @Synchronized
    private fun loadAndCacheSecretKey(): SecretKey = cachedKey ?: loadSecretKey().also { cachedKey = it }

    @Synchronized
    private fun invalidateCachedKey(failedKey: SecretKey) {
        if (cachedKey === failedKey) {
            cachedKey = null
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "lsp_store_webdav"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128

        fun loadOrCreateAndroidKey(alias: String): SecretKey {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            val existing =
                runCatching {
                    (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
                }.getOrNull()
            if (existing != null) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(
                KeyGenParameterSpec
                    .Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            return generator.generateKey()
        }
    }
}
