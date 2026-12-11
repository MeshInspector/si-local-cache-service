package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CaseListResponseDto(
    val items: List<CaseResponseDto>,
    val data: List<CaseResponseDto>,
    val totalCount: Long,
    val totalPages: Int,
    val pageNumber: Int,
    val hasNext: Boolean,
    val hasPrev: Boolean,
)
