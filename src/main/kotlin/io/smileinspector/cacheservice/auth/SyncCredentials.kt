package io.smileinspector.cacheservice.auth

import io.ktor.util.date.getTimeMillis
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.external.TokenRefreshRejectedException
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

interface SyncCredentials {
    val label: String
    suspend fun accessToken(): String
}

class UserSyncCredentials(private val userUid: String) : SyncCredentials {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    override val label: String = userUid

    override suspend fun accessToken(): String {
        val current = storedToken()
        if (getTimeMillis() < current.expiresAtMs - SAFE_TIME_DELTA) {
            return current.accessToken
        }
        return refreshMutexFor(userUid).withLock {
            val latest = storedToken()
            if (getTimeMillis() < latest.expiresAtMs - SAFE_TIME_DELTA) {
                return@withLock latest.accessToken
            }
            log.info("Refreshing access token for userUid=$userUid")
            val updated = try {
                AccessTokenProvider.refreshToken(latest)
            } catch (e: Exception) {
                log.warn("Refresh failed for userUid=$userUid; leaving stored tokens in place: ${e.message}")
                throw e
            }
            AccessTokenProvider.persistForUser(userUid, updated)
            updated.accessToken
        }
    }

    private suspend fun storedToken(): AuthTokenDto = UserTokensRepository.get(userUid)
        ?: throw IllegalStateException("No stored tokens for userUid=$userUid")

    companion object {
        private val refreshMutexes = ConcurrentHashMap<String, Mutex>()

        private fun refreshMutexFor(userUid: String): Mutex =
            refreshMutexes.computeIfAbsent(userUid) { Mutex() }
    }
}

object GlobalSyncCredentials : SyncCredentials {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    override val label: String = "global"

    override suspend fun accessToken(): String {
        if (ServiceMode.isNetwork) return ServiceTokenProvider.accessToken()
        if (!ServiceTokenProvider.hasApiKey()) return AccessTokenProvider.getValidAccessToken()
        if (!AccessTokenProvider.hasToken()) return ServiceTokenProvider.accessToken()
        return try {
            AccessTokenProvider.getValidAccessToken()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Global user token is unusable, continuing under the service account: ${e.message}")
            ServiceTokenProvider.accessToken()
        }
    }

    suspend fun isAvailable(): Boolean =
        if (ServiceMode.isNetwork) ServiceTokenProvider.hasApiKey()
        else AccessTokenProvider.hasToken() || ServiceTokenProvider.hasApiKey()
}

object SyncCredentialsProvider {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    suspend fun anyAvailable(): Boolean =
        GlobalSyncCredentials.isAvailable() || !UserTokensRepository.isEmpty()

    suspend fun forUserUid(userUid: String?): SyncCredentials? {
        if (userUid != null && UserTokensRepository.get(userUid) != null) return UserSyncCredentials(userUid)
        return if (GlobalSyncCredentials.isAvailable()) GlobalSyncCredentials else null
    }

    suspend fun forCase(case: CaseRecord): SyncCredentials? {
        if (ServiceMode.isNetwork) return forCaseInNetworkMode(case)
        val owner = case.ownerUserUid
        if (owner != null && UserTokensRepository.get(owner) != null) {
            return UserSyncCredentials(owner)
        }
        return if (GlobalSyncCredentials.isAvailable()) GlobalSyncCredentials else null
    }

    private suspend fun forCaseInNetworkMode(case: CaseRecord): SyncCredentials? {
        val owner = case.ownerUserUid
        if (owner != null && UserTokensRepository.get(owner) != null && isUsable(owner)) {
            return UserSyncCredentials(owner)
        }
        return if (GlobalSyncCredentials.isAvailable()) GlobalSyncCredentials else null
    }

    private suspend fun isUsable(userUid: String): Boolean =
        try {
            UserSyncCredentials(userUid).accessToken()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: TokenRefreshRejectedException) {
            log.info("Tokens of userUid=$userUid were rejected by auth-api; removing them, their cases continue under the service account")
            UserTokensRepository.delete(userUid)
            false
        } catch (e: Exception) {
            log.warn("Tokens of userUid=$userUid are unusable right now, syncing under the service account: ${e.message}")
            false
        }
}
