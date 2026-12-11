package io.smileinspector.cacheservice.tls

import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Trust manager over the union of baked-in cacerts + OS system store + env overrides,
 * so OS-only roots (corporate/AV/MDM) are trusted despite GraalVM freezing cacerts.
 * Every source loads defensively; unavailable sources are skipped, never fatal.
 */
object SystemTrustManagerProvider {

    private val log = LoggerFactory.getLogger(SystemTrustManagerProvider::class.java)

    private const val ENV_EXTRA_CA = "LCS_EXTRA_CA"
    private const val ENV_TRUSTSTORE = "LCS_TRUSTSTORE"
    private const val ENV_TRUSTSTORE_PASSWORD = "LCS_TRUSTSTORE_PASSWORD"

    private val linuxBundlePaths = listOf(
        "/etc/ssl/certs/ca-certificates.crt",
        "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/ca-bundle.pem",
    )

    private val macKeychains = listOf(
        "/Library/Keychains/System.keychain",
        "/System/Library/Keychains/SystemRootCertificates.keychain",
    )

    val trustManager: X509TrustManager by lazy {
        build(System.getProperty("os.name").orEmpty(), System.getenv())
    }

    fun build(osName: String, env: Map<String, String>): X509TrustManager {
        val delegates = mutableListOf<X509TrustManager>()

        addSource("default cacerts", delegates) { listOfNotNull(defaultTrustManager()) }
        addSource("os store ($osName)", delegates) { osTrustManagers(osName) }
        addSource("env override", delegates) { envTrustManagers(env) }

        if (delegates.isEmpty()) {
            log.warn("No trust sources could be assembled; falling back to default trust manager")
            return defaultTrustManager()
                ?: error("No default X509TrustManager available from the platform")
        }
        return CompositeX509TrustManager(delegates)
    }

    private inline fun addSource(
        name: String,
        target: MutableList<X509TrustManager>,
        supplier: () -> List<X509TrustManager>,
    ) {
        try {
            val loaded = supplier()
            if (loaded.isEmpty()) {
                log.debug("Trust source '{}' contributed nothing", name)
                return
            }
            loaded.forEach { tm ->
                target += tm
                log.info("Trust source '{}' loaded {} anchors", name, tm.acceptedIssuers.size)
            }
        } catch (e: Throwable) {
            log.warn("Trust source '{}' unavailable, skipping: {}", name, e.message)
        }
    }

    private fun osTrustManagers(osName: String): List<X509TrustManager> {
        val os = osName.lowercase()
        return when {
            os.contains("win") -> listOfNotNull(keyStoreTypeTrustManager("Windows-ROOT"))
            os.contains("mac") || os.contains("darwin") -> macTrustManagers()
            os.contains("nux") || os.contains("nix") || os.contains("aix") -> listOfNotNull(linuxBundleTrustManager())
            else -> emptyList()
        }
    }

    // macOS: KeychainStore provider + best-effort export of the system keychains.
    private fun macTrustManagers(): List<X509TrustManager> {
        val managers = mutableListOf<X509TrustManager>()
        runCatching { keyStoreTypeTrustManager("KeychainStore") }
            .onSuccess { it?.let(managers::add) }
            .onFailure { log.debug("KeychainStore unavailable: {}", it.message) }

        val certs = macKeychains.flatMap { exportMacKeychainCerts(it) }
        if (certs.isNotEmpty()) {
            trustManagerFromCerts(certs)?.let(managers::add)
        }
        return managers
    }

    private fun exportMacKeychainCerts(keychain: String): List<X509Certificate> = try {
        val process = ProcessBuilder("/usr/bin/security", "find-certificate", "-a", "-p", keychain)
            .redirectErrorStream(false)
            .start()
        val pem = process.inputStream.readBytes()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            log.warn("Timed out reading macOS keychain {}", keychain)
            emptyList()
        } else {
            parsePemCertificates(ByteArrayInputStream(pem))
        }
    } catch (e: Throwable) {
        log.debug("Could not read macOS keychain {}: {}", keychain, e.message)
        emptyList()
    }

    private fun linuxBundleTrustManager(): X509TrustManager? {
        val certs = linuxBundlePaths
            .map { Path.of(it) }
            .filter { it.isRegularFile() }
            .flatMap { readPemCertificates(it) }
        return if (certs.isEmpty()) null else trustManagerFromCerts(certs)
    }

    private fun envTrustManagers(env: Map<String, String>): List<X509TrustManager> {
        val managers = mutableListOf<X509TrustManager>()

        // Isolated so a broken value for one override doesn't drop the other.
        env[ENV_EXTRA_CA]?.trim()?.takeIf { it.isNotEmpty() }?.let { pathStr ->
            runCatching {
                val certs = readPemCertificatesFromPath(Path.of(pathStr))
                if (certs.isEmpty()) {
                    log.warn("$ENV_EXTRA_CA='{}' yielded no certificates", pathStr)
                } else {
                    trustManagerFromCerts(certs)?.let(managers::add)
                }
            }.onFailure { log.warn("$ENV_EXTRA_CA='{}' could not be loaded: {}", pathStr, it.message) }
        }

        env[ENV_TRUSTSTORE]?.trim()?.takeIf { it.isNotEmpty() }?.let { pathStr ->
            runCatching {
                val password = env[ENV_TRUSTSTORE_PASSWORD]?.toCharArray()
                val store = KeyStore.getInstance(KeyStore.getDefaultType())
                Files.newInputStream(Path.of(pathStr)).use { store.load(it, password) }
                trustManagerFromKeyStore(store)?.let(managers::add)
            }.onFailure { log.warn("$ENV_TRUSTSTORE='{}' could not be loaded: {}", pathStr, it.message) }
        }

        return managers
    }

    // Platform default trust manager (baked-in cacerts).
    private fun defaultTrustManager(): X509TrustManager? =
        trustManagerFromKeyStore(null)

    private fun keyStoreTypeTrustManager(type: String): X509TrustManager? {
        val store = KeyStore.getInstance(type)
        store.load(null, null)
        return trustManagerFromKeyStore(store)
    }

    private fun trustManagerFromCerts(certs: Collection<X509Certificate>): X509TrustManager? {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null, null)
        certs.forEachIndexed { index, cert -> store.setCertificateEntry("cert-$index", cert) }
        return trustManagerFromKeyStore(store)
    }

    private fun trustManagerFromKeyStore(keyStore: KeyStore?): X509TrustManager? {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }

    private fun readPemCertificatesFromPath(path: Path): List<X509Certificate> = when {
        path.isDirectory() -> Files.list(path).use { stream ->
            stream.filter { it.isRegularFile() }.toList().flatMap { readPemCertificates(it) }
        }
        path.isRegularFile() -> readPemCertificates(path)
        else -> {
            log.warn("Trust path does not exist: {}", path)
            emptyList()
        }
    }

    private fun readPemCertificates(path: Path): List<X509Certificate> =
        Files.newInputStream(path).use { parsePemCertificates(it) }

    private fun parsePemCertificates(input: InputStream): List<X509Certificate> = try {
        CertificateFactory.getInstance("X.509")
            .generateCertificates(input)
            .filterIsInstance<X509Certificate>()
    } catch (e: Throwable) {
        log.debug("Failed to parse certificates: {}", e.message)
        emptyList()
    }
}
