package io.smileinspector.cacheservice.dto

import io.smileinspector.cacheservice.model.CaseSyncStatus
import kotlinx.serialization.Serializable

@Serializable
data class UICaseItemDto(
    val caseId: String,
    val name: String,
    val lastSyncTime: String?,
    val status: CaseSyncStatus,
    val localModifiedAt: String?,
    val filesCount: Long,
    val attempts: Long,
    val ownerUserUid: String?,
)