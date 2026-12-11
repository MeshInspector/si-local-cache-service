package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable
import kotlinx.datetime.Instant

@Serializable
data class CaseFilesDiffItemDto(
    val key: String,
    val fileSize: Long?,
    val checksum: String?,
    val fileUpdatedAt: Instant,
)
