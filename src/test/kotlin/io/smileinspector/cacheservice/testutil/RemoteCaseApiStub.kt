package io.smileinspector.cacheservice.testutil

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import io.smileinspector.cacheservice.dto.CaseFilesDiffResponseDto
import io.smileinspector.cacheservice.dto.CaseListResponseDto
import io.smileinspector.cacheservice.dto.CaseResponseDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.LockStateDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.dto.UserDto
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.days

class StreamedDownload(val contentLength: Long, val body: () -> ByteReadChannel)

class RemoteCaseApiStub(
    private val port: Int,
    private val diffDownloadKeys: List<String> = emptyList(),
    private val downloadableFiles: Map<String, ByteArray> = emptyMap(),
    private val downloadStreams: Map<String, StreamedDownload> = emptyMap(),
    private val diffDeleteLocalKeys: List<String> = emptyList(),
    private val diffDeleteRemoteKeys: List<String> = emptyList(),
    private val diffUploadKeys: List<String> = emptyList(),
    private val failUploadPaths: Set<String> = emptySet(),
    private val listCases: List<String> = emptyList(),
    private val staleCases: Set<String> = emptySet(),
    private val serviceToken: String = "pt-SERVICE",
    private val serviceUserUid: String = "service-user",
    private val acceptedApiKeys: Set<String> = setOf("key-VALID"),
) {
    val issueRequestBodies: MutableList<String> = CopyOnWriteArrayList()
    val authorizationHeadersByPath: MutableList<Pair<String, String?>> = CopyOnWriteArrayList()
    // Captures file keys received by DELETE /v1/cases/{caseId}/files calls
    val deleteRequests: MutableList<Set<String>> = mutableListOf()
    val uploadedBodies: MutableMap<String, ByteArray> = ConcurrentHashMap()
    var lastAuthorizationHeader: String? = null
    var startSyncAuthorizationHeader: String? = null
    var stopSyncAuthorizationHeader: String? = null
    private val json = Json { ignoreUnknownKeys = true }

    private fun responseJsonHeaders() = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun handler(): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { req ->
        val path = req.url.encodedPath
        val method = req.method
        lastAuthorizationHeader = req.headers[HttpHeaders.Authorization]
        authorizationHeadersByPath.add("${method.value} $path" to req.headers[HttpHeaders.Authorization])

        when (method) {
            HttpMethod.Post if path == "/v1/tokens/issue" -> {
                val bodyText = req.bodyText()
                issueRequestBodies.add(bodyText)
                val apiKey = json.parseToJsonElement(bodyText).jsonObject["apiKey"]?.jsonPrimitive?.content
                if (apiKey in acceptedApiKeys) {
                    val expireAt = System.currentTimeMillis() + 7_200_000L
                    respond(
                        """{"token":"$serviceToken","accountUid":"acc-1","serviceUserUid":"$serviceUserUid","expireAt":$expireAt}""",
                        headers = responseJsonHeaders()
                    )
                } else {
                    respond("""{"message":"API key not found"}""", status = HttpStatusCode.Unauthorized, headers = responseJsonHeaders())
                }
            }

            HttpMethod.Get if path.startsWith("/v1/cases") && !path.matches(Regex("/v1/cases/[^/].*")) -> {
                val page = req.url.parameters["page"]?.toIntOrNull() ?: 0
                val size = req.url.parameters["size"]?.toIntOrNull() ?: listCases.size
                val from = (page * size).coerceAtMost(listCases.size)
                val to = (from + size).coerceAtMost(listCases.size)
                val pageItems = listCases.subList(from, to).map { code ->
                    CaseResponseDto(
                        code = code,
                        doctorFirstName = null,
                        doctorLastName = null,
                        patientFirstName = "John",
                        patientLastName = "Doe",
                        externalId = null,
                        description = null,
                        caseName = "Test Case $code",
                        status = "INIT",
                        isLocked = false,
                        lockedByUid = null,
                        lockedAt = null,
                        createdAt = Clock.System.now(),
                        updatedAt = if (staleCases.contains(code)) Clock.System.now().minus(11.days) else Clock.System.now(),
                    )
                }
                val totalCount = listCases.size.toLong()
                val totalPages = if (size == 0) 0 else ((listCases.size + size - 1) / size)
                val hasPrev = page > 0
                val hasNext = page < totalPages - 1
                val resp = CaseListResponseDto(
                    items = pageItems,
                    data = pageItems,
                    totalCount = totalCount,
                    totalPages = totalPages,
                    pageNumber = page,
                    hasNext = hasNext,
                    hasPrev = hasPrev,
                )
                respond(HttpClientProvider.json.encodeToString(CaseListResponseDto.serializer(), resp), headers = responseJsonHeaders())
            }

            HttpMethod.Get if path.matches(Regex("/v1/cases/[^/]+") ) -> {
                val caseId = path.removePrefix("/v1/cases/")
                val body = CaseResponseDto(
                    code = caseId,
                    doctorFirstName = null,
                    doctorLastName = null,
                    patientFirstName = "John",
                    patientLastName = "Doe",
                    externalId = null,
                    description = null,
                    caseName = "Test Case $caseId",
                    status = "INIT",
                    isLocked = false,
                    lockedByUid = null,
                    lockedAt = null,
                    createdAt = Clock.System.now(),
                    updatedAt = Clock.System.now(),
                )
                respond(HttpClientProvider.json.encodeToString(CaseResponseDto.serializer(), body), headers = responseJsonHeaders())
            }

            HttpMethod.Get if path == "/v1/users/current" -> {
                val body = UserDto(
                    firstName = "Test",
                    lastName = "User",
                    email = "test@example.com",
                    accountUid = "acc-1",
                    accountName = "Test Account",
                    username = "test.user",
                    disabled = false,
                    systemUser = false,
                    uid = "u-1"
                )
                respond(HttpClientProvider.json.encodeToString(UserDto.serializer(), body), headers = responseJsonHeaders())
            }

            HttpMethod.Get if path.matches(Regex("/v1/cases/[^/]+/lock")) -> {
                val caseId = path.substringAfter("/v1/cases/").substringBefore("/")
                val body = LockStateDto(caseCode = caseId)
                respond(HttpClientProvider.json.encodeToString(LockStateDto.serializer(), body), headers = responseJsonHeaders())
            }

            HttpMethod.Post if path.matches(Regex("/v1/cases/[^/]+/sync")) -> {
                startSyncAuthorizationHeader = req.headers[HttpHeaders.Authorization]
                val caseId = path.substringAfter("/v1/cases/").substringBefore("/")
                val body = LockStateDto(caseCode = caseId, isSyncing = true, isSyncedByCurrentUser = false)
                respond(HttpClientProvider.json.encodeToString(LockStateDto.serializer(), body), headers = responseJsonHeaders())
            }

            HttpMethod.Delete if path.matches(Regex("/v1/cases/[^/]+/sync")) -> {
                stopSyncAuthorizationHeader = req.headers[HttpHeaders.Authorization]
                respond("", status = HttpStatusCode.NoContent)
            }

            HttpMethod.Post if path.matches(Regex("/v1/cases/[^/]+/diff")) -> {
                val body = CaseFilesDiffResponseDto(
                    upload = diffUploadKeys,
                    download = diffDownloadKeys,
                    deleteLocal = diffDeleteLocalKeys,
                    deleteRemote = diffDeleteRemoteKeys,
                    syncReferenceTime = Clock.System.now()
                )
                respond(HttpClientProvider.json.encodeToString(CaseFilesDiffResponseDto.serializer(), body), headers = responseJsonHeaders())
            }

            HttpMethod.Post if path.matches(Regex("/v1/cases/[^/]+/uploads/presigned-urls")) -> {
                val caseId = path.substringAfter("/v1/cases/").substringBefore("/")
                val bodyText = req.bodyText()
                val request = json.decodeFromString(CreateUploadUrlsRequestDto.serializer(), bodyText)
                val items = request.filePaths.mapIndexed { idx, path ->
                    PresignedUrlResponseItemDto(
                        uid = "remote-$idx",
                        filePath = path,
                        url = "http://localhost:$port/upload?case=$caseId&path=" + URLEncoder.encode(path, Charsets.UTF_8)
                    )
                }
                respond(HttpClientProvider.json.encodeToString(HttpClientProvider.presignedUrlListSerializer, items), headers = responseJsonHeaders())
            }

            HttpMethod.Post if path.matches(Regex("/v1/cases/[^/]+/uploads/complete-extended")) -> {
                respond("", status = HttpStatusCode.NoContent)
            }

            HttpMethod.Put if path == "/upload" -> {
                val encodedPath = req.url.parameters["path"]
                val requestedPath = encodedPath?.let { URLDecoder.decode(it, Charsets.UTF_8) }
                if (requestedPath != null && failUploadPaths.contains(requestedPath)) {
                    respond("Upload failed", status = HttpStatusCode.InternalServerError)
                } else if (requestedPath != null) {
                    uploadedBodies[requestedPath] = req.bodyBytes()
                    respond("", status = HttpStatusCode.NoContent)
                } else {
                    respond("", status = HttpStatusCode.NoContent)
                }
            }

            HttpMethod.Post if path.matches(Regex("/v1/cases/[^/]+/files/download-url")) -> {
                val caseId = path.substringAfter("/v1/cases/").substringBefore("/")
                val bodyText = req.bodyText()
                val request = json.decodeFromString(CreateDownloadUrlsRequestDto.serializer(), bodyText)
                val items = request.filePaths.map { path ->
                    PresignedUrlResponseItemDto(
                        uid = UUID.randomUUID().toString(),
                        filePath = path,
                        url = "http://localhost:$port/download?case=$caseId&path=" + URLEncoder.encode(path, Charsets.UTF_8)
                    )
                }
                respond(HttpClientProvider.json.encodeToString(HttpClientProvider.presignedUrlListSerializer, items), headers = responseJsonHeaders())
            }

            HttpMethod.Delete if path.matches(Regex("/v1/cases/[^/]+/files")) -> {
                val bodyText = req.bodyText()
                val request = json.decodeFromString(FilePathsRequestDto.serializer(), bodyText)
                deleteRequests.add(request.filePaths)
                respond("", status = HttpStatusCode.NoContent)
            }

            HttpMethod.Get if path.startsWith("/download") -> {
                val encodedPath = req.url.parameters["path"]
                val requestedPath = encodedPath?.let { URLDecoder.decode(it, Charsets.UTF_8) }
                val bytes = requestedPath?.let { downloadableFiles[it] }
                val stream = requestedPath?.let { downloadStreams[it] }
                if (stream != null) {
                    respond(
                        stream.body(),
                        headers = headersOf(
                            HttpHeaders.ContentType to listOf(ContentType.Application.OctetStream.toString()),
                            HttpHeaders.ContentLength to listOf(stream.contentLength.toString()),
                        )
                    )
                } else if (bytes != null) {
                    respond(bytes, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.OctetStream.toString()))
                } else {
                    respond("Not found", status = HttpStatusCode.NotFound)
                }
            }

            else -> respond("Not found", status = HttpStatusCode.NotFound)
        }
    }

    private suspend fun HttpRequestData.bodyBytes(): ByteArray = when (val b = body) {
        is OutgoingContent.ByteArrayContent -> b.bytes()
        is OutgoingContent.ReadChannelContent -> b.readFrom().toByteArray()
        is OutgoingContent.WriteChannelContent -> coroutineScope {
            val channel = ByteChannel()
            launch { b.writeTo(channel); channel.flushAndClose() }
            channel.toByteArray()
        }
        else -> ByteArray(0)
    }

    private fun HttpRequestData.bodyText(): String = when (val b = body) {
        is TextContent -> b.text
        is OutgoingContent.ByteArrayContent -> b.bytes().toString(Charsets.UTF_8)
        else -> ""
    }

    fun createClient(): HttpClient {
        val engine = MockEngine { request -> handler()(request) }
        return HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        }
    }

    companion object {
        fun forDownload(port: Int, fileKey: String, bytes: ByteArray): RemoteCaseApiStub =
            RemoteCaseApiStub(port, diffDownloadKeys = listOf(fileKey), downloadableFiles = mapOf(fileKey to bytes))
    }
}
