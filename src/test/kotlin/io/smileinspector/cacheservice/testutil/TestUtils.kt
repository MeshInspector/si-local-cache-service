package io.smileinspector.cacheservice.testutil

import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.ApplicationTestBuilder
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import kotlinx.serialization.json.Json
import java.net.URI
import kotlin.io.path.createTempDirectory
import java.nio.file.Path

object TestUtils {
    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

    val defaultAuth: SetAuthTokenRequestDto = SetAuthTokenRequestDto(
        accessToken = "test-access-token",
        refreshToken = "test-refresh-token",
        expiresInMs = 60_000L
    )

    fun testConfig(
        remotePort: Int,
        host: String = "localhost",
        localPort: Int = 8081,
        schedulingEnabled: Boolean = true,
        mode: String? = null,
    ): MapApplicationConfig =
        MapApplicationConfig(
            "smileinspector.apiBaseUrl" to "http://localhost:$remotePort",
            "io.smileinspector.cacheservice.host" to host,
            "ktor.deployment.port" to localPort.toString(),
            "io.smileinspector.cacheservice.scheduling.enabled" to schedulingEnabled.toString(),
        ).apply {
            if (mode != null) put("io.smileinspector.cacheservice.mode", mode)
        }

    fun createJsonClient(builder: ApplicationTestBuilder, json: Json = this.json): HttpClient =
        builder.createClient {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                json(json)
            }
        }

    suspend fun setAuthTokens(client: HttpClient, auth: SetAuthTokenRequestDto = defaultAuth): HttpResponse =
        client.post("/auth/token") {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            setBody(auth)
        }

    fun setTempHomeDir(prefix: String = "lcs-home-"): Path {
        val tempHome = createTempDirectory(prefix)
        System.setProperty("user.home", tempHome.toAbsolutePath().toString())
        return tempHome
    }

    fun localPathFromUrl(url: String): String {
        val uri = URI(url)
        return buildString {
            append(uri.rawPath)
            if (uri.rawQuery != null) append('?').append(uri.rawQuery)
        }
    }
}