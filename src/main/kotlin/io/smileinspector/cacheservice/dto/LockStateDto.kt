package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class LockStateDto(
    val caseCode: String,
    val isLocked: Boolean = false,
    val canBeUnlocked: Boolean = false,
    val isAlreadyLockedByCurrentUser: Boolean = false,
    val isSyncing: Boolean = false,
    val isSyncedByCurrentUser: Boolean = false,
    val canSyncingBeInterrupted: Boolean = false,
    val canBeModified: Boolean = true,
)
