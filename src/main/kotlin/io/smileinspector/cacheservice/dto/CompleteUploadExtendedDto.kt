package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CompleteUploadExtendedDto(
    val files: List<CompleteUploadFileDto>
)
