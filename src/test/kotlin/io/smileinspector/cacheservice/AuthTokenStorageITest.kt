package io.smileinspector.cacheservice

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.auth.AccessTokenProvider
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthTokenStorageITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun authTokenStoresPerUserRowWhenAccessTokenIsJwt() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18140
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8140) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val jwt = JwtTestFactory.signedAccessToken(userUid = "user-42")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwt, "refresh-42", 60_000L))

            val stored = UserTokensRepository.get("user-42")
            assertEquals(jwt, stored?.accessToken)
            assertEquals("refresh-42", stored?.refreshToken)
            assertTrue(AccessTokenProvider.hasToken())
        }
    }

    @Test
    fun authTokenSkipsPerUserRowForOpaqueToken() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18141
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8141) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            TestUtils.setAuthTokens(client)

            assertTrue(UserTokensRepository.isEmpty())
            assertNull(UserTokensRepository.get("whatever"))
            assertTrue(AccessTokenProvider.hasToken())
        }
    }
}
