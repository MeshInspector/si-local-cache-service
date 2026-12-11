package io.smileinspector.cacheservice.tls

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertTrue

class SystemTrustManagerProviderTest {

    /** Materialise the bundled fixture into a real filesystem file (env override reads from disk). */
    private fun fixtureFile(): Path {
        val bytes = javaClass.getResourceAsStream("/tls/test-root-ca.pem")!!.readBytes()
        val file = Files.createTempFile("lcs-test-root-ca", ".pem")
        file.writeBytes(bytes)
        return file
    }

    private fun hasTestRootCa(tm: javax.net.ssl.X509TrustManager): Boolean =
        tm.acceptedIssuers.any { it.subjectX500Principal.name.contains("LCS Test Root CA") }

    @Test
    fun `env override PEM file is added to accepted issuers`() {
        val tm = SystemTrustManagerProvider.build(
            osName = "Linux",
            env = mapOf("LCS_EXTRA_CA" to fixtureFile().toString()),
        )

        assertTrue(hasTestRootCa(tm), "Extra CA from LCS_EXTRA_CA file should be trusted")
    }

    @Test
    fun `env override PEM directory is added to accepted issuers`() {
        val dir = Files.createTempDirectory("lcs-ca-dir")
        fixtureFile().copyTo(dir.resolve("root.pem"))

        val tm = SystemTrustManagerProvider.build(
            osName = "Linux",
            env = mapOf("LCS_EXTRA_CA" to dir.toString()),
        )

        assertTrue(hasTestRootCa(tm), "Extra CA from LCS_EXTRA_CA directory should be trusted")
    }

    @Test
    fun `a broken truststore override does not drop a working extra CA`() {
        val tm = SystemTrustManagerProvider.build(
            osName = "Linux",
            env = mapOf(
                "LCS_EXTRA_CA" to fixtureFile().toString(),
                "LCS_TRUSTSTORE" to "/no/such/truststore.jks",
            ),
        )

        assertTrue(hasTestRootCa(tm), "Valid LCS_EXTRA_CA must survive a broken LCS_TRUSTSTORE")
    }

    @Test
    fun `baked cacerts are always included`() {
        val tm = SystemTrustManagerProvider.build(osName = "Linux", env = emptyMap())

        assertTrue(tm.acceptedIssuers.isNotEmpty(), "Default cacerts trust anchors should be present")
    }

    @Test
    fun `windows source failure on non-windows host does not throw and keeps defaults`() {
        // On a non-Windows CI/dev host the Windows-ROOT source cannot load; build must
        // still succeed and retain the default cacerts anchors.
        val tm = SystemTrustManagerProvider.build(osName = "Windows 11", env = emptyMap())

        assertTrue(tm.acceptedIssuers.isNotEmpty())
    }
}
