package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class CompleteUploadFileDto(val uid: String, val fileSize: Long, val checksum: String)