package io.smileinspector.cacheservice

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CurrentJwtTokenInfo
import io.smileinspector.cacheservice.dto.UICaseFileItemDto
import io.smileinspector.cacheservice.dto.UICaseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.LocalDateTime
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RoutingAppStatusITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun testUICasesSuccess() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18084
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8083) }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }

            val caseId = "ui-Case1"
            val createResp = client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto(filePaths = listOf("a.txt", "b.txt")))
            }
            assertEquals(HttpStatusCode.OK, createResp.status)

            val resp = client.get("/system/cases") { accept(ContentType.Application.Json) }
            assertEquals(HttpStatusCode.OK, resp.status)
            val body: List<UICaseItemDto> = resp.body()
            val item = body.firstOrNull { it.caseId == caseId }
            assertEquals("Test Case $caseId", item?.name)
            assertEquals(2L, item?.filesCount)
        }
    }

    @Test
    fun testUICasesSurfacesOwnerUserUid() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18087
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8087) }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "ownerSurfacedCase"
            val jwt = JwtTestFactory.signedAccessToken(userUid = "owner-visible")
            val createResp = client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwt")
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.txt")))
            }
            assertEquals(HttpStatusCode.OK, createResp.status)

            val resp = client.get("/system/cases") { accept(ContentType.Application.Json) }
            assertEquals(HttpStatusCode.OK, resp.status)
            val body: List<UICaseItemDto> = resp.body()
            val item = body.firstOrNull { it.caseId == caseId }
            assertEquals("owner-visible", item?.ownerUserUid)
        }
    }

    @Test
    fun testUICaseFilesSuccess() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18085
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8084) }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }

            val caseId = "appStatusCase1"
            val createResp = client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto(filePaths = listOf("k1.dat", "k2.dat")))
            }
            assertEquals(HttpStatusCode.OK, createResp.status)

            val resp = client.get("/system/cases/$caseId/files") { accept(ContentType.Application.Json) }
            assertEquals(HttpStatusCode.OK, resp.status)
            val body: List<UICaseFileItemDto> = resp.body()
            val keys = body.map { it.key }.toSet()
            assert(keys.containsAll(listOf("k1.dat", "k2.dat")))
            assertEquals(2, body.size)
        }
    }

    @Test
    fun testSystemCurrentUserSuccess() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18086
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8085) }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }

            val resp = client.get("/system/current-user") { accept(ContentType.Application.Json) }
            assertEquals(HttpStatusCode.OK, resp.status)
            val body: CurrentJwtTokenInfo = resp.body()
            assertEquals("Test", body.firstName)
            assertEquals("User", body.lastName)
        }
    }
}
