package io.smileinspector.cacheservice.tls

import io.mockk.mockk
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CompositeX509TrustManagerTest {

    private fun delegate(
        accept: Boolean,
        issuers: Array<X509Certificate> = emptyArray(),
    ): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (!accept) throw CertificateException("rejected")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (!accept) throw CertificateException("rejected")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = issuers
    }

    private val chain = arrayOf(mockk<X509Certificate>())

    @Test
    fun `trusts server chain when any delegate trusts it`() {
        val tm = CompositeX509TrustManager(listOf(delegate(accept = false), delegate(accept = true)))

        // Does not throw
        tm.checkServerTrusted(chain, "RSA")
    }

    @Test
    fun `rejects server chain when all delegates reject it`() {
        val tm = CompositeX509TrustManager(listOf(delegate(accept = false), delegate(accept = false)))

        assertFailsWith<CertificateException> { tm.checkServerTrusted(chain, "RSA") }
    }

    @Test
    fun `rejects when there are no delegates`() {
        val tm = CompositeX509TrustManager(emptyList())

        assertFailsWith<CertificateException> { tm.checkServerTrusted(chain, "RSA") }
    }

    @Test
    fun `accepted issuers is the de-duplicated union of all delegates`() {
        val certA = mockk<X509Certificate>()
        val certB = mockk<X509Certificate>()

        val tm = CompositeX509TrustManager(
            listOf(
                delegate(accept = true, issuers = arrayOf(certA)),
                delegate(accept = true, issuers = arrayOf(certA, certB)),
            ),
        )

        val issuers = tm.acceptedIssuers.toList()
        assertEquals(2, issuers.size)
        assertTrue(issuers.containsAll(listOf(certA, certB)))
    }
}
