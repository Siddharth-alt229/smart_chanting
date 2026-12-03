package com.smartchanting.tab.data

import android.content.Context
import android.util.Base64
import com.smartchanting.tab.crypto.EncryptedPayload
import com.smartchanting.tab.crypto.RefreshTokenCipher
import com.smartchanting.tab.crypto.TokenCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PersistedSessionRecord(
    val refreshTokenIvBase64: String,
    val refreshTokenCiphertextBase64: String,
    val user: UserProfile,
    val deviceId: String,
    val deviceName: String,
    val role: String,
    val membershipVersion: Int
)

interface SessionStorage {
    fun readSession(): PersistedSessionRecord?
    fun readEncryptedRefreshToken(): EncryptedPayload?
    fun writeSession(
        refreshToken: String,
        user: UserProfile,
        device: DeviceSummary
    )
    fun updateDeviceAndUser(
        user: UserProfile? = null,
        deviceName: String? = null,
        role: String? = null,
        membershipVersion: Int? = null,
        deviceId: String? = null
    )
    fun updateRotatedRefreshToken(newRefreshToken: String)
    fun clearSessionAndDeviceCache()
}

class SessionStore(
    context: Context,
    private val cipher: RefreshTokenCipher = TokenCipher()
) : SessionStorage {

    private val storageFile: File = File(
        context.applicationContext.filesDir,
        "smart_chanting_session_v1.json"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    override fun readSession(): PersistedSessionRecord? = synchronized(lock) {
        if (!storageFile.exists()) return null
        return runCatching {
            val raw = storageFile.readText(Charsets.UTF_8)
            json.decodeFromString<PersistedSessionRecord>(raw)
        }.getOrNull()
    }

    override fun readEncryptedRefreshToken(): EncryptedPayload? = synchronized(lock) {
        val record = readSession() ?: return null
        return runCatching {
            EncryptedPayload(
                iv = Base64.decode(record.refreshTokenIvBase64, Base64.NO_WRAP),
                ciphertext = Base64.decode(record.refreshTokenCiphertextBase64, Base64.NO_WRAP)
            )
        }.getOrNull()
    }

    override fun writeSession(
        refreshToken: String,
        user: UserProfile,
        device: DeviceSummary
    ) = synchronized(lock) {
        val encrypted = cipher.encrypt(refreshToken)
        val record = PersistedSessionRecord(
            refreshTokenIvBase64 = Base64.encodeToString(encrypted.iv, Base64.NO_WRAP),
            refreshTokenCiphertextBase64 = Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP),
            user = user,
            deviceId = device.id,
            deviceName = device.deviceName,
            role = device.role,
            membershipVersion = device.membershipVersion
        )
        writeAtomic(record)
    }

    override fun updateDeviceAndUser(
        user: UserProfile?,
        deviceName: String?,
        role: String?,
        membershipVersion: Int?,
        deviceId: String?
    ) = synchronized(lock) {
        val existing = readSession() ?: return
        val updated = existing.copy(
            user = user ?: existing.user,
            deviceId = deviceId ?: existing.deviceId,
            deviceName = deviceName ?: existing.deviceName,
            role = role ?: existing.role,
            membershipVersion = membershipVersion ?: existing.membershipVersion
        )
        writeAtomic(updated)
    }

    override fun updateRotatedRefreshToken(newRefreshToken: String) = synchronized(lock) {
        val existing = readSession() ?: return
        val encrypted = cipher.encrypt(newRefreshToken)
        val updated = existing.copy(
            refreshTokenIvBase64 = Base64.encodeToString(encrypted.iv, Base64.NO_WRAP),
            refreshTokenCiphertextBase64 = Base64.encodeToString(encrypted.ciphertext, Base64.NO_WRAP)
        )
        writeAtomic(updated)
    }

    override fun clearSessionAndDeviceCache() = synchronized(lock) {
        if (storageFile.exists()) {
            storageFile.delete()
        }
    }

    private fun writeAtomic(record: PersistedSessionRecord) {
        storageFile.parentFile?.mkdirs()
        val tempFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        val encoded = json.encodeToString(record)
        tempFile.writeText(encoded, Charsets.UTF_8)
        if (!tempFile.renameTo(storageFile)) {
            storageFile.writeText(encoded, Charsets.UTF_8)
            tempFile.delete()
        }
    }
}