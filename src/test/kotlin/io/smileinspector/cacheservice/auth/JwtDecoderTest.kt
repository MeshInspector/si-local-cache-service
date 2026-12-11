package io.smileinspector.cacheservice.auth

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JwtDecoderTest {

    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    @Test
    fun decodesUserUidAndExp() {
        val payload = """{"sub":"user-1","exp":1893456000,"token_use":"access","client_id":"cid","iss":"https://issuer"}"""
        val jwt = "${b64("""{"alg":"RS256","kid":"k1"}""")}.${b64(payload)}.sig"

        val claims = JwtDecoder.decodeOrNull(jwt)

        assertEquals("user-1", claims?.userUid)
        assertEquals(1893456000L, claims?.exp)
    }

    @Test
    fun ignoresUnknownClaims() {
        val payload = """{"sub":"user-2","custom:role":"admin","scope":"a b"}"""
        val jwt = "${b64("{}")}.${b64(payload)}.sig"
        assertEquals("user-2", JwtDecoder.decodeOrNull(jwt)?.userUid)
    }

    @Test
    fun returnsNullOnOpaqueToken() {
        assertNull(JwtDecoder.decodeOrNull("test-access-token"))
    }

    @Test
    fun returnsNullOnGarbagePayload() {
        assertNull(JwtDecoder.decodeOrNull("aaa.!!!not-base64!!!.bbb"))
    }

    @Test
    fun returnsNullOnTwoSegmentString() {
        val header = b64("""{"alg":"RS256","kid":"k1"}""")
        val payload = b64("""{"sub":"user-3","exp":1893456000}""")
        val jwt = "$header.$payload"

        assertNull(JwtDecoder.decodeOrNull(jwt))
    }

    @Test
    fun returnsNullOnValidBase64ThatIsNotJson() {
        val jwt = "${b64("{}")}.${b64("just a plain string, not json")}.sig"

        assertNull(JwtDecoder.decodeOrNull(jwt))
    }
}
