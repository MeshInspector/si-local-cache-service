package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CreateDownloadUrlsRequestDto(
    val filePaths: List<String>
)
