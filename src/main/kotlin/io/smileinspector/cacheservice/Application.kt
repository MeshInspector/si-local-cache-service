package io.smileinspector.cacheservice

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.cio.EngineMain
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.auth.AccessTokenProvider
import io.smileinspector.cacheservice.config.AppConfig
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.logging.MDC_CASE_ID
import io.smileinspector.cacheservice.logging.WebLogService
import io.smileinspector.cacheservice.plugins.configureRouting
import io.smileinspector.cacheservice.plugins.configureScheduling
import io.smileinspector.cacheservice.plugins.configureSerialization
import io.smileinspector.cacheservice.plugins.configureValidation
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.CaseApiCachedProxy
import io.smileinspector.cacheservice.sync.RemoteTime
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import kotlinx.coroutines.launch

private val log = KtorSimpleLogger("io.smileinspector.cacheservice.Application")

fun main(args: Array<String>) {
    EngineMain.main(args)
}

fun Application.module() {
    val appConfig = AppConfig.load(environment)
    log.info(
        "Starting SmileInspector Cache Service ${BuildInfo.VERSION} " +
            "(env ${appConfig.metadata.environment}, platform ${appConfig.metadata.platform})"
    )
    install(CallLogging) {
        mdc(MDC_CASE_ID) { call -> call.parameters["caseId"] }
    }

    ServiceMode.init(environment)
    LocalFileStorage.init(environment)
    DatabaseFactory.init(environment)
    AccessTokenProvider.init(environment)
    CloudApi.init(environment)
    WebLogService.init(appConfig)
    launch { RemoteTime.init(environment) }
    CaseApiCachedProxy.init(environment)
    AsyncCaseSynchronizationManager.init(environment)
    monitor.subscribe(ApplicationStopped) { SyncBackgroundScope.shutdown() }

    configureSerialization()
    configureValidation()
    configureRouting()
    configureScheduling()
}
