package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CaseFileItemDto(
    val uid: String,
    val key: String,
    val status: String,
    val caseCode: String,
    val createdAt: String,
    val updatedAt: String,
)
