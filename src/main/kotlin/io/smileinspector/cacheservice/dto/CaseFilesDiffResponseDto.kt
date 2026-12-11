package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable
import kotlinx.datetime.Instant

@Serializable
data class CaseFilesDiffResponseDto(
    val upload: List<String>,
    val download: List<String>,
    val deleteLocal: List<String>,
    val deleteRemote: List<String>,
    val pending: List<String> = emptyList(),
    val syncReferenceTime: Instant // ISO 8601
)
