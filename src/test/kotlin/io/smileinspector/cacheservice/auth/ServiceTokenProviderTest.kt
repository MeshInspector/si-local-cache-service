package io.smileinspector.cacheservice.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.content.TextContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.external.ApiKeyRejectedException
import io.smileinspector.cacheservice.http.HttpClientProvider
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServiceTokenProviderTest {
    private val issueCalls = AtomicInteger(0)
    private val requestBodies = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setup() {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        ServiceTokenProvider.resetForTest()
        ServiceTokenProvider.init("https://api.test")
    }

    @AfterTest
    fun tearDown() {
        HttpClientProvider.resetClient()
        ServiceTokenProvider.resetForTest()
    }

    private fun tokensApi(lifetimeMs: Long = 7_200_000L, accepted: Set<String> = setOf("key-GOOD")) {
        val engine = MockEngine { request ->
            val body = (request.body as TextContent).text
            requestBodies.add(body)
            val apiKey = Json.parseToJsonElement(body).jsonObject["apiKey"]!!.jsonPrimitive.content
            if (apiKey !in accepted) {
                return@MockEngine respond("""{"message":"API key not found"}""", status = HttpStatusCode.Unauthorized)
            }
            val n = issueCalls.incrementAndGet()
            val expireAt = System.currentTimeMillis() + lifetimeMs
            respond(
                """{"token":"pt-$n","accountUid":"acc-1","serviceUserUid":"svc-1","expireAt":$expireAt}""",
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        HttpClientProvider.useClient(HttpClient(engine) { install(ContentNegotiation) { json(HttpClientProvider.json) } })
    }

    @Test
    fun acceptedKeyIsStoredAndItsTokenServed() = runBlocking {
        tokensApi()

        val state = ServiceTokenProvider.configure("  key-GOOD ")

        assertTrue(state.configured)
        assertEquals("svc-1", state.serviceUserUid)
        assertTrue(ServiceTokenProvider.hasApiKey())
        assertEquals("pt-1", ServiceTokenProvider.accessToken())
        val sent = Json.parseToJsonElement(requestBodies.first()).jsonObject
        assertEquals("key-GOOD", sent["apiKey"]!!.jsonPrimitive.content, "the key must be sent trimmed")
        assertEquals(7_200L, sent["ttlSeconds"]!!.jsonPrimitive.long)
        assertEquals(ServiceTokenProvider.PERMISSIONS, sent["permissions"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun rejectedKeyIsNotStored() = runBlocking {
        tokensApi()

        assertFailsWith<ApiKeyRejectedException> { ServiceTokenProvider.configure("key-BAD") }

        assertFalse(ServiceTokenProvider.hasApiKey())
        assertFalse(ServiceTokenProvider.state().configured)
    }

    @Test
    fun freshTokenIsReusedAndOnlyOneIssueRunsForParallelCallers() = runBlocking {
        tokensApi()
        ServiceTokenProvider.configure("key-GOOD")
        ServiceTokenProvider.resetForTest()

        val tokens = (1..5).map { async { ServiceTokenProvider.accessToken() } }.awaitAll()

        assertTrue(tokens.all { it == "pt-2" })
        assertEquals(2, issueCalls.get(), "one issue to verify the key, one more after the cache was dropped")
    }

    @Test
    fun tokenCloseToExpiryIsRenewed() = runBlocking {
        tokensApi(lifetimeMs = 30_000L)
        ServiceTokenProvider.configure("key-GOOD")

        assertEquals("pt-2", ServiceTokenProvider.accessToken())
        assertEquals("pt-3", ServiceTokenProvider.accessToken())
    }

    @Test
    fun accessTokenFailsWithoutKey() = runBlocking {
        tokensApi()

        assertFailsWith<IllegalStateException> { ServiceTokenProvider.accessToken() }
        assertFalse(ServiceTokenProvider.hasApiKey())
        assertNull(ServiceTokenProvider.state().serviceUserUid)
    }

    @Test
    fun keyRevokedAfterConfigurationShowsUpAsLastError() = runBlocking {
        tokensApi(accepted = setOf("key-GOOD"))
        ServiceTokenProvider.configure("key-GOOD")
        ServiceTokenProvider.resetForTest()
        tokensApi(accepted = emptySet())

        assertFailsWith<ApiKeyRejectedException> { ServiceTokenProvider.accessToken() }

        val state = ServiceTokenProvider.state()
        assertTrue(state.configured)
        assertTrue(state.lastError!!.contains("401"))
    }
}
