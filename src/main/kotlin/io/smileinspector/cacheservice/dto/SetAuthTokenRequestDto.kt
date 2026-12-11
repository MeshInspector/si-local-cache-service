package io.smileinspector.cacheservice.dto

import kotlinx.serialization.Serializable

@Serializable
data class SetAuthTokenRequestDto(val accessToken: String,
                                  val refreshToken: String,
                                  val expiresInMs: Long)