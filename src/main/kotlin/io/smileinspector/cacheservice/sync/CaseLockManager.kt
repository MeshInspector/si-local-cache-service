package io.smileinspector.cacheservice.sync

import io.smileinspector.cacheservice.logging.MDC_CASE_ID
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.MDC
import java.util.concurrent.ConcurrentHashMap

object CaseLockManager {
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun getMutex(caseCode: String): Mutex =
        locks.computeIfAbsent(caseCode) { Mutex() }

    suspend fun <T> withCaseLock(
        caseCode: String,
        block: suspend () -> T
    ): T {
        val mdcWithCase = (MDC.getCopyOfContextMap() ?: emptyMap()) + (MDC_CASE_ID to caseCode)
        return withContext(MDCContext(mdcWithCase)) {
            getMutex(caseCode).withLock { block() }
        }
    }
}
