package io.smileinspector.cacheservice.testutil

import java.util.Base64

object JwtTestFactory {
    private fun b64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun signedAccessToken(userUid: String): String {
        val header = """{"alg":"RS256","kid":"test-kid"}"""
        val expiresAtSec = System.currentTimeMillis() / 1000 + 3600
        val payload = """{"sub":"$userUid","exp":$expiresAtSec}"""
        return "${b64(header.toByteArray())}.${b64(payload.toByteArray())}.sig"
    }
}
