package io.smileinspector.cacheservice.plugins

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.dto.CaseFileItemDto
import io.smileinspector.cacheservice.dto.CaseFolderResponseDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffItemDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffRequestDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffResponseDto
import io.smileinspector.cacheservice.dto.CaseFilesPageDto
import io.smileinspector.cacheservice.dto.CaseResponseDto
import io.smileinspector.cacheservice.dto.CompleteSyncRequestDto
import io.smileinspector.cacheservice.dto.CompleteSyncResponseDto
import io.smileinspector.cacheservice.dto.CompleteUploadRequestDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CurrentJwtTokenInfo
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.SyncStateResponseDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.dto.UICaseFileItemDto
import io.smileinspector.cacheservice.dto.UICaseItemDto
import io.smileinspector.cacheservice.dto.LockStateDto
import io.smileinspector.cacheservice.dto.ServiceAccountStatusDto
import io.smileinspector.cacheservice.dto.SetServiceApiKeyRequestDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual

fun Application.configureSerialization(
    json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        serializersModule = SerializersModule {
            contextual(SetAuthTokenRequestDto.serializer())
            contextual(CreateUploadUrlsRequestDto.serializer())
            contextual(CompleteUploadRequestDto.serializer())
            contextual(CreateDownloadUrlsRequestDto.serializer())
            contextual(FilePathsRequestDto.serializer())

            contextual(PresignedUrlResponseItemDto.serializer())
            contextual(CaseFileItemDto.serializer())
            contextual(CaseFolderResponseDto.serializer())
            contextual(CaseFilesPageDto.serializer())
            contextual(AuthTokenDto.serializer())
            contextual(CaseResponseDto.serializer())

            contextual(CaseFilesDiffItemDto.serializer())
            contextual(CaseFilesDiffRequestDto.serializer())
            contextual(CaseFilesDiffResponseDto.serializer())
            contextual(CompleteSyncRequestDto.serializer())
            contextual(CompleteSyncResponseDto.serializer())
            contextual(CurrentJwtTokenInfo.serializer())
            contextual(UICaseItemDto.serializer())
            contextual(UICaseFileItemDto.serializer())
            contextual(LockStateDto.serializer())
            contextual(SyncStateResponseDto.serializer())
            contextual(SetServiceApiKeyRequestDto.serializer())
            contextual(ServiceAccountStatusDto.serializer())
        }
    }
) {
    install(ContentNegotiation) { json(json) }
}