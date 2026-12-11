package io.smileinspector.cacheservice.external

import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.serialization.Serializable

class ApiKeyRejectedException(val status: Int, message: String) : IllegalStateException(message)

object TokensApi {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    @Serializable
    data class IssueRequest(
        val apiKey: String,
        val permissions: List<String>,
        val ttlSeconds: Long,
    )

    @Serializable
    data class IssueResponse(
        val token: String,
        val accountUid: String? = null,
        val serviceUserUid: String? = null,
        val expireAt: Long? = null,
    )

    suspend fun issue(apiBaseUrl: String, apiKey: String, permissions: List<String>, ttlSeconds: Long): IssueResponse {
        val url = "$apiBaseUrl/v1/tokens/issue"
        log.info("Issuing a service token via $url")
        val response = HttpClientProvider.client.post(url) {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            setBody(IssueRequest(apiKey, permissions, ttlSeconds))
        }
        if (response.status.isSuccess()) return response.body()
        val text = response.bodyAsText()
        val message = "Service token issue failed ${response.status}. Body: $text"
        if (response.status.value in 400..499) throw ApiKeyRejectedException(response.status.value, message)
        throw IllegalStateException(message)
    }
}
