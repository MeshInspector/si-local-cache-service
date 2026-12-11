package io.smileinspector.cacheservice.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.UnsynchronizedAppenderBase
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.config.AppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class WebLogService : UnsynchronizedAppenderBase<ILoggingEvent>() {
    var maxQueueSize: Int = 10_000

    lateinit var queue: LinkedBlockingQueue<ILoggingEvent>
    val droppedCount = AtomicLong(0)
    val configRef = AtomicReference<Config?>(null)
    val scope = AtomicReference<CoroutineScope?>(null)

    override fun start() {
        queue = LinkedBlockingQueue(maxQueueSize)
        super.start()
    }

    override fun append(event: ILoggingEvent) {
        if (!isStarted) return
        if (!queue.offer(event)) {
            val total = droppedCount.incrementAndGet()
            // Warn on 1st drop, then every 100th, to avoid log-spam recursion.
            if (total % 100 == 1L) {
                addWarn("web-log queue full (capacity=$maxQueueSize); dropped $total events so far")
            }
        }
    }

    override fun stop() {
        super.stop()
        val s = scope.getAndSet(null) ?: return
        runBlocking {
            try {
                s.cancel()
                s.coroutineContext.job.join()
                flushAll()
            } catch (_: Throwable) {}
        }
    }

    fun configure(config: Config) {
        configRef.set(config)
        ensureLoopStarted(config.flushIntervalSec)
    }

    private fun ensureLoopStarted(flushIntervalSec: Long) {
        if (scope.get() != null) return
        val newScope = CoroutineScope(
            Dispatchers.IO + SupervisorJob() + CoroutineName("web-log-forwarder")
        )
        if (scope.compareAndSet(null, newScope)) {
            newScope.launch {
                while (isActive) {
                    delay(flushIntervalSec * 1000L)
                    try {
                        flushBatch()
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        addError("web-log flush failure", t)
                    }
                }
            }
        } else {
            newScope.cancel()
        }
    }

    private suspend fun flushBatch() = drainAndShip(DEFAULT_REQUEST_TIMEOUT)

    private suspend fun flushAll() = drainAndShip(SHUTDOWN_REQUEST_TIMEOUT, maxBatch = Int.MAX_VALUE)

    private suspend fun drainAndShip(timeout: Duration, maxBatch: Int? = null) {
        val cfg = configRef.get() ?: return
        val token = cfg.tokenProvider() ?: return
        val batch = ArrayList<ILoggingEvent>()
        queue.drainTo(batch, maxBatch ?: cfg.batchSize)
        if (batch.isEmpty()) return
        ship(cfg, batch, token, timeout)
    }

    suspend fun ship(
        cfg: Config,
        events: List<ILoggingEvent>,
        token: String,
        timeout: Duration = DEFAULT_REQUEST_TIMEOUT,
    ): Boolean {
        val items = events.map { it.toLogItem(cfg) }
        return when (val result = cfg.transport.send(items, token, timeout)) {
            TransportResult.Success -> true
            TransportResult.Unauthorized -> {
                addWarn("web-log endpoint returned 401")
                false
            }
            is TransportResult.Failure -> {
                addWarn("web-log send failed: ${result.reason}")
                false
            }
        }
    }

    data class Config(
        val transport: LogTransport,
        val tokenProvider: suspend () -> String?,
        val serviceName: String,
        val serviceVersion: String,
        val envName: String,
        val platform: String,
        val batchSize: Int = 20,
        val flushIntervalSec: Long = 10,
    )

    companion object {
        private val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(15)
        private val SHUTDOWN_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(2)

        fun isoTimestamp(epochMillis: Long): String =
            Instant.fromEpochMilliseconds(epochMillis).toString()

        fun levelName(level: Level): String = when (level.toInt()) {
            Level.TRACE_INT -> "TRACE"
            Level.DEBUG_INT -> "DEBUG"
            Level.INFO_INT -> "INFO"
            Level.WARN_INT -> "WARN"
            Level.ERROR_INT -> "ERROR"
            else -> "INFO"
        }

        fun buildMessage(event: ILoggingEvent): String {
            val msg = event.formattedMessage.orEmpty()
            val ex = event.throwableProxy ?: return msg
            return msg + "\n" + ThrowableProxyUtil.asString(ex)
        }

        fun ILoggingEvent.toLogItem(cfg: Config): LogItem = LogItem(
            timestamp = isoTimestamp(timeStamp),
            logLevel = levelName(level),
            serviceName = cfg.serviceName,
            serviceVersion = cfg.serviceVersion,
            platform = cfg.platform,
            environment = cfg.envName,
            message = buildMessage(this),
            customFields = mdcPropertyMap?.takeIf { it.isNotEmpty() },
        )

        fun init(appConfig: AppConfig) {
            if (!appConfig.webLog.enabled) return
            val url = appConfig.apiBaseUrl.trimEnd('/') + "/" + appConfig.webLog.path.trimStart('/')

            try {
                configureLoggingServices(Config(
                    transport = HttpLogTransport(url),
                    tokenProvider = ::accessToken,
                    serviceName = appConfig.metadata.serviceName,
                    serviceVersion = appConfig.metadata.serviceVersion,
                    envName = appConfig.metadata.environment,
                    platform = appConfig.metadata.platform,
                    batchSize = appConfig.webLog.batchSize,
                    flushIntervalSec = appConfig.webLog.flushIntervalSec,
                ))
            } catch (t: Throwable) {
                System.err.println("[WebLogService.init] failed to configure log forwarder; logs will only go to STDOUT")
                t.printStackTrace(System.err)
            }
        }

        suspend fun accessToken(): String? =
            try {
                if (GlobalSyncCredentials.isAvailable()) GlobalSyncCredentials.accessToken() else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }

        private fun configureLoggingServices(config: Config) {
            val ctx = LoggerFactory.getILoggerFactory() as LoggerContext
            ctx.loggerList.asSequence()
                .flatMap { it.iteratorForAppenders().asSequence() }
                .filterIsInstance<WebLogService>()
                .forEach { it.configure(config) }
        }
    }
}
