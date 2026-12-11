package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CaseFolderResponseDto(
    val path: String,
)
