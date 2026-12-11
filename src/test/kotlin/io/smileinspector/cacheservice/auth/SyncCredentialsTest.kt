package io.smileinspector.cacheservice.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.http.HttpClientProvider
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncCredentialsTest {

    @AfterTest
    fun tearDown() {
        HttpClientProvider.resetClient()
    }

    @Test
    fun userCredentialsReturnStoredTokenWhileFresh() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        UserTokensRepository.upsert("user-fresh", AuthTokenDto("fresh-access", "r", System.currentTimeMillis() + 600_000))

        assertEquals("fresh-access", UserSyncCredentials("user-fresh").accessToken())
    }

    @Test
    fun userCredentialsRefreshExpiredTokenAndPersistNewOne() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        UserTokensRepository.upsert("user-stale", AuthTokenDto("old-access", "old-refresh", System.currentTimeMillis() - 1))

        val engine = MockEngine { _ ->
            respond(
                """{"accessToken":"new-access","expiresIn":3600}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        HttpClientProvider.useClient(HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.test")

        assertEquals("new-access", UserSyncCredentials("user-stale").accessToken())
        val stored = UserTokensRepository.get("user-stale")
        assertEquals("new-access", stored?.accessToken)
        assertEquals("old-refresh", stored?.refreshToken)
    }

    @Test
    fun providerPrefersCaseOwnerThenFallsBackToGlobal() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        UserTokensRepository.upsert("owner-1", AuthTokenDto("a", "r", System.currentTimeMillis() + 600_000))
        CasesRepository.upsert(CaseRecord("ownedCase", "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "owner-1"))
        CasesRepository.upsert(CaseRecord("orphanCase", "n", null, CaseSyncStatus.NOTSYNC))

        val owned = CasesRepository.findByCode("ownedCase")!!
        val orphan = CasesRepository.findByCode("orphanCase")!!

        assertEquals("owner-1", SyncCredentialsProvider.forCase(owned)?.label)
        assertNull(SyncCredentialsProvider.forCase(orphan))

        AccessTokenProvider.setInitialTokens("global-access", "global-refresh", 600_000)
        assertEquals("global", SyncCredentialsProvider.forCase(orphan)?.label)
        assertTrue(SyncCredentialsProvider.anyAvailable())
    }

    @Test
    fun userCredentialsKeepDeadRowOnRefreshFailureAndDoNotFallBackToGlobal() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        UserTokensRepository.upsert("user-dead", AuthTokenDto("old-access", "revoked-refresh", System.currentTimeMillis() - 1))
        CasesRepository.upsert(CaseRecord("deadOwnerCase", "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "user-dead"))

        val engine = MockEngine { _ ->
            respond("invalid_grant", status = io.ktor.http.HttpStatusCode.BadRequest)
        }
        HttpClientProvider.useClient(HttpClient(engine))
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.test")

        assertFailsWith<Exception> { UserSyncCredentials("user-dead").accessToken() }
        assertEquals("old-access", UserTokensRepository.get("user-dead")?.accessToken)

        AccessTokenProvider.setInitialTokens("global-access", "global-refresh", 600_000)
        val case = CasesRepository.findByCode("deadOwnerCase")!!
        val creds = SyncCredentialsProvider.forCase(case)
        assertEquals("user-dead", creds?.label, "an owned case must never resolve to the global slot, even when the owner's stored token cannot be refreshed")
        assertFailsWith<Exception> { creds!!.accessToken() }
        Unit
    }

    @Test
    fun forCaseFallsBackToGlobalWhenStampedUserHasNoStoredTokens() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        CasesRepository.upsert(CaseRecord("strandedCase", "n", null, CaseSyncStatus.NOTSYNC, ownerUserUid = "never-registered"))
        AccessTokenProvider.setInitialTokens("global-access", "global-refresh", 600_000)

        val case = CasesRepository.findByCode("strandedCase")!!
        assertEquals(
            "global",
            SyncCredentialsProvider.forCase(case)?.label,
            "a uid with no row in user_tokens has nobody to wait for, so the case must not be stranded"
        )
    }

    @Test
    fun concurrentAccessTokenCallsRefreshOnlyOnce() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        UserTokensRepository.upsert("user-concurrent", AuthTokenDto("old-access", "old-refresh", System.currentTimeMillis() - 1))

        val refreshCalls = AtomicInteger(0)
        val engine = MockEngine { _ ->
            refreshCalls.incrementAndGet()
            respond(
                """{"accessToken":"new-access","expiresIn":3600}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        HttpClientProvider.useClient(HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.test")

        val tokens = (1..4).map { async { UserSyncCredentials("user-concurrent").accessToken() } }.awaitAll()

        assertTrue(tokens.all { it == "new-access" })
        assertEquals(1, refreshCalls.get(), "parallel sync branches must share a single refresh call per user")
    }

    @Test
    fun refreshingGlobalSlotAlsoUpdatesTheUserRow() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        val jwt = JwtTestFactory.signedAccessToken(userUid = "user-mirrored")
        AccessTokenProvider.setInitialTokens(jwt, "refresh-0", -1)

        val refreshed = JwtTestFactory.signedAccessToken(userUid = "user-mirrored")
        val engine = MockEngine { _ ->
            respond(
                """{"accessToken":"$refreshed","refreshToken":"refresh-1","expiresIn":3600}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        HttpClientProvider.useClient(HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.test")

        AccessTokenProvider.getValidAccessToken()

        assertEquals(
            "refresh-1",
            UserTokensRepository.get("user-mirrored")?.refreshToken,
            "the per-user row must not keep a refresh token that the global slot has already rotated away"
        )
    }
}
