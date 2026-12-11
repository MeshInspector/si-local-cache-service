package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class PresignedUrlResponseItemDto(
    val uid: String,
    val filePath: String,
    val url: String,
)
