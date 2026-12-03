package com.smartchanting.tab.data

import com.smartchanting.tab.crypto.EncryptedPayload
import com.smartchanting.tab.crypto.RefreshTokenCipher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemorySessionStorage : SessionStorage {
    var record: PersistedSessionRecord? = null
    var clearedCount: Int = 0

    override fun readSession(): PersistedSessionRecord? = record

    override fun readEncryptedRefreshToken(): EncryptedPayload? {
        val r = record ?: return null
        return EncryptedPayload(
            iv = r.refreshTokenIvBase64.toByteArray(Charsets.UTF_8),
            ciphertext = r.refreshTokenCiphertextBase64.toByteArray(Charsets.UTF_8)
        )
    }

    override fun writeSession(refreshToken: String, user: UserProfile, device: DeviceSummary) {
        record = PersistedSessionRecord(
            refreshTokenIvBase64 = "iv",
            refreshTokenCiphertextBase64 = refreshToken,
            user = user,
            deviceId = device.id,
            deviceName = device.deviceName,
            role = device.role,
            membershipVersion = device.membershipVersion
        )
    }

    override fun updateDeviceAndUser(
        user: UserProfile?,
        deviceName: String?,
        role: String?,
        membershipVersion: Int?,
        deviceId: String?
    ) {
        val r = record ?: return
        record = r.copy(
            user = user ?: r.user,
            deviceId = deviceId ?: r.deviceId,
            deviceName = deviceName ?: r.deviceName,
            role = role ?: r.role,
            membershipVersion = membershipVersion ?: r.membershipVersion
        )
    }

    override fun updateRotatedRefreshToken(newRefreshToken: String) {
        val r = record ?: return
        record = r.copy(refreshTokenCiphertextBase64 = newRefreshToken)
    }

    override fun clearSessionAndDeviceCache() {
        clearedCount += 1
        record = null
    }
}

private val testCipher = object : RefreshTokenCipher {
    override fun encrypt(plainText: String): EncryptedPayload =
        EncryptedPayload(byteArrayOf(1), plainText.toByteArray(Charsets.UTF_8))

    override fun decrypt(payload: EncryptedPayload): String =
        String(payload.ciphertext, Charsets.UTF_8)
}

class AuthRepositoryLoginTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

    private val fakePublicKey = "A".repeat(122) + "=="

    private val fakeSigner = object : DeviceSigner {
        val signedNonces = mutableListOf<String>()
        override fun ensureAndGetPublicKeyBase64(): String = fakePublicKey
        override fun signNonce(nonce: String): String {
            signedNonces += nonce
            return "SIG_$nonce"
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginChallengeSignMeAndDeviceSucceedsAndNormalizesInputs() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"nonce":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef","expires_at":"2026-12-03T10:02:00Z"}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "acc_123",
                  "refresh_token": "ref_123",
                  "expires_in": 900,
                  "device": { "id": "dev_1", "device_name": "Server Returned Name", "role": "root_admin", "membership_version": 2 }
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"usr_1","first_name":"Asha","last_name":"Rao","username":"asha.rao","email":"asha@example.com"}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"dev_1","device_name":"Server Returned Name","role":"root_admin","membership_version":2}"""
            )
        )

        val storage = InMemorySessionStorage()
        val repo = AuthRepository(
            apiClient = ApiClient(baseUrl = server.url("/api/v1").toString()),
            deviceSigner = fakeSigner,
            sessionStore = storage,
            tokenCipher = testCipher
        )

        val result = repo.login(
            rawUsername = "  Asha.Rao  ",
            rawPassword = "  KeepLeadingAndTrailingSpaces!  ",
            rawDeviceName = "   "
        )

        assertTrue(result.isSuccess)
        val session = result.getOrThrow()
        assertEquals("Server Returned Name", session.deviceName)
        assertEquals("root_admin", session.role)
        assertEquals("ref_123", storage.record?.refreshTokenCiphertextBase64)

        val challengeReq = server.takeRequest()
        assertEquals("/api/v1/tab/challenge", challengeReq.path)
        val challengeBody = json.decodeFromString<ChallengeRequest>(challengeReq.body.readUtf8())
        assertEquals(fakePublicKey, challengeBody.publicKey)

        val loginReq = server.takeRequest()
        assertEquals("/api/v1/tab/login", loginReq.path)
        val loginBody = json.decodeFromString<TabLoginRequest>(loginReq.body.readUtf8())
        assertEquals("asha.rao", loginBody.username)
        assertEquals("  KeepLeadingAndTrailingSpaces!  ", loginBody.password)
        assertEquals(AuthRepository.DEFAULT_DEVICE_NAME, loginBody.deviceName)

        server.takeRequest() // /me
        server.takeRequest() // /devices/dev_1
    }

    @Test
    fun badSignatureRetriesOnceWithFreshNonceThenSucceeds() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"nonce":"nonce_1","expires_at":"2026-12-03T10:02:00Z"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"BAD_SIGNATURE","message":"Invalid signature"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"nonce":"nonce_2","expires_at":"2026-12-03T10:02:00Z"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"acc_2","refresh_token":"ref_2","expires_in":900,"device":{"id":"dev_1","device_name":"Tab","role":"admin","membership_version":1}}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"usr_1","username":"asha.rao"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"dev_1","device_name":"Tab","role":"admin","membership_version":1}"""))

        val repo = AuthRepository(
            apiClient = ApiClient(baseUrl = server.url("/api/v1").toString()),
            deviceSigner = fakeSigner,
            sessionStore = InMemorySessionStorage(),
            tokenCipher = testCipher
        )

        val result = repo.login("asha.rao", "secret", "Tab")
        assertTrue(result.isSuccess)
        assertEquals(listOf("nonce_1", "nonce_2"), fakeSigner.signedNonces)
    }

    @Test
    fun singleFlightRefreshAndLogoutClearsLocalState() = runBlocking {
        val storage = InMemorySessionStorage().apply {
            writeSession(
                refreshToken = "ref_initial",
                user = UserProfile(id = "usr_1", username = "asha.rao"),
                device = DeviceSummary(id = "dev_1", deviceName = "Tab", role = "root_admin", membershipVersion = 1)
            )
        }
        val repo = AuthRepository(
            apiClient = ApiClient(baseUrl = server.url("/api/v1").toString()),
            deviceSigner = fakeSigner,
            sessionStore = storage,
            tokenCipher = testCipher
        )
        repo.restoreCachedSession()

        // Single /auth/refresh response shared across two concurrent refreshes
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"acc_fresh","refresh_token":"ref_rotated","expires_in":900}"""
            )
        )

        val d1 = async { repo.refreshAccessToken(force = true) }
        val d2 = async { repo.refreshAccessToken(force = true) }
        val r1 = d1.await()
        val r2 = d2.await()

        assertTrue(r1 is RefreshOutcome.Refreshed)
        assertTrue(r2 is RefreshOutcome.Refreshed)
        assertEquals("ref_rotated", storage.record?.refreshTokenCiphertextBase64)

        val refreshReq = server.takeRequest()
        assertEquals("/api/v1/auth/refresh", refreshReq.path)
        assertFalse(server.requestCount > 1)

        // Logout with 200 clears session
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"logged_out":true}"""))
        val logoutOutcome = repo.logout()
        assertEquals(LogoutOutcome.LoggedOut, logoutOutcome)
        assertEquals(null, storage.record)
        val logoutReq = server.takeRequest()
        assertEquals("/api/v1/tab/logout", logoutReq.path)
        assertEquals("Bearer acc_fresh", logoutReq.getHeader("Authorization"))
    }
}