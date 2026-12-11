package io.smileinspector.cacheservice

import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TokenValidationITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun authTokenValidation_returns400OnBlankAccessToken() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18110
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8091) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                setBody(SetAuthTokenRequestDto(accessToken = "", refreshToken = "r", expiresInMs = 1))
            }
            assertEquals(HttpStatusCode.BadRequest, resp.status)
        }
    }
}
