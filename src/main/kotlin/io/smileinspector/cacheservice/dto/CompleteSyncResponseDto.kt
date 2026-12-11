package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CompleteSyncResponseDto(
    val syncTime: String,
)
