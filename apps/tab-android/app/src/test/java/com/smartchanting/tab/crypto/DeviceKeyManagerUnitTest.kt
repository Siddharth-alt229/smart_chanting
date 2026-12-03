package com.smartchanting.tab.crypto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKeyManagerUnitTest {

    @Test
    fun canonicalBase64PatternMatchesExpectedP256SpkiFormat() {
        val pattern = Regex("^[A-Za-z0-9+/]{122}==$")
        val sampleValid = "A".repeat(122) + "=="
        val sampleWithNewline = "A".repeat(122) + "==\n"
        val sampleUrlSafe = "-".repeat(122) + "=="
        val sampleWrongPadding = "A".repeat(123) + "="

        assertTrue(sampleValid.matches(pattern))
        assertFalse(sampleWithNewline.matches(pattern))
        assertFalse(sampleUrlSafe.matches(pattern))
        assertFalse(sampleWrongPadding.matches(pattern))
    }

    @Test
    fun defaultAliasMatchesSpecification() {
        assertTrue(DeviceKeyManager.DEFAULT_ALIAS == "sc_device_key")
        assertTrue(DeviceKeyManager.CURVE_NAME == "secp256r1")
        assertTrue(DeviceKeyManager.SIGNATURE_ALGORITHM == "SHA256withECDSA")
    }
}