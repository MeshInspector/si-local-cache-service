package io.smileinspector.cacheservice.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.requestvalidation.*
import io.smileinspector.cacheservice.dto.*
import java.util.*

fun Application.configureValidation() {
    install(RequestValidation) {
        validate<SetAuthTokenRequestDto> { req ->
            when {
                req.accessToken.isBlank() -> ValidationResult.Invalid("accessToken must not be blank")
                req.refreshToken.isBlank() -> ValidationResult.Invalid("refreshToken must not be blank")
                req.expiresInMs <= 0 -> ValidationResult.Invalid("expiresInMs must be > 0")
                else -> ValidationResult.Valid
            }
        }
        validate<SetServiceApiKeyRequestDto> { req ->
            if (req.apiKey.isBlank()) ValidationResult.Invalid("apiKey must not be blank") else ValidationResult.Valid
        }
        validate<CreateUploadUrlsRequestDto> { req ->
            if (req.filePaths.any { it.isBlank() })
                ValidationResult.Invalid("filePaths must not contain blank items")
            else ValidationResult.Valid
        }
        validate<CompleteUploadRequestDto> { req ->
            if (req.uids.isEmpty()) return@validate ValidationResult.Invalid("uids must not be empty")
            val hasInvalid = req.uids.any { runCatching { UUID.fromString(it) }.isFailure }
            if (hasInvalid) ValidationResult.Invalid("uids must contain valid UUIDs") else ValidationResult.Valid
        }
        validate<CreateDownloadUrlsRequestDto> { req ->
            if (req.filePaths.any { it.isBlank() })
                ValidationResult.Invalid("filePaths must not contain blank items")
            else ValidationResult.Valid
        }
        validate<FilePathsRequestDto> { req ->
            when {
                req.filePaths.isEmpty() -> ValidationResult.Invalid("At least one file path is required")
                req.filePaths.any { it.isBlank() } -> ValidationResult.Invalid("filePaths must not contain blank items")
                else -> ValidationResult.Valid
            }
        }
    }
}
