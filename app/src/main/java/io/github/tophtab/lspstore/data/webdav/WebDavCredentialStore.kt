package io.github.tophtab.lspstore.data.webdav

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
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
) : CredentialStore {
    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + ciphertext
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    override fun decrypt(stored: String): String? {
        if (stored.isBlank()) return null
        return try {
            val payload = Base64.decode(stored, Base64.NO_WRAP)
            if (payload.size <= IV_BYTES) return null
            val iv = payload.copyOfRange(0, IV_BYTES)
            val ciphertext = payload.copyOfRange(IV_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, iv),
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun secretKey(): SecretKey {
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

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "lsp_store_webdav"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
