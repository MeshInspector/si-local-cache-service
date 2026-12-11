package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CaseFilesPageDto(
    val data: List<CaseFileItemDto>,
    val totalCount: Int,
    val totalPages: Int,
    val pageNumber: Int,
    val hasNext: Boolean,
    val hasPrev: Boolean,
)
