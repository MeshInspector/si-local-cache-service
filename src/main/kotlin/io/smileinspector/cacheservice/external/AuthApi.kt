package io.smileinspector.cacheservice.external

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.serialization.Serializable

class TokenRefreshRejectedException(message: String) : IllegalStateException(message)

object AuthApi {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    @Serializable
    data class RefreshRequest(val refreshToken: String)

    @Serializable
    data class TokenResponse(
        val accessToken: String? = null,
        val refreshToken: String? = null,
        val expiresIn: Long? = null
    )

    suspend fun refresh(apiBaseUrl: String, refreshToken: String): TokenResponse {
        val url = "$apiBaseUrl/v1/auth/refresh"
        log.info("Refreshing access token via $url")

        val response = HttpClientProvider.client.post(url) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            setBody(RefreshRequest(refreshToken))
        }

        if (response.status != HttpStatusCode.OK) {
            val body = response.bodyAsText()
            val message = "Token refresh failed ${response.status}. Body: $body"
            if (response.status.value in 400..499) throw TokenRefreshRejectedException(message)
            throw IllegalStateException(message)
        }
        return response.body()
    }
}
