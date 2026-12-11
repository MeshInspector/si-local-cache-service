package io.smileinspector.cacheservice.logging

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.serialization.Serializable
import java.time.Duration

@Serializable
data class LogItem(
    val timestamp: String,
    val logLevel: String,
    val serviceName: String,
    val serviceVersion: String,
    val platform: String,
    val environment: String,
    val message: String,
    val customFields: Map<String, String>? = null,
)

@Serializable
data class LogBatch(val items: List<LogItem>)

sealed class TransportResult {
    object Success : TransportResult()
    object Unauthorized : TransportResult()
    data class Failure(val reason: String) : TransportResult()
}

interface LogTransport {
    suspend fun send(items: List<LogItem>, token: String, requestTimeout: Duration): TransportResult
}

class HttpLogTransport(
    private val endpoint: String,
    private val httpClient: HttpClient = HttpClientProvider.client,
) : LogTransport {

    override suspend fun send(items: List<LogItem>, token: String, requestTimeout: Duration): TransportResult {
        val payload = encodeBatch(items)
        return try {
            val response: HttpResponse = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                bearerAuth(token)
                setBody(payload)
                timeout { requestTimeoutMillis = requestTimeout.toMillis() }
            }
            when {
                response.status.isSuccess() -> TransportResult.Success
                response.status == HttpStatusCode.Unauthorized -> TransportResult.Unauthorized
                else -> TransportResult.Failure("status ${response.status.value}")
            }
        } catch (t: Throwable) {
            TransportResult.Failure("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    companion object {
        fun encodeBatch(items: List<LogItem>): ByteArray =
            HttpClientProvider.json.encodeToString(LogBatch(items)).toByteArray(Charsets.UTF_8)
    }
}
