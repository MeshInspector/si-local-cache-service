package io.smileinspector.cacheservice.repository.entity

import io.smileinspector.cacheservice.model.CaseSyncStatus
import java.time.LocalDateTime

data class CaseRecord(
    val caseId: String,
    val name: String,
    var lastSyncTime: String?,
    var status: CaseSyncStatus,
    var localModifiedAt: LocalDateTime? = null,
    var attempts: Long = 0L,
    var isSyncingLocally: Boolean = false,
    var ownerUserUid: String? = null,
    var lastTouchedAt: LocalDateTime? = null,
)