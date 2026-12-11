package io.smileinspector.cacheservice

import io.ktor.client.call.body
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
import io.smileinspector.cacheservice.auth.ServiceTokenProvider
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.config.LcsMode
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.dto.ServiceAccountStatusDto
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.dto.SetServiceApiKeyRequestDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.UserSettingsRepository
import io.smileinspector.cacheservice.repository.getAccessToken
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.JwtTestFactory
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkModeITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
        ServiceTokenProvider.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        ServiceMode.current = LcsMode.LOCAL
        ServiceTokenProvider.resetForTest()
    }

    @Test
    fun apiKeyEnteredOnThePageMakesTheServiceAccountAvailable() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18300
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8300, schedulingEnabled = false, mode = "network") }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(JwtTestFactory.signedAccessToken(userUid = "doctor-A"), "refresh-A", 3_600_000L))

            val initial: ServiceAccountStatusDto = client.get("/system/service-account").body()
            assertEquals("network", initial.mode)
            assertFalse(initial.configured)
            assertTrue(initial.canSetApiKey)

            val rejected = client.post("/system/service-account") {
                contentType(ContentType.Application.Json)
                setBody(SetServiceApiKeyRequestDto("key-WRONG"))
            }
            assertEquals(HttpStatusCode.BadRequest, rejected.status)
            assertFalse(ServiceTokenProvider.hasApiKey())

            val accepted = client.post("/system/service-account") {
                contentType(ContentType.Application.Json)
                setBody(SetServiceApiKeyRequestDto("key-VALID"))
            }
            assertEquals(HttpStatusCode.OK, accepted.status)
            val status: ServiceAccountStatusDto = accepted.body()
            assertTrue(status.configured)
            assertEquals("service-user", status.serviceUserUid)
            assertFalse(status.canSetApiKey)
            assertTrue(SyncCredentialsProvider.anyAvailable())

            val cleared = client.post("/system/service-account/delete")
            assertEquals(HttpStatusCode.OK, cleared.status)
            val clearedStatus: ServiceAccountStatusDto = cleared.body()
            assertFalse(clearedStatus.configured)
            assertTrue(clearedStatus.canSetApiKey)
            assertFalse(ServiceTokenProvider.hasApiKey())
        }
    }

    @Test
    fun inLocalModeTheApiKeyCanBeSetOnlyWhileNoCredentialsAreStored() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18305
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8305, schedulingEnabled = false) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)

            val empty: ServiceAccountStatusDto = client.get("/system/service-account").body()
            assertEquals("local", empty.mode)
            assertTrue(empty.canSetApiKey)

            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(JwtTestFactory.signedAccessToken(userUid = "doctor-A"), "refresh-A", 3_600_000L))

            val signedIn: ServiceAccountStatusDto = client.get("/system/service-account").body()
            assertFalse(signedIn.configured)
            assertFalse(signedIn.canSetApiKey)
        }
    }

    @Test
    fun eachDoctorsCaseSyncsUnderThatDoctorAndOrphanCasesUnderTheServiceAccount() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18301
        val stub = RemoteCaseApiStub(port = remotePort, diffDeleteRemoteKeys = listOf("obsolete/file.bin"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8301, schedulingEnabled = false, mode = "network") }
            application(Application::module)
            startApplication()
            val client = TestUtils.createJsonClient(this)
            ServiceTokenProvider.configure("key-VALID")

            val jwtA = JwtTestFactory.signedAccessToken(userUid = "doctor-A")
            val jwtB = JwtTestFactory.signedAccessToken(userUid = "doctor-B")
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtA, "refresh-A", 3_600_000L))

            client.post("/v1/cases/caseA/uploads/presigned-urls") {
                header(HttpHeaders.Authorization, "Bearer $jwtA")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }
            TestUtils.setAuthTokens(client, SetAuthTokenRequestDto(jwtB, "refresh-B", 3_600_000L))

            assertNull(UserSettingsRepository.getAccessToken(), "signing in must not take over the shared slot in network mode")
            assertEquals("doctor-A", CasesRepository.findByCode("caseA")?.ownerUserUid)

            CasesRepository.updateStatus("caseA", CaseSyncStatus.NOTSYNC)
            AsyncCaseSynchronizationManager.findNextCaseAndSync()
            assertEquals("Bearer $jwtA", stub.startSyncAuthorizationHeader)
            assertEquals("Bearer $jwtA", stub.stopSyncAuthorizationHeader)

            CasesRepository.upsert(CaseRecord("orphanCase", "n", null, CaseSyncStatus.NOTSYNC))
            AsyncCaseSynchronizationManager.findNextCaseAndSync()
            assertEquals("Bearer pt-SERVICE", stub.startSyncAuthorizationHeader)
            assertEquals("Bearer pt-SERVICE", stub.stopSyncAuthorizationHeader)
        }
    }

    @Test
    fun fileUrlsPointAtTheAddressTheClientUsed() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18302
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8302, schedulingEnabled = false, mode = "network") }
            application(Application::module)
            startApplication()
            val client = TestUtils.createJsonClient(this)
            ServiceTokenProvider.configure("key-VALID")

            val response = client.post("/v1/cases/urlCase/uploads/presigned-urls") {
                header(HttpHeaders.Host, "lcs-server.clinic.lan:33233")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }

            val items: List<PresignedUrlResponseItemDto> = response.body()
            assertTrue(
                items.single().url.startsWith("http://lcs-server.clinic.lan:33233/v1/cases/urlCase/files/"),
                "got ${items.single().url}"
            )
        }
    }

    @Test
    fun localModeKeepsTheConfiguredHostInFileUrls() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18303
        CloudApi.useHttpClient(RemoteCaseApiStub(port = remotePort).createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8303, schedulingEnabled = false) }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val response = client.post("/v1/cases/localUrlCase/uploads/presigned-urls") {
                header(HttpHeaders.Host, "lcs-server.clinic.lan:33233")
                contentType(ContentType.Application.Json)
                setBody(CreateUploadUrlsRequestDto(filePaths = listOf("a.pts")))
            }

            val items: List<PresignedUrlResponseItemDto> = response.body()
            assertTrue(items.single().url.startsWith("http://localhost:8303/"), "got ${items.single().url}")
        }
    }

    @Test
    fun preloadRunsUnderTheServiceAccountWithoutAnyDoctorSignedIn() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18304
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("recent-1"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8304, schedulingEnabled = false, mode = "network") }
            application(Application::module)
            startApplication()
            ServiceTokenProvider.configure("key-VALID")

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertEquals(CaseSyncStatus.NOTSYNC, CasesRepository.findByCode("recent-1")?.status)
            assertTrue(
                stub.authorizationHeadersByPath.any { (call, auth) -> call.startsWith("GET /v1/cases") && auth == "Bearer pt-SERVICE" }
            )
        }
    }
}
