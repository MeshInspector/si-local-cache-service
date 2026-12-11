package io.smileinspector.cacheservice.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.MonitoringEvent
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.CronScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

val SchedulingPlugin = createApplicationPlugin(name = "SchedulingPlugin") {
    val app = application
    val schedulingEnabled = app.environment.config
        .propertyOrNull("io.smileinspector.cacheservice.scheduling.enabled")
        ?.getString()?.toBoolean() ?: true
    if (!schedulingEnabled) {
        app.log.info("Scheduling: all cron jobs are DISABLED by config")
        return@createApplicationPlugin
    }

    val parentJob = SupervisorJob()
    val scope = CoroutineScope(parentJob + Dispatchers.Default)
    val preloadEnabled = app.environment.config
        .propertyOrNull("io.smileinspector.cacheservice.preload.enabled")
        ?.getString()?.toBoolean() ?: false
    val cleanupEnabled = app.environment.config
        .propertyOrNull("io.smileinspector.cacheservice.cleanup.enabled")
        ?.getString()?.toBoolean() ?: true

    val scheduler = CronScheduler(scope).apply {
        if (preloadEnabled) {
            schedule("Pull cases updated within the last N days", "0 5/10 * * * *") {
                app.log.info("Pulling last N cases job has started")
                AsyncCaseSynchronizationManager.pullUpLastCases()
            }
        } else {
            app.log.info("Scheduling: preload 'pull last N days' job is DISABLED by config")
        }
        if (cleanupEnabled) {
            schedule("Remove old cases job", "0 */10 * * * *") {
                app.log.info("Removing old cases job has started")
                AsyncCaseSynchronizationManager.deleteStaleCases()
            }
        } else {
            app.log.info("Scheduling: 'remove old cases' job is DISABLED by config")
        }
        schedule("Sync next case job", "*/10 * * * * *") {
            AsyncCaseSynchronizationManager.findNextCaseAndSync()
        }
    }

    on(MonitoringEvent(ApplicationStopping)) {
        parentJob.cancel()
    }
}

fun Application.configureScheduling() {
    install(SchedulingPlugin)
}