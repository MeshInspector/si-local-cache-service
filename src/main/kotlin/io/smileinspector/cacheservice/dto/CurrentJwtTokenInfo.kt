package io.smileinspector.cacheservice.dto

import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable

@Serializable
class CurrentJwtTokenInfo(
    val firstName: String,
    val lastName: String,
    val email: String,
    val accountUid: String? = null,
    val accountName: String? = null,
    val uid: String? = null,
    val tokenExpiration: Instant? = null,
)
