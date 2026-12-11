package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class UICaseFileItemDto(
    val uid: String,
    val key: String,
    val caseId: String,
    val checksum: String? = null,
    val fileSize: Long? = null,
    val fileUpdatedAt: String,
)