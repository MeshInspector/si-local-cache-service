package io.smileinspector.cacheservice.auth

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall

fun ApplicationCall.callerUserUid(): String? {
    val bearer = request.headers[HttpHeaders.Authorization]
        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring(7)
        ?.trim()
        ?: return null
    return JwtDecoder.decodeOrNull(bearer)?.userUid
}
