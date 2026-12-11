package io.smileinspector.cacheservice.sync

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.external.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

object RemoteTime {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val INIT_RETRY_DELAY = 30.seconds
    private val OFFSET_CHANGE_LOG_THRESHOLD = 1.seconds

    @Volatile
    private var offset: Duration? = null

    suspend fun init(environment: ApplicationEnvironment, retryDelay: Duration = INIT_RETRY_DELAY) {
        log.info("RemoteTime.init() - fetching server time...")
        while (offset == null) {
            val failure = fetchAndCalibrate()
            if (failure != null) {
                log.warn("Failed to fetch server time: $failure. Using local time, retrying in $retryDelay")
                delay(retryDelay)
            }
        }
    }

    // Kept separate from init(): GraalVM 21+35 native-image fails to parse a suspend call inside catch
    // of a try that also wraps a suspend call ("mismatch in rethrowException flag").
    private suspend fun fetchAndCalibrate(): Exception? =
        try {
            val requestStartedAt = Clock.System.now()
            val syncStateResponse = CloudApi.getSyncState(SyncCredentialsProvider.forUserUid(null))
            calibrate(Instant.parse(syncStateResponse.syncReferenceTime), requestStartedAt, Clock.System.now())
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }

    fun calibrate(serverTime: Instant, requestStartedAt: Instant, responseReceivedAt: Instant) {
        val localTimeAtServer = requestStartedAt + (responseReceivedAt - requestStartedAt) / 2
        val newOffset = serverTime - localTimeAtServer
        val previous = offset
        offset = newOffset
        if (previous == null || (newOffset - previous).absoluteValue >= OFFSET_CHANGE_LOG_THRESHOLD) {
            log.info("RemoteTime synchronized: server is ahead of local clock by $newOffset (was $previous)")
        }
    }

    internal fun reset() {
        offset = null
    }

    fun now(): Instant = Clock.System.now() + (offset ?: Duration.ZERO)
}
