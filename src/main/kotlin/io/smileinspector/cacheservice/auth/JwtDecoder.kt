package io.smileinspector.cacheservice.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

@Serializable
data class JwtClaims(
    @SerialName("sub") val userUid: String? = null,
    val exp: Long? = null,
)

object JwtDecoder {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun decodeOrNull(jwt: String): JwtClaims? {
        return try {
            val parts = jwt.split('.')
            if (parts.size < 3) return null
            val decoded = String(Base64.getUrlDecoder().decode(parts[1]))
            json.decodeFromString(JwtClaims.serializer(), decoded)
        } catch (_: Throwable) {
            null
        }
    }
}
