package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CreateUploadUrlsRequestDto(
    val filePaths: List<String>
)
