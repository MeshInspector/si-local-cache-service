package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class AuthTokenDto(val accessToken: String, val refreshToken: String, val expiresAtMs: Long)