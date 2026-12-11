package io.smileinspector.cacheservice.repository.entity

import java.util.UUID

data class FileRecord(
    val uid: UUID,
    val key: String,
    val caseId: String,
    val checksum: String? = null,
    val fileSize: Long? = null,
    val fileUpdatedAt: String // Should come from the server
)