package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CaseFilesDiffRequestDto(
    val clientFiles: List<CaseFilesDiffItemDto>,
    val lastSyncTime: String?,
)
