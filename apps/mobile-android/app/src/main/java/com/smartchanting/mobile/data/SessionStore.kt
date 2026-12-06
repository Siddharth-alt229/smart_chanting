
package com.smartchanting.mobile.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SessionStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("mobile_session", Context.MODE_PRIVATE)

    fun saveRefreshToken(token: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())

        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))

        prefs.edit()
            .putString("refresh_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("refresh_data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    fun readRefreshToken(): String? {
        val ivString = prefs.getString("refresh_iv", null) ?: return null
        val dataString = prefs.getString("refresh_data", null) ?: return null

        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(
                    GCM_TAG_BITS,
                    Base64.decode(ivString, Base64.NO_WRAP)
                )
            )

            val plain = cipher.doFinal(
                Base64.decode(dataString, Base64.NO_WRAP)
            )

            String(plain, Charsets.UTF_8)
        }.getOrNull()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
        }

        val existing = keyStore.getEntry(KEY_ALIAS, null)
                as? KeyStore.SecretKeyEntry

        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                        KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .setUserAuthenticationRequired(false)
                .build()
        )

        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "smart_chanting_mobile_refresh"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
