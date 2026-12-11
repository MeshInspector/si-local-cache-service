package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CompleteSyncRequestDto(
    val serverUpdated: Boolean,
)