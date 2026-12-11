package io.smileinspector.cacheservice

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CaseFolderResponseDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RoutingCaseFolderITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    private suspend fun uploadLocally(client: HttpClient, caseId: String, files: Map<String, String>) {
        val items: List<PresignedUrlResponseItemDto> = client.post("/v1/cases/$caseId/uploads/presigned-urls") {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            setBody(CreateUploadUrlsRequestDto(filePaths = files.keys.toList()))
        }.body()
        items.forEach { item ->
            val resp = client.put("/v1/cases/$caseId/files/${item.uid}") {
                contentType(ContentType.Application.OctetStream)
                setBody(files.getValue(item.filePath).toByteArray())
            }
            assertEquals(HttpStatusCode.Created, resp.status)
        }
    }

    private suspend fun getCaseFolder(client: HttpClient, caseId: String): String {
        val resp = client.post("/system/cases/$caseId/folder")
        assertEquals(HttpStatusCode.OK, resp.status)
        return resp.body<CaseFolderResponseDto>().path
    }

    @Test
    fun caseFolderHasStablePathAndOverwritesContent() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18190
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8096, schedulingEnabled = false) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "caseFolderCase1"
            uploadLocally(client, caseId, mapOf("scans/upper.stl" to "upper", "notes.txt" to "v1"))

            val firstPath = getCaseFolder(client, caseId)
            assertEquals("upper", File(firstPath, "scans/upper.stl").readText())
            assertEquals("v1", File(firstPath, "notes.txt").readText())

            File(firstPath, "stale.txt").writeText("left from previous copy")
            uploadLocally(client, caseId, mapOf("notes.txt" to "v2"))

            val secondPath = getCaseFolder(client, caseId)
            assertEquals(firstPath, secondPath)
            assertEquals("v2", File(secondPath, "notes.txt").readText())
            assertFalse(File(secondPath, "stale.txt").exists())

            LocalFileStorage.deleteCaseDirectory(caseId)
            assertFalse(File(secondPath).exists())
        }
    }

    @Test
    fun caseFolderOfUnknownCaseReturns404() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18191
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8097, schedulingEnabled = false) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.post("/system/cases/missing/folder")
            assertEquals(HttpStatusCode.NotFound, resp.status)
            assertFalse(File(LocalFileStorage.createAndGetLocalDirectory(), "case-folders").exists())
        }
    }
}
