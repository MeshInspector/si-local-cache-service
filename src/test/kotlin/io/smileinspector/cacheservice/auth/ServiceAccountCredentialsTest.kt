package io.smileinspector.cacheservice.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.smileinspector.cacheservice.config.LcsMode
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.http.HttpClientProvider
import io.smileinspector.cacheservice.logging.WebLogService
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.UserSettingsRepository
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.getAccessToken
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServiceAccountCredentialsTest {

    @BeforeTest
    fun setup() {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        ServiceTokenProvider.resetForTest()
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.test")
    }

    @AfterTest
    fun tearDown() {
        ServiceMode.current = LcsMode.LOCAL
        HttpClientProvider.resetClient()
        ServiceTokenProvider.resetForTest()
    }

    private fun cloud(refreshStatus: HttpStatusCode = HttpStatusCode.OK) {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/tokens/issue" -> respond(
                    """{"token":"pt-SERVICE","serviceUserUid":"svc-1","expireAt":${System.currentTimeMillis() + 7_200_000L}}""",
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                "/v1/auth/refresh" -> if (refreshStatus == HttpStatusCode.OK) respond(
                    """{"accessToken":"refreshed-access","expiresIn":3600}""",
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                ) else respond("refresh failed", status = refreshStatus)
                else -> respond("not found", status = HttpStatusCode.NotFound)
            }
        }
        HttpClientProvider.useClient(HttpClient(engine) { install(ContentNegotiation) { json(HttpClientProvider.json) } })
    }

    private suspend fun ownedCase(caseId: String, owner: String?): CaseRecord {
        CasesRepository.upsert(CaseRecord(caseId, "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = owner))
        return CasesRepository.findByCode(caseId)!!
    }

    @Test
    fun networkGlobalSlotIsTheServiceAccountEvenWhenAUserTokenIsStored() = runBlocking {
        cloud()
        ServiceMode.current = LcsMode.NETWORK
        UserSettingsRepository.set("accessToken", "stale-user-access")
        UserSettingsRepository.set("refreshToken", "stale-user-refresh")
        UserSettingsRepository.set("expiresAtMs", (System.currentTimeMillis() + 600_000).toString())

        assertFalse(GlobalSyncCredentials.isAvailable(), "without an API key network mode has no shared credentials")

        ServiceTokenProvider.configure("key-ANY")

        assertTrue(GlobalSyncCredentials.isAvailable())
        assertEquals("pt-SERVICE", GlobalSyncCredentials.accessToken())
    }

    @Test
    fun networkTokenFromSignInGoesToTheUserRowOnly() = runBlocking {
        ServiceMode.current = LcsMode.NETWORK
        val jwt = JwtTestFactory.signedAccessToken(userUid = "doctor-A")

        AccessTokenProvider.setInitialTokens(jwt, "refresh-A", 3_600_000)

        assertEquals(jwt, UserTokensRepository.get("doctor-A")?.accessToken)
        assertNull(UserSettingsRepository.getAccessToken(), "the shared slot belongs to the service account in network mode")
    }

    @Test
    fun networkCaseSyncsUnderItsOwnerWhileTheOwnerTokenWorks() = runBlocking {
        cloud()
        ServiceMode.current = LcsMode.NETWORK
        ServiceTokenProvider.configure("key-ANY")
        UserTokensRepository.upsert("doctor-A", AuthTokenDto("doctor-A-access", "r", System.currentTimeMillis() + 600_000))

        val creds = SyncCredentialsProvider.forCase(ownedCase("caseA", "doctor-A"))

        assertEquals("doctor-A", creds?.label)
        assertEquals("doctor-A-access", creds?.accessToken())
    }

    @Test
    fun networkCaseOfOwnerRejectedByAuthApiMovesToServiceAccountAndForgetsTheOwnerTokens() = runBlocking {
        cloud(refreshStatus = HttpStatusCode.BadRequest)
        ServiceMode.current = LcsMode.NETWORK
        ServiceTokenProvider.configure("key-ANY")
        UserTokensRepository.upsert("doctor-gone", AuthTokenDto("old", "revoked", System.currentTimeMillis() - 1))

        val creds = SyncCredentialsProvider.forCase(ownedCase("caseGone", "doctor-gone"))

        assertEquals("global", creds?.label)
        assertEquals("pt-SERVICE", creds?.accessToken())
        assertNull(UserTokensRepository.get("doctor-gone"), "a definitively rejected owner token must be removed")
    }

    @Test
    fun networkCaseOfOwnerWithAuthApiOutageUsesServiceAccountButKeepsOwnerTokens() = runBlocking {
        cloud(refreshStatus = HttpStatusCode.ServiceUnavailable)
        ServiceMode.current = LcsMode.NETWORK
        ServiceTokenProvider.configure("key-ANY")
        UserTokensRepository.upsert("doctor-B", AuthTokenDto("old", "still-valid", System.currentTimeMillis() - 1))

        val creds = SyncCredentialsProvider.forCase(ownedCase("caseB", "doctor-B"))

        assertEquals("global", creds?.label)
        assertNotNull(UserTokensRepository.get("doctor-B"), "a temporary outage must not cost the doctor their stored tokens")
        Unit
    }

    @Test
    fun networkCaseWithoutOwnerOrKeyHasNoCredentials() = runBlocking {
        ServiceMode.current = LcsMode.NETWORK

        assertNull(SyncCredentialsProvider.forCase(ownedCase("orphan", null)))
        assertFalse(SyncCredentialsProvider.anyAvailable())
    }

    @Test
    fun localWithKeyWorksBeforeFirstSignIn() = runBlocking {
        cloud()
        ServiceTokenProvider.configure("key-ANY")

        assertTrue(GlobalSyncCredentials.isAvailable())
        assertEquals("pt-SERVICE", GlobalSyncCredentials.accessToken())
    }

    @Test
    fun localWithKeyPrefersTheSignedInUser() = runBlocking {
        cloud()
        ServiceTokenProvider.configure("key-ANY")
        AccessTokenProvider.setInitialTokens("user-access", "user-refresh", 600_000)

        assertEquals("user-access", GlobalSyncCredentials.accessToken())
    }

    @Test
    fun networkWebLogShipsUnderTheServiceToken() = runBlocking {
        cloud()
        ServiceMode.current = LcsMode.NETWORK
        ServiceTokenProvider.configure("key-ANY")

        assertEquals("pt-SERVICE", WebLogService.accessToken())
    }

    @Test
    fun networkWebLogWithoutKeyHasNoToken() = runBlocking {
        ServiceMode.current = LcsMode.NETWORK

        assertNull(WebLogService.accessToken())
    }

    @Test
    fun localWebLogPrefersTheSignedInUser() = runBlocking {
        cloud()
        ServiceTokenProvider.configure("key-ANY")
        AccessTokenProvider.setInitialTokens("user-access", "user-refresh", 600_000)

        assertEquals("user-access", WebLogService.accessToken())
    }

    @Test
    fun localWithKeyFallsBackToServiceAccountWhenUserTokenIsDead() = runBlocking {
        cloud(refreshStatus = HttpStatusCode.BadRequest)
        ServiceTokenProvider.configure("key-ANY")
        AccessTokenProvider.setInitialTokens("user-access", "user-refresh", -1)

        assertEquals("pt-SERVICE", GlobalSyncCredentials.accessToken())
    }
}
