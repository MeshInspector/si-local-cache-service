package io.smileinspector.cacheservice

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoutingDeleteITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun testDeleteLocalAndRemoteTriggeredBySync() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18083
        val testCaseId = "deleteCase1"
        val testFileKey = "obsolete/data to remove.bin"

        // Pre-create a local cached file that should be deleted by syncDeleteLocal
        val localPath = Paths.get(
            System.getProperty("user.home"),
            "SmileInspectorFiles",
            testCaseId,
            URLEncoder.encode(testFileKey, Charsets.UTF_8)
        )
        Files.createDirectories(localPath.parent)
        Files.write(localPath, byteArrayOf(1, 2, 3, 4, 5))
        assertTrue(Files.exists(localPath), "Precondition: local cached file must exist")

        val remoteStub = RemoteCaseApiStub(
            port = remotePort,
            diffDownloadKeys = emptyList(),
            downloadableFiles = emptyMap(),
            diffDeleteLocalKeys = listOf(testFileKey),
            diffDeleteRemoteKeys = listOf(testFileKey)
        )
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment {
                config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8082)
            }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }

            val reqBody = CreateDownloadUrlsRequestDto(filePaths = emptyList())
            val resp = client.post("/v1/cases/$testCaseId/files/download-url") {
                contentType(ContentType.Application.Json)
                setBody(reqBody)
            }
            assertEquals(HttpStatusCode.OK, resp.status)
            val items: List<PresignedUrlResponseItemDto> = resp.body()

            assertTrue(items.isEmpty(), "No download URLs expected for empty request")

            // Deletion is triggered asynchronously in the background job.
            var localDeleted = false
            repeat(50) {
                if (Files.notExists(localPath)) {
                    localDeleted = true
                    return@repeat
                }
                delay(100)
            }
            assertTrue(localDeleted, "Local cached file should be deleted by syncDeleteLocal")
            assertTrue(remoteStub.deleteRequests.any { it.contains(testFileKey) }, "Remote delete should be invoked for file key '$testFileKey'")
        }
    }

    @Test
    fun testDeleteEndpointRemovesLocalAndCallsRemote() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18084
        val testCaseId = "deleteCase2"
        val testFileKey = "folder/to/remove 2.txt"

        val localPath = Paths.get(
            System.getProperty("user.home"),
            "SmileInspectorFiles",
            testCaseId,
            URLEncoder.encode(testFileKey, Charsets.UTF_8)
        )
        Files.createDirectories(localPath.parent)
        Files.write(localPath, byteArrayOf(9, 8, 7, 6))
        assertTrue(Files.exists(localPath), "Precondition: local cached file must exist")

        val remoteStub = RemoteCaseApiStub(
            port = remotePort,
            diffDownloadKeys = emptyList(),
            downloadableFiles = emptyMap(),
            diffDeleteLocalKeys = emptyList(),
            diffDeleteRemoteKeys = emptyList()
        )
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment {
                config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8083)
            }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val auth = TestUtils.defaultAuth
            client.post("/auth/token") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(auth)
            }

            val resp = client.delete("/v1/cases/$testCaseId/files") {
                contentType(ContentType.Application.Json)
                setBody(FilePathsRequestDto(setOf("  $testFileKey  ")))
            }

            assertEquals(HttpStatusCode.NoContent, resp.status)
            assertTrue(Files.notExists(localPath), "Local cached file should be deleted by DELETE endpoint")

            var anyContains = false
            for (i in 0 until 10) {
                if (remoteStub.deleteRequests.any { it.contains(testFileKey) && it.size == 1 }) {
                    anyContains = true
                    break
                }
                delay(100)
            }
            assertTrue(anyContains, "Remote delete should be invoked for trimmed file key '$testFileKey' and ignore blanks")
        }
    }


    @Test
    fun deleteFilesValidationReturns400IfAllBlank() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18114
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8095) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.delete("/v1/cases/case1/files") {
                contentType(ContentType.Application.Json)
                setBody(FilePathsRequestDto(filePaths = setOf(" ", "")))
            }
            assertEquals(HttpStatusCode.BadRequest, resp.status)
        }
    }
}