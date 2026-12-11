package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.dto.AuthTokenDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.transactions.transaction

suspend fun UserSettingsRepository.saveAccessToken(accessToken: AuthTokenDto): Int = withContext(Dispatchers.IO) {
    return@withContext transaction {
        var updated = upsert("accessToken", accessToken.accessToken)
        updated += upsert("refreshToken", accessToken.refreshToken)
        updated += upsert("expiresAtMs", accessToken.expiresAtMs.toString())
        return@transaction updated
    }
}

suspend fun UserSettingsRepository.getAccessToken(): AuthTokenDto? = withContext(Dispatchers.IO) {
    transaction {
        val accessToken = retrieve("accessToken")
        val refreshToken = retrieve("refreshToken")
        val expiresAtMsStr = retrieve("expiresAtMs")
        val expiresAtMs = expiresAtMsStr?.toLongOrNull() ?: return@transaction null

        if (accessToken.isNullOrEmpty() || refreshToken.isNullOrEmpty()) {
            return@transaction null
        }
        return@transaction AuthTokenDto(accessToken, refreshToken, expiresAtMs)
    }
}