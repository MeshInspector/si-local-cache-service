package io.smileinspector.cacheservice.config

import io.ktor.server.config.ApplicationConfig

fun ApplicationConfig.stringOrNull(key: String): String? =
    propertyOrNull(key)?.getString()

fun ApplicationConfig.string(key: String, default: String): String =
    stringOrNull(key) ?: default

fun ApplicationConfig.requiredString(key: String): String =
    stringOrNull(key) ?: error("Missing required config: $key")

fun ApplicationConfig.int(key: String, default: Int): Int =
    stringOrNull(key)?.toIntOrNull() ?: default

fun ApplicationConfig.long(key: String, default: Long): Long =
    stringOrNull(key)?.toLongOrNull() ?: default

fun ApplicationConfig.boolean(key: String, default: Boolean): Boolean =
    stringOrNull(key)?.toBooleanStrictOrNull() ?: default
