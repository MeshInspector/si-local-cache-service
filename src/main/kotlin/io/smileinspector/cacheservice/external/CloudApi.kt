package io.smileinspector.cacheservice.external

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.auth.SyncCredentials
import io.smileinspector.cacheservice.dto.*
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.datetime.Clock
import kotlin.time.Duration.Companion.days

object CloudApi {
    private lateinit var baseUrl: String
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private var httpClient: HttpClient = HttpClientProvider.client
    private var casePageSize: Int = 100

    fun useHttpClient(client: HttpClient) {
        this.httpClient = client
        HttpClientProvider.useClient(client)
    }

    fun resetHttpClient() {
        this.httpClient = HttpClientProvider.client
        HttpClientProvider.resetClient()
    }

    fun init(environment: ApplicationEnvironment) {
        val url = environment.config.propertyOrNull("smileinspector.apiBaseUrl")?.getString()
            ?: throw Exception("apiBaseUrl is required")
        casePageSize = environment.config.propertyOrNull("smileinspector.casePageSize")
            ?.getString()?.toIntOrNull() ?: casePageSize
        log.info("CloudApi.init(baseUrl=$url)")
        baseUrl = url
    }
    suspend fun findLatestCases(creds: SyncCredentials, caseCount: Int): CaseListResponseDto {
        log.info("CloudApi.findLatestCases($caseCount)")
        val remoteUrl = "$baseUrl/v1/cases?page=0&size=${caseCount}&sort=updatedAt,desc"
        val token = creds.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun withRecentCases(
        creds: SyncCredentials,
        lastDays: Int,
        lastCount: Int,
        callback: suspend (List<CaseResponseDto>) -> Unit
    ) {
        require(lastDays >= 0) { "lastDays must be >= 0" }
        if (lastCount <= 0) {
            log.info("CloudApi.withRecentCases: lastCount=$lastCount is not positive; preload is disabled")
            return
        }
        val cutoff = Clock.System.now().minus(lastDays.days)
        var page = 0
        var emitted = 0
        var hasMoreResults = true
        while (hasMoreResults && emitted < lastCount) {
            val remoteUrl = "$baseUrl/v1/cases?page=$page&size=$casePageSize&sort=updatedAt,desc"
            val token = creds.accessToken()
            val response = httpClient.get(remoteUrl) {
                accept(ContentType.Application.Json)
                bearerAuth(token)
            }
            if (!response.status.isSuccess()) {
                val text = response.bodyAsText()
                log.error("$remoteUrl failed with status ${response.status.value}: $text")
                return
            }
            val body: CaseListResponseDto = response.body()
            val items = body.items
                .filter { it.updatedAt > cutoff }
                .take(lastCount - emitted)
            callback(items)
            emitted += items.size
            hasMoreResults = when {
                items.isEmpty() -> false
                !body.hasNext -> false
                items.last().updatedAt < cutoff -> false
                else -> true
            }
            page += 1
        }
    }

    suspend fun getCurrentUser(creds: SyncCredentials): UserDto {
        log.info("CloudApi.getCurrentUser()")
        val remoteUrl = "$baseUrl/v1/users/current"
        val token = creds.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun createUploadPresignedUrls(creds: SyncCredentials, caseId: String, request: CreateUploadUrlsRequestDto): List<PresignedUrlResponseItemDto> {
        log.info("CloudApi.createUploadPresignedUrls(caseId=$caseId, request=$request)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/uploads/presigned-urls"
        val token = creds.accessToken()
        val response = httpClient.post(remoteUrl) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
            setBody(request)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun completeUpload(creds: SyncCredentials, caseId: String, request: CompleteUploadExtendedDto) {
        log.info("CloudApi.completeUpload(caseId=$caseId, request=$request)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/uploads/complete-extended"
        val token = creds.accessToken()
        val response = httpClient.post(remoteUrl) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
            setBody(request)
        }
        val status = response.status.value
        if (response.status.isSuccess()) return
        val text = response.bodyAsText()
        error("Complete upload failed with status $status: $text")
    }

    suspend fun getDownloadUrls(creds: SyncCredentials, caseId: String, request: CreateDownloadUrlsRequestDto): List<PresignedUrlResponseItemDto> {
        log.info("CloudApi.getDownloadUrls(caseId=$caseId, request=$request)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/files/download-url"
        val token = creds.accessToken()
        val response = httpClient.post(remoteUrl) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
            setBody(request)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun getCaseFiles(creds: SyncCredentials, caseId: String, page: Int, size: Int): CaseFilesPageDto {
        log.info("CloudApi.getCaseFiles(caseId=$caseId, page=$page, size=$size)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/files?page=$page&size=$size"
        val token = creds.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun getCase(creds: SyncCredentials, caseId: String): CaseResponseDto {
        log.info("CloudApi.getCase(caseId=$caseId)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId"
        val token = creds.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun diffCases(creds: SyncCredentials, caseId: String, request: CaseFilesDiffRequestDto): CaseFilesDiffResponseDto {
        log.info("CloudApi.diffCases(caseId=$caseId, request=$request)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/diff"
        val token = creds.accessToken()
        val response = httpClient.post(remoteUrl) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            bearerAuth(token)
            setBody(request)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun deleteFiles(creds: SyncCredentials, caseId: String, fileKeys: Set<String>) {
        log.info("CloudApi.deleteFiles(caseId=$caseId, fileKeys=${fileKeys.size} items)")
        val remoteUrl = "$baseUrl/v1/cases/$caseId/files"
        val token = creds.accessToken()
        val response = httpClient.delete(remoteUrl) {
            contentType(ContentType.Application.Json)
            setBody(FilePathsRequestDto(fileKeys))
            bearerAuth(token)
        }
        val status = response.status.value
        if (status == 204) {
            return
        }
        if (status == 404) {
            error("Files not found for case $caseId: ${fileKeys.joinToString()}")
        }
        val text = response.bodyAsText()
        error("Delete file failed with status $status: $text")
    }

    suspend fun startSync(creds: SyncCredentials, caseCode: String): LockStateDto {
        log.info("CloudApi.startSync(caseCode=$caseCode)")
        val remoteUrl = "$baseUrl/v1/cases/$caseCode/sync"

        val token = creds.accessToken()
        log.info("CloudApi.startSync: remoteUrl=$remoteUrl")
        val response = httpClient.post(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun stopSync(creds: SyncCredentials, caseCode: String) {
        log.info("CloudApi.stopSync(caseCode=$caseCode)")
        val remoteUrl = "$baseUrl/v1/cases/$caseCode/sync"
        val token = creds.accessToken()
        val response = httpClient.delete(remoteUrl) {
            bearerAuth(token)
        }
        val status = response.status.value
        if (response.status.isSuccess()) return
        val text = response.bodyAsText()
        error("$remoteUrl failed with status $status: $text")
    }

    suspend fun getLockState(creds: SyncCredentials, caseCode: String): LockStateDto {
        log.info("CloudApi.getLockState(caseCode=$caseCode)")
        val remoteUrl = "$baseUrl/v1/cases/$caseCode/lock"
        val token = creds.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }

    suspend fun getSyncState(creds: SyncCredentials? = null): SyncStateResponseDto {
        log.info("CloudApi.getSyncState()")
        val remoteUrl = "$baseUrl/v1/sync/state"
        val token = creds?.accessToken()
        val response = httpClient.get(remoteUrl) {
            accept(ContentType.Application.Json)
            if (token != null) bearerAuth(token)
        }
        if (!response.status.isSuccess()) {
            val text = response.bodyAsText()
            error("$remoteUrl failed with status ${response.status.value}: $text")
        }
        return response.body()
    }
}
