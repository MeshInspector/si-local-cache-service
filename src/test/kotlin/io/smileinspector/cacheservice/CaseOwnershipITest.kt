package io.smileinspector.cacheservice

import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.dto.CompleteUploadRequestDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CaseOwnershipITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun syncUserIsSetOnPresignedUrlsAndUntouchedByFileUpload() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18160
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8160) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val jwtA = JwtTestFactory.signedAccessToken(userUid = "user-A")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtA, "refresh-A", 3_600_000L))

            val caseId = "ownedCase"
            val presigned = client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwtA")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }
            assertEquals(HttpStatusCode.OK, presigned.status)
            assertEquals("user-A", CasesRepository.findByCode(caseId)?.ownerUserUid)

            val items: List<PresignedUrlResponseItemDto> = presigned.body()
            val jwtB = JwtTestFactory.signedAccessToken(userUid = "user-B")
            val put = client.put("/v1/cases/$caseId/files/${items.first().uid}") {
                header(HttpHeaders.Authorization, "Bearer $jwtB")
                contentType(ContentType.Application.OctetStream)
                setBody(ByteArray(16))
            }
            assertEquals(HttpStatusCode.Created, put.status)
            assertEquals(
                "user-A",
                CasesRepository.findByCode(caseId)?.ownerUserUid,
                "streaming a file must not reassign the sync user; the case-level stamp is set by the presigned-urls call"
            )
        }
    }

    @Test
    fun ownerStaysNullWhenCallerIsAnonymous() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18161
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8161) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "anonCase"
            client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }

            assertEquals(null, CasesRepository.findByCode(caseId)?.ownerUserUid)
        }
    }

    @Test
    fun getDownloadUrlsDoesNotChangeSyncUser() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18162
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8162) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val jwtA = JwtTestFactory.signedAccessToken(userUid = "user-A")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtA, "refresh-A", 3_600_000L))
            val caseId = "downloadOwnedCase"
            client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwtA")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }
            assertEquals("user-A", CasesRepository.findByCode(caseId)?.ownerUserUid)

            val jwtF = JwtTestFactory.signedAccessToken(userUid = "user-F")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtF, "refresh-F", 3_600_000L))
            val resp = client.post("/v1/cases/$caseId/files/download-url") {
                header(HttpHeaders.Authorization, "Bearer $jwtF")
                contentType(ContentType.Application.Json)
                setBody(CreateDownloadUrlsRequestDto(filePaths = emptyList()))
            }
            assertEquals(HttpStatusCode.OK, resp.status)
            assertEquals(
                "user-A",
                CasesRepository.findByCode(caseId)?.ownerUserUid,
                "a read must not reassign the sync user"
            )
        }
    }

    @Test
    fun deleteFilesDoesNotChangeSyncUser() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18163
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8163) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val jwtA = JwtTestFactory.signedAccessToken(userUid = "user-A")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtA, "refresh-A", 3_600_000L))
            val caseId = "deleteOwnedCase"
            client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwtA")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }
            assertEquals("user-A", CasesRepository.findByCode(caseId)?.ownerUserUid)

            val jwtG = JwtTestFactory.signedAccessToken(userUid = "user-G")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtG, "refresh-G", 3_600_000L))
            val resp = client.delete("/v1/cases/$caseId/files") {
                header(HttpHeaders.Authorization, "Bearer $jwtG")
                contentType(ContentType.Application.Json)
                setBody(FilePathsRequestDto(setOf("a.pts")))
            }
            assertEquals(HttpStatusCode.NoContent, resp.status)
            assertEquals(
                "user-A",
                CasesRepository.findByCode(caseId)?.ownerUserUid,
                "deleting a file must not reassign the sync user"
            )
        }
    }

    @Test
    fun completeUploadOverwritesSyncUserWithCaller() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18164
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8164) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val jwtA = JwtTestFactory.signedAccessToken(userUid = "user-A")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtA, "refresh-A", 3_600_000L))
            val caseId = "completeOwnedCase"
            client.post("/v1/cases/$caseId/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwtA")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }
            assertEquals("user-A", CasesRepository.findByCode(caseId)?.ownerUserUid)

            val jwtH = JwtTestFactory.signedAccessToken(userUid = "user-H")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtH, "refresh-H", 3_600_000L))
            val resp = client.post("/v1/cases/$caseId/uploads/complete") {
                header(HttpHeaders.Authorization, "Bearer $jwtH")
                contentType(ContentType.Application.Json)
                setBody(CompleteUploadRequestDto(uids = listOf(UUID.randomUUID().toString())))
            }
            assertEquals(HttpStatusCode.NoContent, resp.status)
            assertEquals("user-H", CasesRepository.findByCode(caseId)?.ownerUserUid)
        }
    }
}
