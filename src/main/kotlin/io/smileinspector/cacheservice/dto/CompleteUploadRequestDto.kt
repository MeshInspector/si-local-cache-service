package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CompleteUploadRequestDto(
    val uids: List<String>
)
