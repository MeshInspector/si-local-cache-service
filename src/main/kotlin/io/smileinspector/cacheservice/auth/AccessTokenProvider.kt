package io.smileinspector.cacheservice.auth

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.date.getTimeMillis
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.external.AuthApi
import io.smileinspector.cacheservice.repository.UserSettingsRepository
import io.smileinspector.cacheservice.repository.UserTokensRepository
import io.smileinspector.cacheservice.repository.getAccessToken
import io.smileinspector.cacheservice.repository.saveAccessToken
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val SAFE_TIME_DELTA = 30_000L

object AccessTokenProvider {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val mutex = Mutex()
    private val userSettingsRepository: UserSettingsRepository = UserSettingsRepository

    private var apiBaseUrl: String = ""

    fun init(environment: ApplicationEnvironment) {
        val url = environment.config.propertyOrNull("smileinspector.apiBaseUrl")?.getString()
        require(!url.isNullOrBlank()) { "smileinspector.apiBaseUrl is required" }
        apiBaseUrl = url
        ServiceTokenProvider.init(url)
    }

    fun initForTest(apiBaseUrl: String) {
        this.apiBaseUrl = apiBaseUrl
        ServiceTokenProvider.init(apiBaseUrl)
    }

    suspend fun setInitialTokens(newAccessToken: String, newRefreshToken: String, newExpiresInMs: Long) {
        val token = AuthTokenDto(newAccessToken, newRefreshToken, getTimeMillis() + newExpiresInMs)
        if (ServiceMode.isNetwork) {
            persistUserOnly(token)
            return
        }
        persist(token)
    }

    private suspend fun persistUserOnly(token: AuthTokenDto) {
        val userUid = JwtDecoder.decodeOrNull(token.accessToken)?.userUid
        if (userUid == null) {
            log.warn("Access token is not a JWT; nothing stored in network mode")
            return
        }
        UserTokensRepository.upsert(userUid, token)
        log.info("Stored tokens for userUid=$userUid")
    }

    suspend fun persist(token: AuthTokenDto) {
        userSettingsRepository.saveAccessToken(token)
        val userUid = JwtDecoder.decodeOrNull(token.accessToken)?.userUid
        if (userUid != null) {
            UserTokensRepository.upsert(userUid, token)
            log.info("Stored tokens for userUid=$userUid")
        } else {
            log.info("Access token is not a JWT; stored global slot only")
        }
    }

    suspend fun persistForUser(userUid: String, token: AuthTokenDto) {
        UserTokensRepository.upsert(userUid, token)
        val global = userSettingsRepository.getAccessToken()
        if (global != null && JwtDecoder.decodeOrNull(global.accessToken)?.userUid == userUid) {
            userSettingsRepository.saveAccessToken(token)
        }
    }

    suspend fun hasToken(): Boolean = userSettingsRepository.getAccessToken() != null

    suspend fun getValidAccessToken(): String {
        val fromDb = userSettingsRepository.getAccessToken() ?: throw Exception("No token object found")
        val now = getTimeMillis()
        if (now < fromDb.expiresAtMs - SAFE_TIME_DELTA) {
            return fromDb.accessToken
        }
        return mutex.withLock {
            log.info("Refreshing token...")
            val current = userSettingsRepository.getAccessToken() ?: throw Exception("No token object found")
            val innerNow = getTimeMillis()
            if (innerNow < current.expiresAtMs - SAFE_TIME_DELTA) {
                return@withLock current.accessToken
            }
            val updated = refreshInternalNoLock(current)
            log.info("Token refreshed. New expiresAtMs ${updated.expiresAtMs}")
            return@withLock updated.accessToken
        }
    }

    suspend fun refreshToken(currentToken: AuthTokenDto): AuthTokenDto {
        val body = AuthApi.refresh(apiBaseUrl, currentToken.refreshToken)
        val newAccess = body.accessToken?.takeIf { it.isNotBlank() }
            ?: throw Exception("No accessToken in refresh response")
        val ttlSec = (body.expiresIn ?: 3600L).coerceAtLeast(1L)
        val newRefresh = body.refreshToken?.takeIf { it.isNotBlank() } ?: currentToken.refreshToken
        return AuthTokenDto(newAccess, newRefresh, getTimeMillis() + ttlSec * 1000)
    }

    private suspend fun refreshInternalNoLock(currentToken: AuthTokenDto): AuthTokenDto {
        val updated = refreshToken(currentToken)
        persist(updated)
        return updated
    }

    fun parseJwtExpMillis(jwt: String): Long? = JwtDecoder.decodeOrNull(jwt)?.exp?.times(1000)
}
