package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class UserDto(
    val firstName: String,
    val lastName: String,
    val email: String,
    val accountUid: String? = null,
    val accountName: String? = null,
    val username: String,
    val disabled: Boolean = false,
    val systemUser: Boolean = false,
    val uid: String? = null,
)
