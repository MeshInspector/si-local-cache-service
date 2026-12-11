package io.smileinspector.cacheservice.sync

import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.sync.SyncBackgroundScope.shutdown
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

object SyncBackgroundScope {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val handler = CoroutineExceptionHandler { _, ex ->
        log.error("Sync background task failed", ex)
    }

    @Volatile
    private var _scope: CoroutineScope = createScope()

    val scope: CoroutineScope
        get() = _scope

    private fun createScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + handler + CoroutineName("sync-scope"))

    /**
     * Recreate background scope. Needed for tests which shut down the scope via shutting down the ktor server which calls [shutdown] for the scope
     */
    fun init() {
        _scope = createScope()
    }

    fun shutdown() = _scope.cancel()
}