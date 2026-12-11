package io.smileinspector.cacheservice.tls

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** Trusts a chain if any delegate trusts it; accepted issuers is their deduped union. */
class CompositeX509TrustManager(
    private val delegates: List<X509TrustManager>,
) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        checkTrusted { it.checkClientTrusted(chain, authType) }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        checkTrusted { it.checkServerTrusted(chain, authType) }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        delegates.flatMap { it.acceptedIssuers.asList() }.distinct().toTypedArray()

    private inline fun checkTrusted(check: (X509TrustManager) -> Unit) {
        var lastError: CertificateException? = null
        for (delegate in delegates) {
            try {
                check(delegate)
                return
            } catch (e: CertificateException) {
                lastError = e
            }
        }
        throw lastError ?: CertificateException("No trust managers available to validate the certificate chain")
    }
}
