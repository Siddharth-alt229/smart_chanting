package com.smartchanting.tab.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiErrorAndRefreshTest {

    private lateinit var server: MockWebServer

    private val signer = object : DeviceSigner {
        override fun ensureAndGetPublicKeyBase64(): String = "A".repeat(122) + "=="
        override fun signNonce(nonce: String): String = "sig_$nonce"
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
    fun mapsAllLoginAnd5xxErrorCodesAsSpecified() {
        val badField = ApiErrorMapper.mapLoginFailure(
            400,
            """{"error":{"code":"VALIDATION_FAILED","message":"Validation failed","details":{"username":"invalid format"}}}"""
        )
        assertTrue(badField is ApiFailure.ValidationFailed)
        assertTrue(badField.userMessage.contains("username: invalid format"))

        val unauth = ApiErrorMapper.mapLoginFailure(
            401,
            """{"error":{"code":"UNAUTHENTICATED","message":"Bad creds"}}"""
        )
        assertTrue(unauth is ApiFailure.Unauthenticated)
        assertEquals("Invalid username or password", unauth.userMessage)

        val forbidden = ApiErrorMapper.mapLoginFailure(
            403,
            """{"error":{"code":"TAB_LOGIN_FORBIDDEN","message":"Not admin"}}"""
        )
        assertTrue(forbidden is ApiFailure.Forbidden)
        assertEquals("Only admins of this tablet can log in", forbidden.userMessage)

        val concurrent = ApiErrorMapper.mapLoginFailure(
            409,
            """{"error":{"code":"VALIDATION_FAILED","message":"Concurrent login"}}"""
        )
        assertTrue(concurrent is ApiFailure.ConcurrentLogin)

        val rateLimit = ApiErrorMapper.mapLoginFailure(
            429,
            """{"error":{"code":"RATE_LIMITED","message":"Rate limited","details":{"retry_after_seconds":15}}}"""
        )
        assertTrue(rateLimit is ApiFailure.RateLimited)
        assertEquals(15, (rateLimit as ApiFailure.RateLimited).retryAfterSeconds)

        val serverFault = ApiErrorMapper.mapLoginFailure(
            503,
            """{"error":{"code":"DB_DOWN","message":"Unavailable"}}"""
        )
        assertTrue(serverFault is ApiFailure.ServerUnavailable)
        assertEquals("Server unavailable", serverFault.userMessage)
    }

    @Test
    fun authenticated401RefreshesOnceAndRetriesOnce() = runBlocking {
        val storage = InMemorySessionStorage().apply {
            writeSession(
                refreshToken = "ref_1",
                user = UserProfile(id = "usr_1", username = "asha.rao"),
                device = DeviceSummary(id = "dev_1", deviceName = "Tab", role = "root_admin", membershipVersion = 1)
            )
        }
        val repo = AuthRepository(
            apiClient = ApiClient(baseUrl = server.url("/api/v1").toString()),
            deviceSigner = signer,
            sessionStore = storage,
            tokenCipher = testCipher
        )
        repo.restoreCachedSession()

        // First call to /devices/dev_1 with stale token -> 401
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"TOKEN_EXPIRED","message":"Expired"}}"""))
        // Single /auth/refresh -> 200 with rotated token and fresh access token
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"access_token":"acc_new","refresh_token":"ref_2","expires_in":900}"""))
        // Retry /devices/dev_1 with fresh token -> 200
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"dev_1","device_name":"Tab","role":"admin","membership_version":3}"""))

        val res = repo.fetchLatestDeviceDetails("dev_1")
        assertTrue(res.isSuccess)
        assertEquals(3, res.getOrThrow().membershipVersion)
        assertEquals("ref_2", storage.record?.refreshTokenCiphertextBase64)

        val firstDeviceReq = server.takeRequest()
        assertEquals("/api/v1/devices/dev_1", firstDeviceReq.path)
        val refreshReq = server.takeRequest()
        assertEquals("/api/v1/auth/refresh", refreshReq.path)
        val retryDeviceReq = server.takeRequest()
        assertEquals("/api/v1/devices/dev_1", retryDeviceReq.path)
        assertEquals("Bearer acc_new", retryDeviceReq.getHeader("Authorization"))
    }

    @Test
    fun refresh410DeviceDeletedClearsSessionAndCachedDeviceData() = runBlocking {
        val storage = InMemorySessionStorage().apply {
            writeSession(
                refreshToken = "ref_1",
                user = UserProfile(id = "usr_1", username = "asha.rao"),
                device = DeviceSummary(id = "dev_1", deviceName = "Tab", role = "root_admin", membershipVersion = 1)
            )
        }
        val repo = AuthRepository(
            apiClient = ApiClient(baseUrl = server.url("/api/v1").toString()),
            deviceSigner = signer,
            sessionStore = storage,
            tokenCipher = testCipher
        )
        repo.restoreCachedSession()

        server.enqueue(MockResponse().setResponseCode(410).setBody("""{"error":{"code":"DEVICE_DELETED","message":"Removed"}}"""))

        val outcome = repo.refreshAccessToken(force = true)
        assertEquals(RefreshOutcome.DeviceDeleted, outcome)
        assertNull(storage.record)
        assertFalse(repo.hasStoredRefreshToken())
        assertTrue(storage.clearedCount >= 1)
    }

    @Test
    fun roleValidationAllowsOnlyAdminOrRootAdmin() {
        assertTrue(isAllowedTabRole("admin"))
        assertTrue(isAllowedTabRole("root_admin"))
        assertFalse(isAllowedTabRole("regular"))
        assertFalse(isAllowedTabRole("member"))
        assertFalse(isAllowedTabRole("ADMIN"))
        assertFalse(isAllowedTabRole(""))
        assertFalse(isAllowedTabRole(null))
    }
}