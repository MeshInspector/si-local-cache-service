package io.smileinspector.cacheservice

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RoutingDownloadITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun testDownloadFlowCachesAndServesFile() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18081
        val testCaseId = "downloadCase1"
        val testFileKey = "generated/test_file.bin"
        val sourceBytes = ByteArray(1024) { (it % 251).toByte() }

        val remoteStub = RemoteCaseApiStub.forDownload(remotePort, testFileKey, sourceBytes)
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

            val reqBody = CreateDownloadUrlsRequestDto(filePaths = listOf(testFileKey))
            val dlResp = client.post("/v1/cases/$testCaseId/files/download-url") {
                contentType(ContentType.Application.Json)
                setBody(reqBody)
            }
            assertEquals(HttpStatusCode.OK, dlResp.status)
            val items: List<PresignedUrlResponseItemDto> = dlResp.body()
            assertEquals(1, items.size)

            val localPathUrl = TestUtils.localPathFromUrl(items.first().url)
            val downloaded = client.get(localPathUrl) { accept(ContentType.Application.OctetStream) }
            assertEquals(HttpStatusCode.OK, downloaded.status)
            val downloadedBytes: ByteArray = downloaded.body()

            assertContentEquals(sourceBytes, downloadedBytes)

            val cachedPath = Paths.get(System.getProperty("user.home"), "SmileInspectorFiles", testCaseId, URLEncoder.encode(testFileKey, Charsets.UTF_8))
            val cachedBytes = Files.readAllBytes(cachedPath)
            assertContentEquals(sourceBytes, cachedBytes)
        }
    }

    @Test
    fun createDownloadUrlsValidationReturns400OnBlankItem() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18113
        val remoteStub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, host = "localhost", localPort = 8094) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val resp = client.post("/v1/cases/case1/files/download-url") {
                contentType(ContentType.Application.Json)
                setBody(CreateDownloadUrlsRequestDto(filePaths = listOf("", "b.bin")))
            }
            assertEquals(HttpStatusCode.BadRequest, resp.status)
        }
    }

    @Test
    fun downloadUrlsRequestMarksCaseAsOpened() = runBlocking {
        TestUtils.setTempHomeDir()

        val remotePort = 18195
        val testCaseId = "openedCase1"
        val testFileKey = "generated/opened.bin"
        val remoteStub = RemoteCaseApiStub.forDownload(remotePort, testFileKey, ByteArray(16) { it.toByte() })
        CloudApi.useHttpClient(remoteStub.createClient())
        testApplication {
            environment {
                config = TestUtils.testConfig(remotePort = remotePort, localPort = 8195, schedulingEnabled = false)
            }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val reqBody = CreateDownloadUrlsRequestDto(filePaths = listOf(testFileKey))
            val first = client.post("/v1/cases/$testCaseId/files/download-url") {
                contentType(ContentType.Application.Json)
                setBody(reqBody)
            }
            assertEquals(HttpStatusCode.OK, first.status)

            transaction {
                CasesTable.update({ CasesTable.caseId eq testCaseId }) {
                    it[CasesTable.lastTouchedAt] = LocalDateTime.now().minusDays(30)
                }
            }
            val before = LocalDateTime.now().minusSeconds(1)

            val second = client.post("/v1/cases/$testCaseId/files/download-url") {
                contentType(ContentType.Application.Json)
                setBody(reqBody)
            }
            assertEquals(HttpStatusCode.OK, second.status)

            val lastTouchedAt = assertNotNull(CasesRepository.findByCode(testCaseId)?.lastTouchedAt)
            assertTrue(lastTouchedAt.isAfter(before), "opening a case must refresh lastTouchedAt, got $lastTouchedAt")
        }
    }
}
