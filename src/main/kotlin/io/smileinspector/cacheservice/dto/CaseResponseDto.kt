package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable
import kotlinx.datetime.Instant

@Serializable
data class CaseResponseDto(
    val code: String,
    val doctorFirstName: String? = null,
    val doctorLastName: String? = null,
    val patientFirstName: String,
    val patientLastName: String,
    val externalId: String? = null,
    val description: String? = null,
    val caseName: String? = null,
    val status: String? = null,
    val isLocked: Boolean,
    val lockedByUid: String? = null,
    val lockedAt: Instant? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
)