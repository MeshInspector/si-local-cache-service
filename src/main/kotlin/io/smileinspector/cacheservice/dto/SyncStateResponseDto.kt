package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class SyncStateResponseDto(
    val syncReferenceTime: String // ISO 8601 format
)
