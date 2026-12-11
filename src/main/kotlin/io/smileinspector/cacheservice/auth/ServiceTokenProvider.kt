package io.smileinspector.cacheservice.auth

import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.external.TokensApi
import io.smileinspector.cacheservice.repository.UserSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ServiceAccountState(
    val configured: Boolean,
    val serviceUserUid: String?,
    val accountUid: String?,
    val tokenExpiresAtMs: Long?,
    val lastError: String?,
)

object ServiceTokenProvider {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private const val API_KEY_SETTING = "serviceApiKey"
    private const val TOKEN_TTL_SECONDS = 7_200L

    // tokens-api returns the same token again while it has more than a minute left
    // (user-token-reuse-threshold-ms), so renewing any earlier would get the old token back on every call
    private const val RENEW_BEFORE_EXPIRY_MS = 45_000L

    val PERMISSIONS = listOf("cms_cases_read", "cms_cases_write", "view_all_account_cases")

    private data class IssuedToken(
        val apiKey: String,
        val token: String,
        val expiresAtMs: Long,
        val serviceUserUid: String?,
        val accountUid: String?,
    ) {
        fun isFreshFor(key: String): Boolean =
            apiKey == key && System.currentTimeMillis() < expiresAtMs - RENEW_BEFORE_EXPIRY_MS
    }

    private val mutex = Mutex()
    private var apiBaseUrl: String = ""

    @Volatile
    private var issued: IssuedToken? = null

    @Volatile
    private var lastError: String? = null

    fun init(apiBaseUrl: String) {
        this.apiBaseUrl = apiBaseUrl
    }

    fun resetForTest() {
        issued = null
        lastError = null
    }

    suspend fun hasApiKey(): Boolean = storedApiKey() != null

    suspend fun accessToken(): String {
        val apiKey = storedApiKey() ?: throw IllegalStateException("No API key is configured for the service account")
        issued?.takeIf { it.isFreshFor(apiKey) }?.let { return it.token }
        return mutex.withLock {
            issued?.takeIf { it.isFreshFor(apiKey) }?.let { return@withLock it.token }
            issue(apiKey, rememberError = true).token
        }
    }

    suspend fun configure(apiKey: String): ServiceAccountState {
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "apiKey must not be blank" }
        mutex.withLock {
            issue(key, rememberError = false)
            UserSettingsRepository.set(API_KEY_SETTING, key)
        }
        log.info("Service account API key configured")
        return state()
    }

    suspend fun clear() {
        mutex.withLock {
            UserSettingsRepository.delete(API_KEY_SETTING)
            issued = null
            lastError = null
        }
        log.info("Service account API key removed")
    }

    suspend fun state(): ServiceAccountState {
        val apiKey = storedApiKey()
        val current = issued?.takeIf { apiKey != null && it.apiKey == apiKey }
        return ServiceAccountState(
            configured = apiKey != null,
            serviceUserUid = current?.serviceUserUid,
            accountUid = current?.accountUid,
            tokenExpiresAtMs = current?.expiresAtMs,
            lastError = if (apiKey != null) lastError else null,
        )
    }

    fun expiresAtMsOf(token: String): Long? = issued?.takeIf { it.token == token }?.expiresAtMs

    private suspend fun storedApiKey(): String? =
        UserSettingsRepository.get(API_KEY_SETTING)?.takeIf { it.isNotBlank() }

    private suspend fun issue(apiKey: String, rememberError: Boolean): IssuedToken {
        try {
            val requestedAt = System.currentTimeMillis()
            val response = TokensApi.issue(apiBaseUrl, apiKey, PERMISSIONS, TOKEN_TTL_SECONDS)
            val token = IssuedToken(
                apiKey = apiKey,
                token = response.token,
                expiresAtMs = response.expireAt ?: (requestedAt + TOKEN_TTL_SECONDS * 1000),
                serviceUserUid = response.serviceUserUid,
                accountUid = response.accountUid,
            )
            issued = token
            lastError = null
            log.info("Service token issued for service user ${token.serviceUserUid}, expiresAtMs=${token.expiresAtMs}")
            return token
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Failed to issue a service token: ${e.message}")
            if (rememberError) lastError = e.message
            throw e
        }
    }
}
