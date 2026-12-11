package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class FilePathsRequestDto(
    val filePaths: Set<String>,
)