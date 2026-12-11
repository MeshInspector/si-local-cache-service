package io.smileinspector.cacheservice.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.encodedPath
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.dto.CaseFileItemDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffItemDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffRequestDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffResponseDto
import io.smileinspector.cacheservice.dto.CaseFilesPageDto
import io.smileinspector.cacheservice.dto.CaseResponseDto
import io.smileinspector.cacheservice.dto.CaseListResponseDto
import io.smileinspector.cacheservice.dto.CompleteSyncRequestDto
import io.smileinspector.cacheservice.dto.CompleteSyncResponseDto
import io.smileinspector.cacheservice.dto.CompleteUploadExtendedDto
import io.smileinspector.cacheservice.dto.CompleteUploadFileDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.SyncStateResponseDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.dto.UserDto
import io.smileinspector.cacheservice.dto.LockStateDto
import io.smileinspector.cacheservice.external.TokensApi
import io.smileinspector.cacheservice.external.AuthApi
import io.smileinspector.cacheservice.tls.SystemTrustManagerProvider
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual

object HttpClientProvider {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    val json: Json by lazy {
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            serializersModule = SerializersModule {
                contextual(SetAuthTokenRequestDto.serializer())
                contextual(CreateUploadUrlsRequestDto.serializer())
                contextual(CompleteUploadExtendedDto.serializer())
                contextual(CreateDownloadUrlsRequestDto.serializer())
                contextual(FilePathsRequestDto.serializer())

                contextual(CompleteUploadFileDto.serializer())
                contextual(PresignedUrlResponseItemDto.serializer())
                contextual(CaseFileItemDto.serializer())
                contextual(CaseFilesPageDto.serializer())
                contextual(AuthTokenDto.serializer())
                contextual(CaseResponseDto.serializer())
                contextual(CaseListResponseDto.serializer())
                contextual(UserDto.serializer())

                contextual(CaseFilesDiffItemDto.serializer())
                contextual(CaseFilesDiffRequestDto.serializer())
                contextual(CaseFilesDiffResponseDto.serializer())
                contextual(CompleteSyncRequestDto.serializer())
                contextual(CompleteSyncResponseDto.serializer())
                contextual(AuthApi.RefreshRequest.serializer())
                contextual(AuthApi.TokenResponse.serializer())
                contextual(TokensApi.IssueRequest.serializer())
                contextual(TokensApi.IssueResponse.serializer())
                contextual(LockStateDto.serializer())
                contextual(SyncStateResponseDto.serializer())
                contextual(
                    ListSerializer(
                        PresignedUrlResponseItemDto.serializer()
                    )
                )
            }
        }
    }

    val presignedUrlListSerializer: KSerializer<List<PresignedUrlResponseItemDto>> =
        ListSerializer(PresignedUrlResponseItemDto.serializer())

    private val defaultClient: HttpClient by lazy {
        HttpClient(CIO) {
            install(ContentNegotiation) {
                json(json)
            }
            install(HttpTimeout) {
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 120_000 // for large file uploads/downloads
                requestTimeoutMillis = 300_000 // for complete operations
            }
            install(HttpRequestRetry) {
                maxRetries = 2
                retryOnExceptionOrServerErrors()
                exponentialDelay()
                modifyRequest { request ->
                    val reason = cause?.let { "${it::class.simpleName}: ${it.message}" } ?: "status=${response?.status}"
                    log.warn("Retry #$retryCount for ${request.method.value} ${request.url.host}${request.url.encodedPath}: $reason")
                }
            }
            engine {
                // Trust OS/operator roots on top of baked-in cacerts (see SystemTrustManagerProvider).
                https {
                    trustManager = SystemTrustManagerProvider.trustManager
                }
                endpoint {
                    connectAttempts = 1
                    connectTimeout = 15_000
                    keepAliveTime = 30_000
                    maxConnectionsPerRoute = 100
                    pipelineMaxSize = 20
                }
            }
        }
    }

    @Volatile
    private var overrideClient: HttpClient? = null

    val client: HttpClient
        get() = overrideClient ?: defaultClient

    fun useClient(client: HttpClient) {
        overrideClient = client
    }

    fun resetClient() {
        overrideClient = null
    }
}