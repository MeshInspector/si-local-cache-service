package io.smileinspector.cacheservice

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.fullPath
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.config.MapApplicationConfig
import io.mockk.every
import io.mockk.mockk
import io.smileinspector.cacheservice.auth.AccessTokenProvider
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.dto.*
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.http.HttpClientProvider
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class CloudApiTest {

    private suspend fun initCloudApi(baseUrl: String = "http://api") {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        val cfg = MapApplicationConfig(
            "smileinspector.apiBaseUrl" to baseUrl
        )
        val env = mockk<ApplicationEnvironment>()
        every { env.config } returns cfg
        CloudApi.init(env)
        AccessTokenProvider.setInitialTokens("TEST_TOKEN", "refresh", 600_000)
    }

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    private fun clientWithHandler(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient {
        val engine = MockEngine { request -> handler(request) }
        return HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        }
    }

    @Test
    fun testFindLatestCases() = runBlocking {
        initCloudApi()
        val now = Clock.System.now()
        val case = CaseResponseDto(
            code = "A1",
            patientFirstName = "P",
            patientLastName = "L",
            isLocked = false,
            createdAt = now,
            updatedAt = now
        )
        val body = CaseListResponseDto(
            items = listOf(case),
            data = listOf(case),
            totalCount = 1,
            totalPages = 1,
            pageNumber = 0,
            hasNext = false,
            hasPrev = false
        )
        val client = clientWithHandler { req ->
            assertTrue(req.url.fullPath.startsWith("/v1/cases"))
            assertEquals("Bearer TEST_TOKEN", req.headers[HttpHeaders.Authorization])
            respond(HttpClientProvider.json.encodeToString(body), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)

        val result = CloudApi.findLatestCases(GlobalSyncCredentials, 1)
        assertEquals(1, result.items.size)
        assertEquals("A1", result.items.first().code)
    }

    @Test
    fun testWithRecentCases() = runBlocking {
        initCloudApi()
        val now = Clock.System.now()
        var pageCount = 0
        val sortParams = mutableListOf<String?>()
        val client = clientWithHandler { req ->
            val pageParam = req.url.parameters["page"]?.toInt() ?: 0
            sortParams += req.url.parameters["sort"]
            pageCount++
            val list = when (pageParam) {
                0 -> listOf(
                    CaseResponseDto("C1", null, null, "P1", "L1", isLocked = false, createdAt = now, updatedAt = now),
                    CaseResponseDto("C2", null, null, "P2", "L2", isLocked = false, createdAt = now, updatedAt = now)
                )

                else -> listOf(
                    CaseResponseDto("OLD", null, null, "P3", "L3", isLocked = false, createdAt = now, updatedAt = now.minus(2.days))
                )
            }
            val payload = CaseListResponseDto(
                items = list,
                data = list,
                totalCount = list.size.toLong(),
                totalPages = if (pageParam == 0) 2 else 2,
                pageNumber = pageParam,
                hasNext = pageParam == 0,
                hasPrev = pageParam > 0
            )
            respond(HttpClientProvider.json.encodeToString(payload), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)

        val collected = mutableListOf<String>()
        CloudApi.withRecentCases(GlobalSyncCredentials, lastDays = 1, lastCount = 100) { items ->
            collected += items.map { it.code }
        }
        assertEquals(listOf("C1", "C2"), collected)
        assertTrue(pageCount >= 2)
        assertTrue(sortParams.all { it == "updatedAt,desc" }, "preload must ask for the most recently updated cases: $sortParams")
    }

    @Test
    fun testGetCurrentUser() = runBlocking {
        initCloudApi()
        val user = UserDto(firstName = "John", lastName = "Doe", email = "j@d.com", username = "john")
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(user), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getCurrentUser(GlobalSyncCredentials)
        assertEquals("john", result.username)
    }

    @Test
    fun testCreateUploadPresignedUrls() = runBlocking {
        initCloudApi()
        val response = listOf(PresignedUrlResponseItemDto("1", "a/b", "http://url"))
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(response), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.createUploadPresignedUrls(GlobalSyncCredentials, "CASE1", CreateUploadUrlsRequestDto(listOf("a/b")))
        assertEquals(1, result.size)
        assertEquals("1", result.first().uid)
    }

    @Test
    fun testCompleteUpload() = runBlocking {
        initCloudApi()
        val client = clientWithHandler {
            respond("", status = HttpStatusCode.NoContent)
        }
        CloudApi.useHttpClient(client)
        CloudApi.completeUpload(GlobalSyncCredentials, "CASE1", CompleteUploadExtendedDto(emptyList()))
        // no exception means success
        assertTrue(true)
    }

    @Test
    fun testGetDownloadUrls() = runBlocking {
        initCloudApi()
        val response = listOf(PresignedUrlResponseItemDto("1", "x/y", "http://u"))
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(response), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getDownloadUrls(GlobalSyncCredentials, "CASE1", CreateDownloadUrlsRequestDto(listOf("x/y")))
        assertEquals(1, result.size)
        assertEquals("x/y", result.first().filePath)
    }

    @Test
    fun testGetCaseFiles() = runBlocking {
        initCloudApi()
        val page = CaseFilesPageDto(
            data = listOf(CaseFileItemDto("1", "k", "OK", "C", "2020-01-01", "2020-01-01")),
            totalCount = 1,
            totalPages = 1,
            pageNumber = 0,
            hasNext = false,
            hasPrev = false
        )
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(page), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getCaseFiles(GlobalSyncCredentials, "CASE1", 0, 10)
        assertEquals(1, result.data.size)
        assertEquals("1", result.data.first().uid)
    }

    @Test
    fun testGetCase() = runBlocking {
        initCloudApi()
        val now = Clock.System.now()
        val case = CaseResponseDto("C1", null, null, "P", "L", isLocked = false, createdAt = now, updatedAt = now)
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(case), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getCase(GlobalSyncCredentials, "C1")
        assertEquals("C1", result.code)
    }

    @Test
    fun testDiffCases() = runBlocking {
        initCloudApi()
        val now = Clock.System.now()
        val diff = CaseFilesDiffResponseDto(
            upload = listOf("a"),
            download = listOf("b"),
            deleteLocal = emptyList(),
            deleteRemote = emptyList(),
            pending = emptyList(),
            syncReferenceTime = now
        )
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(diff), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.diffCases(GlobalSyncCredentials, "CASE1", CaseFilesDiffRequestDto(emptyList(), null))
        assertEquals(listOf("a"), result.upload)
        assertEquals(listOf("b"), result.download)
    }

    @Test
    fun testDeleteFiles() = runBlocking {
        initCloudApi()
        val client = clientWithHandler {
            respond("", status = HttpStatusCode.NoContent)
        }
        CloudApi.useHttpClient(client)
        CloudApi.deleteFiles(GlobalSyncCredentials, "CASE1", setOf("a"))
        assertTrue(true)
    }

    @Test
    fun testStartSync() = runBlocking {
        initCloudApi()
        val lock = LockStateDto(caseCode = "C1", isLocked = true)
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(lock), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.startSync(GlobalSyncCredentials, "C1")
        assertTrue(result.isLocked)
    }

    @Test
    fun testStopSync() = runBlocking {
        initCloudApi()
        val client = clientWithHandler {
            respond("", status = HttpStatusCode.NoContent)
        }
        CloudApi.useHttpClient(client)
        CloudApi.stopSync(GlobalSyncCredentials, "C1")
        assertTrue(true)
    }

    @Test
    fun testGetLockState() = runBlocking {
        initCloudApi()
        val lock = LockStateDto(caseCode = "C2", isLocked = false)
        val client = clientWithHandler {
            respond(HttpClientProvider.json.encodeToString(lock), headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getLockState(GlobalSyncCredentials, "C2")
        assertEquals("C2", result.caseCode)
    }

    @Test
    fun testGetSyncState() = runBlocking {
        initCloudApi()
        val syncStateResponse = SyncStateResponseDto(syncReferenceTime = "2025-12-30T10:00:00.123Z")
        val client = clientWithHandler { req ->
            assertEquals("/v1/sync/state", req.url.fullPath)
            respond(
                HttpClientProvider.json.encodeToString(syncStateResponse),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        CloudApi.useHttpClient(client)
        val result = CloudApi.getSyncState()
        assertEquals("2025-12-30T10:00:00.123Z", result.syncReferenceTime)
    }
}
