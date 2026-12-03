package com.smartchanting.tab.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.smartchanting.tab.BuildConfig
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class KeystoreFaultException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

data class KeyInspectionResult(
    val alias: String,
    val publicKeyBase64: String,
    val derByteCount: Int,
    val isInsideSecureHardware: Boolean
)

/**
 * Manages the device EC P-256 signing key inside AndroidKeyStore.
 *
 * Rules enforced:
 * - Fixed alias ("sc_device_key") using secp256r1, PURPOSE_SIGN, DIGEST_SHA256.
 * - Never requests StrongBox (API 28+) or user authentication.
 * - Creates the key only when absent; never deletes or regenerates on error/logout/update.
 * - Surfaces Keystore faults explicitly instead of silently creating a replacement key.
 * - Encodes SPKI DER public key and SHA256withECDSA signatures via Base64 NO_WRAP.
 */
class DeviceKeyManager(
    private val alias: String = DEFAULT_ALIAS,
    private val logHardwareBackedOnceInDebug: Boolean = BuildConfig.DEBUG
) {
    private var loggedHardwareStatus = false

    fun ensureKeyPair(): KeyInspectionResult {
        return try {
            val keyStore = loadKeyStore()
            if (!keyStore.containsAlias(alias)) {
                generateEcKeyPair()
            }
            val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
                ?: throw KeystoreFaultException("Keystore entry '$alias' is missing or not a PrivateKeyEntry")

            val publicKey = entry.certificate?.publicKey
                ?: throw KeystoreFaultException("Keystore entry '$alias' has no public key certificate")

            val derBytes = publicKey.encoded
                ?: throw KeystoreFaultException("Keystore public key for '$alias' returned null encoded bytes")

            val publicKeyBase64 = encodePublicKeySpkiBase64(publicKey)
            val hardwareBacked = inspectHardwareBacked(entry.privateKey)

            if (logHardwareBackedOnceInDebug && !loggedHardwareStatus) {
                loggedHardwareStatus = true
                Log.i(TAG, "Key '$alias' insideSecureHardware=$hardwareBacked")
            }

            KeyInspectionResult(
                alias = alias,
                publicKeyBase64 = publicKeyBase64,
                derByteCount = derBytes.size,
                isInsideSecureHardware = hardwareBacked
            )
        } catch (e: KeystoreFaultException) {
            throw e
        } catch (t: Throwable) {
            throw KeystoreFaultException(
                "AndroidKeyStore operation failed for alias '$alias': ${t.message ?: t::class.java.simpleName}",
                t
            )
        }
    }

    fun getPublicKeyBase64(): String {
        return ensureKeyPair().publicKeyBase64
    }

    fun signNonce(nonce: String): String {
        require(nonce.isNotEmpty()) { "Nonce must not be empty" }
        return try {
            val keyStore = loadKeyStore()
            val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
                ?: throw KeystoreFaultException("Keystore entry '$alias' is missing or not a PrivateKeyEntry")

            val signature = Signature.getInstance(SIGNATURE_ALGORITHM).apply {
                initSign(entry.privateKey)
                update(nonce.toByteArray(Charsets.UTF_8))
            }
            val derSignature = signature.sign()
            Base64.encodeToString(derSignature, Base64.NO_WRAP)
        } catch (e: KeystoreFaultException) {
            throw e
        } catch (t: Throwable) {
            throw KeystoreFaultException(
                "Failed to sign nonce with alias '$alias': ${t.message ?: t::class.java.simpleName}",
                t
            )
        }
    }

    fun getPublicKeyForVerification(): PublicKey {
        val keyStore = loadKeyStore()
        val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
            ?: throw KeystoreFaultException("Keystore entry '$alias' is missing or not a PrivateKeyEntry")
        return entry.certificate?.publicKey
            ?: throw KeystoreFaultException("Keystore entry '$alias' has no public key certificate")
    }

    private fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE).apply {
            load(null)
        }
    }

    private fun generateEcKeyPair() {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE_NAME))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .build()

        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE
        )
        generator.initialize(spec)
        generator.generateKeyPair()
    }

    private fun inspectHardwareBacked(privateKey: PrivateKey): Boolean {
        val keyFactory = KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val keyInfo = keyFactory.getKeySpec(privateKey, KeyInfo::class.java)
        return keyInfo.isInsideSecureHardware
    }

    companion object {
        private const val TAG = "DeviceKeyManager"
        const val DEFAULT_ALIAS = "sc_device_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val CURVE_NAME = "secp256r1"
        const val SIGNATURE_ALGORITHM = "SHA256withECDSA"

        /**
         * Canonical public key encoding used for both /tab/challenge and /tab/login:
         * X.509 SubjectPublicKeyInfo DER encoded as standard Base64 with padding and NO_WRAP.
         */
        fun encodePublicKeySpkiBase64(publicKey: PublicKey): String {
            val encoded = publicKey.encoded
                ?: throw KeystoreFaultException("Public key encoded bytes are null")
            return Base64.encodeToString(encoded, Base64.NO_WRAP)
        }
    }
}