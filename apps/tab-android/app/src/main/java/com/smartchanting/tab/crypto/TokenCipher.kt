package com.smartchanting.tab.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EncryptedPayload(
    val iv: ByteArray,
    val ciphertext: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedPayload) return false
        return iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)
    }

    override fun hashCode(): Int {
        return 31 * iv.contentHashCode() + ciphertext.contentHashCode()
    }
}

interface RefreshTokenCipher {
    fun encrypt(plainText: String): EncryptedPayload
    fun decrypt(payload: EncryptedPayload): String
}

class TokenCipher(
    private val keyAlias: String = DEFAULT_REFRESH_KEY_ALIAS
) : RefreshTokenCipher {

    override fun encrypt(plainText: String): EncryptedPayload {
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv ?: throw KeystoreFaultException("GCM cipher produced null IV")
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            EncryptedPayload(iv = iv, ciphertext = encrypted)
        } catch (k: KeystoreFaultException) {
            throw k
        } catch (t: Throwable) {
            throw KeystoreFaultException(
                "Failed to encrypt refresh token with alias '$keyAlias': ${t.message ?: t::class.java.simpleName}",
                t
            )
        }
    }

    override fun decrypt(payload: EncryptedPayload): String {
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, payload.iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val plainBytes = cipher.doFinal(payload.ciphertext)
            String(plainBytes, Charsets.UTF_8)
        } catch (k: KeystoreFaultException) {
            throw k
        } catch (t: Throwable) {
            throw KeystoreFaultException(
                "Failed to decrypt refresh token with alias '$keyAlias': ${t.message ?: t::class.java.simpleName}",
                t
            )
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(DeviceKeyManager.ANDROID_KEYSTORE).apply {
            load(null)
        }
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            DeviceKeyManager.ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(AES_KEY_SIZE_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(false)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        const val DEFAULT_REFRESH_KEY_ALIAS = "sc_refresh_token_aes_key"
        private const val AES_KEY_SIZE_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}