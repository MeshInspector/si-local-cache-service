package io.smileinspector.cacheservice.config

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger

enum class LcsMode(val configValue: String) {
    LOCAL("local"),
    NETWORK("network"),
}

object ServiceMode {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private const val CONFIG_KEY = "io.smileinspector.cacheservice.mode"

    @Volatile
    var current: LcsMode = LcsMode.LOCAL

    val isNetwork: Boolean
        get() = current == LcsMode.NETWORK

    fun init(environment: ApplicationEnvironment) {
        current = parse(environment.config.stringOrNull(CONFIG_KEY))
        log.info("LCS mode: $current")
    }

    internal fun parse(value: String?): LcsMode {
        val normalized = value?.trim()?.lowercase()
        if (normalized.isNullOrEmpty()) return LcsMode.LOCAL
        return LcsMode.entries.firstOrNull { it.configValue == normalized }
            ?: error("Unknown $CONFIG_KEY '$value': expected one of ${LcsMode.entries.map { it.configValue }}")
    }
}
