package org.siloserver.silo.common.iptv.store

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

/**
 * Encrypts single values of the big tables (stream addresses and headers,
 * which often carry a login). A Keystore call per row would make a playlist of
 * tens of thousands of entries take minutes, so rows use a random AES-256 key
 * of their own, kept in the database sealed by [IptvSecretBox].
 *
 * Output: `s1:` + base64 of a 12-byte IV, the ciphertext and its tag. [open]
 * returns text without that prefix as it is: rows stored before build 115.
 */
internal class IptvRowSeal(
    private val box: IptvSecretBox,
    private val loadKey: () -> ByteArray?,
    private val saveKey: (ByteArray) -> Unit,
) {
    private var key: SecretKeySpec? = null
    private val random = SecureRandom()
    private val cipher: Cipher by lazy { Cipher.getInstance("AES/GCM/NoPadding") }

    /**
     * Loads the row key, making one the first time. Call it outside a
     * transaction, so a key is never lost with a rollback. Throws when the
     * Keystore doesn't answer.
     */
    @Synchronized
    fun prepare() {
        if (key != null) return
        val stored = loadKey()?.let { sealed ->
            try {
                box.decrypt(sealed)
            } catch (_: GeneralSecurityException) {
                // The Keystore key is gone for good only when it answers but
                // the tag doesn't fit; anything else may work next time.
                if (canSeal()) null else throw IllegalStateException("the row key could not be opened")
            }
        }?.takeIf { it.size == KEY_BYTES }
        val bytes = stored ?: ByteArray(KEY_BYTES).also {
            random.nextBytes(it)
            saveKey(box.encrypt(it))
        }
        key = SecretKeySpec(bytes, "AES")
    }

    private fun canSeal(): Boolean = try {
        val probe = byteArrayOf(1, 2, 3)
        box.decrypt(box.encrypt(probe)).contentEquals(probe)
    } catch (_: Exception) {
        false
    }

    @Synchronized
    fun seal(text: String): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key) { "prepare() first" }, GCMParameterSpec(TAG_BITS, iv))
        return PREFIX + Base64.encode(iv + cipher.doFinal(text.toByteArray()))
    }

    /** The text of [stored], or null when it can't be read any more (the next refresh replaces it). */
    @Synchronized
    fun open(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        return try {
            prepare()
            val sealed = Base64.decode(stored.substring(PREFIX.length))
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val PREFIX = "s1:"
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
