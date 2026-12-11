package io.smileinspector.cacheservice.config

import io.ktor.server.application.ApplicationEnvironment
import io.smileinspector.cacheservice.BuildInfo

data class AppConfig(
    val apiBaseUrl: String,
    val metadata: Metadata,
    val webLog: WebLog,
) {
    data class Metadata(
        val serviceName: String,
        val serviceVersion: String,
        val environment: String,
        val platform: String,
    )

    data class WebLog(
        val enabled: Boolean,
        val path: String,
        val batchSize: Int,
        val flushIntervalSec: Long,
    )

    companion object {
        fun load(env: ApplicationEnvironment): AppConfig {
            val config = env.config
            return AppConfig(
                apiBaseUrl = config.requiredString("smileinspector.apiBaseUrl"),
                metadata = Metadata(
                    serviceName = config.string("app.metadata.service-name", default = "lcs"),
                    serviceVersion = BuildInfo.VERSION,
                    environment = config.string("app.metadata.environment", default = "local"),
                    platform = config.string("app.metadata.platform", default = "desktop"),
                ),
                webLog = WebLog(
                    enabled = config.boolean("io.smileinspector.cacheservice.webLog.enabled", default = false),
                    path = config.string("io.smileinspector.cacheservice.webLog.path", default = "/v1/logs"),
                    batchSize = config.int("io.smileinspector.cacheservice.webLog.batchSize", default = 20),
                    flushIntervalSec = config.long("io.smileinspector.cacheservice.webLog.flushIntervalSec", default = 10L),
                ),
            )
        }
    }
}
