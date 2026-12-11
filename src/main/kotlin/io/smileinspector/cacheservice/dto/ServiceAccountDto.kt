package io.smileinspector.cacheservice.dto

import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable

@Serializable
data class SetServiceApiKeyRequestDto(val apiKey: String)

@Serializable
data class ServiceAccountStatusDto(
    val mode: String,
    val configured: Boolean,
    val canSetApiKey: Boolean,
    val serviceUserUid: String? = null,
    val accountUid: String? = null,
    val tokenExpiration: Instant? = null,
    val lastError: String? = null,
)
