package com.smartchanting.tab.crypto

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.Signature

@RunWith(AndroidJUnit4::class)
class DeviceKeyManagerInstrumentedTest {

    private val testAlias = "sc_device_key_test_p256"

    @After
    fun cleanupTestAlias() {
        runCatching {
            val ks = KeyStore.getInstance(DeviceKeyManager.ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(testAlias)) {
                ks.deleteEntry(testAlias)
            }
        }
    }

    @Test
    fun keyGenerationEncodingPersistenceAndSigningVerifies() {
        val managerFirst = DeviceKeyManager(alias = testAlias, logHardwareBackedOnceInDebug = false)
        val first = managerFirst.ensureKeyPair()

        assertEquals(91, first.derByteCount)
        assertEquals(124, first.publicKeyBase64.length)
        assertTrue(
            "Expected canonical 124-char Base64 P-256 SPKI ending in ==, got: ${first.publicKeyBase64}",
            first.publicKeyBase64.matches(Regex("^[A-Za-z0-9+/]{122}==$"))
        )

        // Simulate app/instance restart by creating a new DeviceKeyManager against KeyStore
        val managerAfterRestart = DeviceKeyManager(alias = testAlias, logHardwareBackedOnceInDebug = false)
        val afterRestart = managerAfterRestart.ensureKeyPair()

        assertEquals(first.derByteCount, afterRestart.derByteCount)
        assertEquals(first.publicKeyBase64, afterRestart.publicKeyBase64)

        val nonceHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val signatureBase64 = managerAfterRestart.signNonce(nonceHex)

        assertFalse("Signature must not contain whitespace", signatureBase64.any { it.isWhitespace() })
        val signatureBytes = Base64.decode(signatureBase64, Base64.NO_WRAP)

        val verifier = Signature.getInstance(DeviceKeyManager.SIGNATURE_ALGORITHM).apply {
            initVerify(managerAfterRestart.getPublicKeyForVerification())
            update(nonceHex.toByteArray(Charsets.UTF_8))
        }
        assertTrue("Signature must verify against public key and UTF-8 nonce", verifier.verify(signatureBytes))

        val wrongNonceVerifier = Signature.getInstance(DeviceKeyManager.SIGNATURE_ALGORITHM).apply {
            initVerify(managerAfterRestart.getPublicKeyForVerification())
            update((nonceHex + "ff").toByteArray(Charsets.UTF_8))
        }
        assertFalse("Signature must not verify against different nonce", wrongNonceVerifier.verify(signatureBytes))
    }
}