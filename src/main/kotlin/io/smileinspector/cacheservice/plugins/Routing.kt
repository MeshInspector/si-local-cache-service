package io.smileinspector.cacheservice.plugins

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.requestvalidation.RequestValidationException
import io.ktor.server.request.receive
import io.ktor.server.request.receiveStream
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.auth.AccessTokenProvider
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.auth.ServiceTokenProvider
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.auth.callerUserUid
import io.smileinspector.cacheservice.dto.CaseFolderResponseDto
import io.smileinspector.cacheservice.dto.CompleteUploadRequestDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CurrentJwtTokenInfo
import io.smileinspector.cacheservice.dto.FilePathsRequestDto
import io.smileinspector.cacheservice.dto.ServiceAccountStatusDto
import io.smileinspector.cacheservice.dto.SetAuthTokenRequestDto
import io.smileinspector.cacheservice.dto.SetServiceApiKeyRequestDto
import io.smileinspector.cacheservice.config.ServiceMode
import io.smileinspector.cacheservice.external.ApiKeyRejectedException
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.repository.FilesRepository
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.sync.AppStatusService
import io.smileinspector.cacheservice.sync.CaseApiCachedProxy
import kotlinx.datetime.Instant
import java.util.UUID

fun Application.configureRouting() {
    val log = KtorSimpleLogger(this.javaClass.simpleName)

    routing {
        staticResources("/", "static", index = "index.html")

        get("/") {
            call.respondRedirect("/index.html")
        }

        get("/system/cases") {
            try {
                val result = AppStatusService.getAllLocalCases()
                call.respond(HttpStatusCode.OK, result)
            } catch (e: Exception) {
                log.error("Error getting system cases", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        get("/system/cases/{caseId}/files") {
            try {
                val caseId = call.parameters["caseId"] ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val result = AppStatusService.getAllLocalFiles(caseId)
                call.respond(HttpStatusCode.OK, result)
            } catch (e: Exception) {
                log.error("Error getting files for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/system/cases/{caseId}/folder") {
            try {
                val caseId = call.parameters["caseId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val path = CaseApiCachedProxy.getCaseFolder(caseId)
                    ?: return@post call.respond(HttpStatusCode.NotFound, "Case not found: $caseId")
                call.respond(HttpStatusCode.OK, CaseFolderResponseDto(path))
            } catch (e: Exception) {
                log.error("Error getting local folder of case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        get("/system/current-user") {
            try {
                val creds = SyncCredentialsProvider.forUserUid(call.callerUserUid()) ?: GlobalSyncCredentials
                val currentToken = creds.accessToken()
                if (currentToken.isNotEmpty()) {
                    val expiryAtMs = AccessTokenProvider.parseJwtExpMillis(currentToken)
                        ?: ServiceTokenProvider.expiresAtMsOf(currentToken)
                    val currentUser = CloudApi.getCurrentUser(creds)
                    call.respond(HttpStatusCode.OK, CurrentJwtTokenInfo(
                        firstName = currentUser.firstName,
                        lastName = currentUser.lastName,
                        email = currentUser.email,
                        accountUid = currentUser.accountUid,
                        accountName = currentUser.accountName,
                        tokenExpiration = Instant.fromEpochMilliseconds(expiryAtMs ?: 0),
                        uid = currentUser.uid,
                    ))
                } else {
                    call.respond(HttpStatusCode.Unauthorized, "No valid access token found")
                }
            } catch (e: Exception) {
                log.error("Error getting current user", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        get("/system/service-account") {
            try {
                call.respond(HttpStatusCode.OK, serviceAccountStatus())
            } catch (e: Exception) {
                log.error("Error getting service account status", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/system/service-account") {
            try {
                val request = call.receive<SetServiceApiKeyRequestDto>()
                ServiceTokenProvider.configure(request.apiKey)
                call.respond(HttpStatusCode.OK, serviceAccountStatus())
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: ApiKeyRejectedException) {
                call.respond(HttpStatusCode.BadRequest, "The API key was rejected (HTTP ${e.status})")
            } catch (e: Exception) {
                log.error("Error configuring the service account", e)
                call.respond(HttpStatusCode.BadGateway, "Could not verify the API key: ${e.message}")
            }
        }

        post("/system/service-account/delete") {
            try {
                ServiceTokenProvider.clear()
                call.respond(HttpStatusCode.OK, serviceAccountStatus())
            } catch (e: Exception) {
                log.error("Error removing the service account", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/auth/token") {
            try {
                val request = call.receive<SetAuthTokenRequestDto>()
                AccessTokenProvider.setInitialTokens(
                    request.accessToken,
                    request.refreshToken,
                    request.expiresInMs
                )
                call.respond(HttpStatusCode.OK)
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: Exception) {
                log.error("Error setting auth token", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/v1/cases/{caseId}/uploads/presigned-urls") {
            try {
                val caseId = call.parameters["caseId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val request = call.receive<CreateUploadUrlsRequestDto>()
                val apiResp = CaseApiCachedProxy.createUploadPresignedUrls(caseId, request, call.callerUserUid(), call.fileBaseUrl())
                call.respond(HttpStatusCode.OK, apiResp)
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: Exception) {
                log.error("Error creating upload presigned URLs for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        get("/v1/cases/{caseId}/files/{fileUid}") {
            try {
                val caseId = call.parameters["caseId"] ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val fileUidStr = call.parameters["fileUid"] ?: return@get call.respond(HttpStatusCode.BadRequest, "Invalid file UID")
                val fileUid = try { UUID.fromString(fileUidStr) } catch (_: Exception) {
                    return@get call.respond(HttpStatusCode.BadRequest, "Invalid file UID")
                }
                val file = LocalFileStorage.getFileByUid(caseId, fileUid)
                if (file.exists()) {
                    call.respondOutputStream(contentType = ContentType.Application.OctetStream) {
                        LocalFileStorage.readFileToStream(file, this)
                    }
                } else {
                    call.respond(HttpStatusCode.NotFound, "File not found")
                }
            } catch (e: Exception) {
                log.error("Error reading file uid=${call.parameters["fileUid"]} for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        put("/v1/cases/{caseId}/files/{fileUid}") {
            try {
                val caseId = call.parameters["caseId"] ?: return@put call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val fileUidStr = call.parameters["fileUid"] ?: return@put call.respond(HttpStatusCode.BadRequest, "Invalid file UID")
                val fileUid = UUID.fromString(fileUidStr)
                val record = FilesRepository.findByCaseIdAndUid(caseId, fileUid)
                    ?: return@put call.respond(HttpStatusCode.NotFound, "File record not found for uid=$fileUidStr")
                val fileInfo = LocalFileStorage.saveFileFromStream(caseId, record.key, call.receiveStream())
                CaseApiCachedProxy.upsertFileInDb(caseId, record.key, fileInfo)
                call.respond(HttpStatusCode.Created, "File saved: ${record.key}")
            } catch (e: Exception) {
                log.error("Error saving the file uid=${call.parameters["fileUid"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/v1/cases/{caseId}/uploads/complete") {
            try {
                val caseId = call.parameters["caseId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val request = call.receive<CompleteUploadRequestDto>()
                CaseApiCachedProxy.completeUpload(caseId, request, call.callerUserUid())
                call.respond(HttpStatusCode.NoContent)
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: Exception) {
                log.error("Error completing upload for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        post("/v1/cases/{caseId}/files/download-url") {
            try {
                val caseId = call.parameters["caseId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val request = call.receive<CreateDownloadUrlsRequestDto>()
                val apiResp = CaseApiCachedProxy.getDownloadUrls(caseId, request, call.callerUserUid(), call.fileBaseUrl())
                call.respond(HttpStatusCode.OK, apiResp)
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: Exception) {
                log.error("Error generating download URLs for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }

        delete("/v1/cases/{caseId}/files") {
            try {
                val caseId = call.parameters["caseId"] ?: return@delete call.respond(HttpStatusCode.BadRequest, "Invalid case ID")
                val request = call.receive<FilePathsRequestDto>()
                val paths = request.filePaths.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                CaseApiCachedProxy.deleteFiles(caseId, paths, call.callerUserUid())
                call.respond(HttpStatusCode.NoContent)
            } catch (e: RequestValidationException) {
                call.respond(HttpStatusCode.BadRequest, e.reasons.joinToString())
            } catch (e: Exception) {
                log.error("Error deleting files for case ${call.parameters["caseId"]}", e)
                call.respond(HttpStatusCode.InternalServerError, "Internal server error")
            }
        }
    }
}

private fun ApplicationCall.fileBaseUrl(): String? =
    if (ServiceMode.isNetwork) "${request.origin.scheme}://${request.host()}:${request.port()}" else null

private suspend fun serviceAccountStatus(): ServiceAccountStatusDto {
    val state = ServiceTokenProvider.state()
    return ServiceAccountStatusDto(
        mode = ServiceMode.current.configValue,
        configured = state.configured,
        canSetApiKey = !state.configured && (ServiceMode.isNetwork || !AccessTokenProvider.hasToken()),
        serviceUserUid = state.serviceUserUid,
        accountUid = state.accountUid,
        tokenExpiration = state.tokenExpiresAtMs?.let { Instant.fromEpochMilliseconds(it) },
        lastError = state.lastError,
    )
}
