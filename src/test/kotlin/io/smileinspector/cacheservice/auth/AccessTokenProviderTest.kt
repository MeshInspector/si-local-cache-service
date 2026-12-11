package io.smileinspector.cacheservice.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.http.HttpClientProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AccessTokenProviderTest {

    @AfterTest
    fun tearDown() {
        HttpClientProvider.resetClient()
    }

    private fun useEngine(engine: MockEngine) {
        HttpClientProvider.useClient(HttpClient(engine) {
            install(ContentNegotiation) { json(HttpClientProvider.json) }
        })
    }

    @Test
    fun refreshGoesThroughTheAuthApiOfTheConfiguredBackend() = runBlocking {
        var captured: HttpRequestData? = null
        useEngine(MockEngine { request ->
            captured = request
            respond(
                """{"accessToken":"new-access","refreshToken":"refresh-next","expiresIn":300}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.dev.example.com")

        val refreshed = AccessTokenProvider.refreshToken(AuthTokenDto("old-access", "old-refresh", 0))

        assertEquals("new-access", refreshed.accessToken)
        assertEquals("refresh-next", refreshed.refreshToken)
        assertEquals(HttpMethod.Post, captured?.method)
        assertEquals("https://api.dev.example.com/v1/auth/refresh", captured?.url.toString())
        val body = Json.parseToJsonElement((captured?.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
        assertEquals("old-refresh", body.jsonObject["refreshToken"]?.jsonPrimitive?.content)
    }

    @Test
    fun refreshKeepsTheOldRefreshTokenWhenNoNewOneIsIssued() = runBlocking {
        useEngine(MockEngine { _ ->
            respond(
                """{"accessToken":"new-access","expiresIn":300}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.dev.example.com")

        val refreshed = AccessTokenProvider.refreshToken(AuthTokenDto("old-access", "old-refresh", 0))

        assertEquals("old-refresh", refreshed.refreshToken)
    }

    @Test
    fun rejectedRefreshTokenFails() {
        useEngine(MockEngine { _ ->
            respond(
                """{"message": "Invalid refresh token"}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        })
        AccessTokenProvider.initForTest(apiBaseUrl = "https://api.dev.example.com")

        assertFailsWith<IllegalStateException> {
            runBlocking { AccessTokenProvider.refreshToken(AuthTokenDto("old-access", "dead-refresh", 0)) }
        }
    }
}
