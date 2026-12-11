package io.smileinspector.cacheservice

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CompleteUploadRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class RoutingUploadITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun testUploadFlowSuccess() = runBlocking {
        val tempHome = TestUtils.setTempHomeDir()

        val remotePort = 18080
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment {
                config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8081)
            }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            val authResp = client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }
            assertEquals(HttpStatusCode.OK, authResp.status)

            val testCaseId = "testCase1"
            val testFileKey = "1022_smoke_dev_01_Lower_Trimline.pts"
            val createReq = CreateUploadUrlsRequestDto(filePaths = listOf(testFileKey))

            val presignedResp = client.post("/v1/cases/$testCaseId/uploads/presigned-urls") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(createReq)
            }
            assertEquals(HttpStatusCode.OK, presignedResp.status)
            val presignedItems: List<PresignedUrlResponseItemDto> = presignedResp.body()
            val returnedUid = presignedItems.first().uid

            val testFilePath = Paths.get("test-scripts", "files", testFileKey)
            val putResp = client.put("/v1/cases/$testCaseId/files/$returnedUid") {
                contentType(ContentType.Application.OctetStream)
                setBody(Files.readAllBytes(testFilePath))
            }
            assertEquals(HttpStatusCode.Created, putResp.status)


            val completeReq = CompleteUploadRequestDto(uids = listOf(returnedUid))
            val completeResp = client.post("/v1/cases/$testCaseId/uploads/complete") {
                contentType(ContentType.Application.Json)
                setBody(completeReq)
            }
            assertEquals(HttpStatusCode.NoContent, completeResp.status)

            // Download the file back from local cache and compare content
            val downloadResp = client.get("/v1/cases/$testCaseId/files/$returnedUid")
            assertEquals(HttpStatusCode.OK, downloadResp.status)
            val downloadedBytes: ByteArray = downloadResp.body()
            val originalBytes: ByteArray = Files.readAllBytes(testFilePath)
            assertContentEquals(originalBytes, downloadedBytes)
        }
    }

    @Test
    fun createUploadUrlsValidationReturns400OnBlankItem() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18111
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8092) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.post("/v1/cases/case1/uploads/presigned-urls") {
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.txt", "  ")))
            }
            assertEquals(HttpStatusCode.BadRequest, resp.status)
        }
    }

    @Test
    fun completeUploadValidationReturns400OnNonUuid() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18112
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8093) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.post("/v1/cases/case1/uploads/complete") {
                contentType(ContentType.Application.Json)
                setBody(CompleteUploadRequestDto(uids = listOf("not-a-uuid")))
            }
            assertEquals(HttpStatusCode.BadRequest, resp.status)
        }
    }
}
