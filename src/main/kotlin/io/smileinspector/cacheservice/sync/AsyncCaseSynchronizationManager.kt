package io.smileinspector.cacheservice.sync

import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.ByteReadChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.utils.io.CancellationException
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.auth.SyncCredentials
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.dto.CaseFilesDiffItemDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffRequestDto
import io.smileinspector.cacheservice.dto.CaseFilesDiffResponseDto
import io.smileinspector.cacheservice.dto.CompleteUploadExtendedDto
import io.smileinspector.cacheservice.dto.CompleteUploadFileDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.http.HttpClientProvider
import io.smileinspector.cacheservice.logging.MDC_CASE_ID
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.FilesRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.entity.FileRecord
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.storage.LocalFileStorage.createAndGetLocalDirectory
import kotlinx.coroutines.*
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import java.time.Duration
import java.time.LocalDateTime
import java.io.IOException
import java.io.InputStream
import java.util.UUID

object AsyncCaseSynchronizationManager {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val filesRepository = FilesRepository
    private val caseRepository = CasesRepository
    private lateinit var basePath: String
    private var fileTransferRequestTimeoutMs: Long = 600_000
    private var fileTransferSocketTimeoutMs: Long = 180_000
    private var syncLastDays: Int = 10
    private var preloadLastCount: Int = 10
    private var reserveLastDays: Int = 10
    private const val DEFAULT_MAX_CACHE_SIZE_MB = 10240L // 10 GB
    private const val DEFAULT_TRANSFER_PROGRESS_LOG_INTERVAL_MS = 10_000L
    private var transferProgressLogIntervalMs: Long = DEFAULT_TRANSFER_PROGRESS_LOG_INTERVAL_MS
    private var maxCacheSizeBytes: Long = DEFAULT_MAX_CACHE_SIZE_MB * 1024 * 1024 // 10 GB = 10 737 418 240 bytes
    private var diffCalcMaxAttempts: Int = 3
    private var maxParallelNetworkOperations: Int = 3
    private lateinit var networkOperationsSemaphore: Semaphore
    private val MIN_KEEP_AFTER_USE: Duration = Duration.ofDays(1)
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Default + job)

    fun init(env: ApplicationEnvironment) {
        basePath = createAndGetLocalDirectory()
        val config = env.config
        fileTransferRequestTimeoutMs = config.propertyOrNull("io.smileinspector.cacheservice.fileTransferRequestTimeoutMillis")
            ?.getString()?.toLongOrNull() ?: fileTransferRequestTimeoutMs
        fileTransferSocketTimeoutMs = config.propertyOrNull("io.smileinspector.cacheservice.fileTransferSocketTimeoutMillis")
            ?.getString()?.toLongOrNull() ?: fileTransferSocketTimeoutMs
        transferProgressLogIntervalMs = config.propertyOrNull("io.smileinspector.cacheservice.transferProgressLogIntervalMillis")
            ?.getString()?.toLongOrNull() ?: DEFAULT_TRANSFER_PROGRESS_LOG_INTERVAL_MS
        syncLastDays = config.propertyOrNull("io.smileinspector.cacheservice.preload.syncLastDays")
            ?.getString()?.toIntOrNull() ?: syncLastDays
        preloadLastCount = config.propertyOrNull("io.smileinspector.cacheservice.preload.lastCount")
            ?.getString()?.toIntOrNull() ?: preloadLastCount
        reserveLastDays = config.propertyOrNull("io.smileinspector.cacheservice.cleanup.reserveLastDays")
            ?.getString()?.toIntOrNull() ?: reserveLastDays
        val preloadEnabled = config.propertyOrNull("io.smileinspector.cacheservice.preload.enabled")
            ?.getString()?.toBoolean() ?: false
        require(!preloadEnabled || syncLastDays <= reserveLastDays) {
            "preload.syncLastDays ($syncLastDays) must not exceed cleanup.reserveLastDays ($reserveLastDays): " +
                "a preloaded case nobody opens would be deleted by cleanup and preloaded again in a loop"
        }
        maxCacheSizeBytes = config.propertyOrNull("io.smileinspector.cacheservice.cleanup.maxCacheSizeMb")
            ?.getString()?.toLongOrNull()?.let { it * 1024 * 1024 } ?: (DEFAULT_MAX_CACHE_SIZE_MB * 1024 * 1024)
        diffCalcMaxAttempts = config.propertyOrNull("io.smileinspector.cacheservice.diffCalcMaxAttempts")
            ?.getString()?.toIntOrNull() ?: diffCalcMaxAttempts
        maxParallelNetworkOperations = config.propertyOrNull("io.smileinspector.cacheservice.maxParallelNetworkOperations")
            ?.getString()?.toIntOrNull() ?: maxParallelNetworkOperations
        networkOperationsSemaphore = Semaphore(maxParallelNetworkOperations)

        log.info(
            "AsyncCaseSynchronizationManager initialized: basePath='$basePath', fileTransferRequestTimeoutMs=$fileTransferRequestTimeoutMs, fileTransferSocketTimeoutMs=$fileTransferSocketTimeoutMs, syncLastDays=$syncLastDays, preloadLastCount=$preloadLastCount, reserveLastDays=$reserveLastDays, maxCacheSizeBytes=$maxCacheSizeBytes"
        )
    }

    suspend fun findNextCaseAndSync() {
        if (!SyncCredentialsProvider.anyAvailable()) {
            log.info("No stored credentials; skipping sync tick")
            return
        }
        log.info("Looking for next case and sync...")
        val caseRecord = caseRepository.selectNextCaseForSynchronization()
        if (caseRecord == null) {
            log.info("No cases found for synchronization at the moment")
            return
        }
        val creds = SyncCredentialsProvider.forCase(caseRecord)
        if (creds == null) {
            log.info("No credentials for case ${caseRecord.caseId}; releasing claim")
            caseRepository.releaseClaim(caseRecord.caseId)
            return
        }
        log.info("found case ${caseRecord.caseId} for synchronization under ${creds.label}")
        syncCaseUnderLock(caseRecord.caseId, creds) // Not in background, since we don't want to have overlaps between jobs
    }

    fun syncCaseInBackground(caseId: String, creds: SyncCredentials) {
        log.info("Scheduling background sync for case $caseId")
        runBackground(scope) {
            withContext(MDCContext(mapOf(MDC_CASE_ID to caseId))) {
                log.info("Started background sync for case $caseId")
                syncCaseUnderLock(caseId, creds)
                log.info("Finished background sync for case $caseId")
            }
        }
    }

    suspend fun syncCaseUnderLock(caseId: String, creds: SyncCredentials) {
        CaseLockManager.withCaseLock(caseId) {
            try {
                log.info("Acquired sync lock for case $caseId")
                log.info("Fetching diff with remote for case $caseId ...")
                val diff = getDiffWithRemoteCase(caseId, creds)
                log.info(
                    "Diff for case $caseId: download=${diff.download.size}, upload=${diff.upload.size}, deleteLocal=${diff.deleteLocal.size}, deleteRemote=${diff.deleteRemote.size}, pending=${diff.pending.size}"
                )
                syncCase(caseId, diff, creds)

            } catch (e: Exception) {
                log.error("Failed to sync case $caseId", e)
                caseRepository.updateStatus(caseId, CaseSyncStatus.ERROR, null)
            }
            log.info("Released sync lock for case $caseId")
        }
    }

    suspend fun syncCaseDownloadUnderLock(caseId: String, filePaths: List<String>, creds: SyncCredentials) {
        CaseLockManager.withCaseLock(caseId) {
            try {
                log.info("Acquired sync lock for case $caseId")
                log.info("Fetching diff with remote for case $caseId ...")
                val diff = getDiffWithRemoteCase(caseId, creds)
                val partialDiff = diff.copy(
                    download = diff.download.filter { filePaths.contains(it) },
                    upload = emptyList(),
                    deleteLocal = emptyList(),
                    deleteRemote = emptyList(),
                    syncReferenceTime = diff.syncReferenceTime
                )
                log.info(
                    "Diff for case $caseId: download=${diff.download.size}, upload=${diff.upload.size}, deleteLocal=${diff.deleteLocal.size}, deleteRemote=${diff.deleteRemote.size}, pending=${diff.pending.size}"
                )
                partialSyncCase(caseId, partialDiff, creds)
                syncCaseInBackground(caseId, creds) // instantly run in the background to process remaining files
            } catch (e: Exception) {
                log.error("Failed to sync case $caseId", e)
                caseRepository.updateStatus(caseId, CaseSyncStatus.ERROR, null)
            }
            log.info("Released sync lock for case $caseId")
        }
    }

    private fun runBackground(scope: CoroutineScope, task: suspend CoroutineScope.() -> Unit): Job =
        scope.launch(SupervisorJob(scope.coroutineContext[Job])) {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.error("Error while executing background task", t)
            }
        }

    suspend fun getDiffWithRemoteCase(caseId: String, creds: SyncCredentials): CaseFilesDiffResponseDto {
        repeat(diffCalcMaxAttempts) { attempt ->
            val case = caseRepository.findByCode(caseId)
            val files = filesRepository.findByCaseId(caseId)
            val request = CaseFilesDiffRequestDto(
                clientFiles = files.map {  CaseFilesDiffItemDto( it.key, it.fileSize, it.checksum, Instant.parse(it.fileUpdatedAt))  },
                lastSyncTime = case?.lastSyncTime
            )
            log.info(
                "Building diff request for case $caseId: clientFiles=${request.clientFiles.size}, lastSyncTime=${request.lastSyncTime}"
            )
            val started = Clock.System.now()
            val response = CloudApi.diffCases(creds, caseId, request)
            val received = Clock.System.now()
            RemoteTime.calibrate(response.syncReferenceTime, started, received)
            val elapsed = (received - started).inWholeMilliseconds
            log.info(
                "Received diff for case $caseId in ${elapsed}ms: download=${response.download.size}, upload=${response.upload.size}, deleteLocal=${response.deleteLocal.size}, deleteRemote=${response.deleteRemote.size}, pending=${response.pending.size}"
            )

            val filesAfterDiffCall = filesRepository.findByCaseId(caseId)
            if (files.size == filesAfterDiffCall.size && files.toSet() == filesAfterDiffCall.toSet()) {
                return response
            }

            log.info(
                "Files changed in DB during diff call for case $caseId: before=${files.size}, after=${filesAfterDiffCall.size}. Attempt $attempt Retrying..."
            )
        }
        throw IllegalStateException("Failed to get stable diff for case $caseId after $diffCalcMaxAttempts attempts. Will rely on further full syncs.")
    }

    private suspend fun syncCase(caseId: String, diff: CaseFilesDiffResponseDto, creds: SyncCredentials) {
        log.info("Syncing case $caseId in local cache with remote server...")

        if (!diff.isSyncRequired()) {
            log.info("No sync required for case $caseId. Marking as INSYNC")
            caseRepository.updateStatus(caseId, CaseSyncStatus.INSYNC, diff.syncReferenceTime)
            return
        }
        val case = getOrCreateCase(caseId, creds)
        withRemoteSync(case, creds) {
            log.info("Acquired remote sync for case $case")
            caseRepository.updateStatus(case.caseId, CaseSyncStatus.INPROGRESS)
            log.info(
                "Starting file sync for case ${case.caseId}: download=${diff.download.size}, upload=${diff.upload.size}, deleteLocal=${diff.deleteLocal.size}, deleteRemote=${diff.deleteRemote.size}"
            )
            val allUploaded = syncCaseFiles(case.caseId, diff, creds)
            val finalStatus =
                if (diff.isTherePendingFiles() || !allUploaded) CaseSyncStatus.NOTSYNC else CaseSyncStatus.INSYNC

            caseRepository.updateStatus(case.caseId, finalStatus, diff.syncReferenceTime)
            log.info("Exiting remote sync for case $case")
            log.info("Case ${case.caseId} sync finished with status $finalStatus at ${diff.syncReferenceTime}")
        }
    }

    private suspend fun partialSyncCase(caseId: String, diff: CaseFilesDiffResponseDto, creds: SyncCredentials) {
        log.info("Syncing case $caseId in local cache with remote server...")
        if (!diff.isSyncRequired()) {
            log.info("No sync required for case $caseId. Marking as NOTSYNC for further full sync")
            caseRepository.updateStatus(caseId, CaseSyncStatus.NOTSYNC, diff.syncReferenceTime)
            return
        }
        val case = getOrCreateCase(caseId, creds)
        withRemoteSync(case, creds) {
            log.info("Acquired remote sync for case $case")
            caseRepository.updateStatus(case.caseId, CaseSyncStatus.INPROGRESS, null)
            log.info(
                "Starting partial file sync for case ${case.caseId}: download=${diff.download.size}, upload=${diff.upload.size}, deleteLocal=${diff.deleteLocal.size}, deleteRemote=${diff.deleteRemote.size}"
            )
            syncCaseFiles(case.caseId, diff, creds)
            caseRepository.updateStatus(case.caseId, CaseSyncStatus.NOTSYNC, diff.syncReferenceTime)
            log.info("Exiting remote sync for case $case")
            log.info("Case ${case.caseId} partial sync finished with status ${CaseSyncStatus.NOTSYNC}")
        }
    }

    private suspend fun getOrCreateCase(caseId: String, creds: SyncCredentials): CaseRecord {
        caseRepository.findByCode(caseId)?.let { return it }

        val dto = CloudApi.getCase(creds, caseId)
        val record = CaseRecord(
            caseId = dto.code,
            name = dto.caseName ?: "Case ${dto.code}",
            lastSyncTime = null,
            status = CaseSyncStatus.INPROGRESS
        )
        caseRepository.upsert(record)
        return record
    }

    private suspend inline fun <T> withRemoteSync(
        case: CaseRecord,
        creds: SyncCredentials,
        crossinline block: suspend () -> T
    ): T {
        val deferred = SyncBackgroundScope.scope.async(CoroutineName("task-${UUID.randomUUID()}")) {
            // Important: Following code is optimized in working with CloudApi locks by minimizing the number of calls. Consider fetching lock state first to improve readability
            val lockState = CloudApi.startSync(creds, case.caseId) // throws if already syncing by another user
            log.info("Cloud lock acquired for case ${case.caseId}: $lockState")
            return@async try {
                // Race condition on acquiring is not important here since the following call would be failed on the server side anyway in case of the races
                if ((lockState.isSyncedByCurrentUser && !case.isSyncingLocally)) { // already syncing by the current user on another client
                    log.info("Case ${case.caseId} is already syncing by current user on the other server. aborting sync. lockState=$lockState, isSyncingLocally=${case.isSyncingLocally}")
                    throw IllegalStateException("Case ${case.caseId} is already syncing")
                }
                log.info("Acquiring local sync lock for case ${case.caseId}")
                CasesRepository.acquireLocalSyncLock(case.caseId)
                log.info("Acquired local sync lock for case ${case.caseId}")
                block()
            } catch (t: Throwable) {
                log.error("syncCase failed for case ${case.caseId}", t)
                throw t
            } finally {
                withContext(NonCancellable) {
                    log.info("Releasing local sync lock for case ${case.caseId}")
                    CasesRepository.releaseLocalSyncLock(case.caseId)
                    log.info("Stopping cloud sync for case ${case.caseId}")
                    CloudApi.stopSync(creds, case.caseId)
                }
            }
        }
        return deferred.await() // Wait as much as we can, but if API fails outside, we continue syncing and unlock remote lock in finally block
    }

    private suspend fun syncCaseFiles(caseId: String, diffResponseDto: CaseFilesDiffResponseDto, creds: SyncCredentials): Boolean =
        supervisorScope {
            log.info(
                "syncCaseFiles start for case $caseId: download=${diffResponseDto.download.size}, upload=${diffResponseDto.upload.size}, deleteLocal=${diffResponseDto.deleteLocal.size}, deleteRemote=${diffResponseDto.deleteRemote.size}"
            )
            val upload = async { runCatching { syncUpload(caseId, diffResponseDto.upload, creds) } }
            val results = listOf(
                async { runCatching { syncDownload(caseId, diffResponseDto.download, diffResponseDto.syncReferenceTime, creds) } },
                upload,
                async { runCatching { syncDeleteLocal(caseId, diffResponseDto.deleteLocal) } },
                async { runCatching { syncDeleteRemote(caseId, diffResponseDto.deleteRemote, creds) } },
            ).awaitAll()

            val failures = results.filter { it.isFailure }
            if (failures.isNotEmpty()) {
                failures.forEach { log.error("syncCase step failed", it.exceptionOrNull()) }
                error("One or more sync steps failed for $caseId")
            }
            log.info("syncCaseFiles completed successfully for case $caseId")
            upload.await().getOrDefault(false)
        }

    private suspend fun syncDownload(caseId: String, filesToDownload: List<String>, remoteTime: Instant, creds: SyncCredentials) {
        if (filesToDownload.isEmpty()) {
            log.info("No files to download for case $caseId; skipping remote call")
            return
        }

        val presigned = CloudApi.getDownloadUrls(creds, caseId, CreateDownloadUrlsRequestDto(filePaths = filesToDownload))
        log.info("Got ${presigned.size} presigned download URLs for case $caseId")

        val case = caseRepository.findByCode(caseId) ?: throw Exception("Failed to retrieve case $caseId")
        val localFilesInDb = filesRepository.findByCaseIdAndKeys(case.caseId, presigned.map { it.filePath })
        val mapKeysToFiles = localFilesInDb.associateBy { it.key }

        coroutineScope {
            presigned.map { item ->
                async {
                    networkOperationsSemaphore.withPermit {
                        downloadAndSaveFile(caseId, remoteTime, item, case, mapKeysToFiles)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun downloadAndSaveFile(
        caseId: String,
        remoteTime: Instant,
        item: PresignedUrlResponseItemDto,
        case: CaseRecord,
        mapKeysToFiles: Map<String, FileRecord>
    ) {
        try {
            val started = System.currentTimeMillis()
            log.info("Downloading '${item.filePath}' for case $caseId ...")

            var firstByteMs = 0L
            val info = HttpClientProvider.client.prepareGet(item.url) {
                timeout {
                    requestTimeoutMillis = fileTransferRequestTimeoutMs
                    socketTimeoutMillis = fileTransferSocketTimeoutMs
                }
            }.execute { response ->
                firstByteMs = System.currentTimeMillis() - started
                val expectedLength = response.contentLength()
                val logProgress = downloadProgressLogger(caseId, item.filePath, expectedLength)
                response.bodyAsChannel().toCompleteBodyInputStream(expectedLength, logProgress).use { input ->
                    LocalFileStorage.saveFileFromStream(caseId, item.filePath, input)
                }
            }

            val uid = mapKeysToFiles[item.filePath]?.uid ?: UUID.fromString(item.uid)
            val record = FileRecord(
                uid = uid,
                key = item.filePath,
                caseId = case.caseId,
                checksum = info.checksum,
                fileSize = info.fileSize,
                fileUpdatedAt = remoteTime.toString()
            )
            filesRepository.upsert(record)

            val elapsed = System.currentTimeMillis() - started
            val kbPerSec = info.fileSize / 1024 * 1000 / (elapsed - firstByteMs).coerceAtLeast(1)
            log.info("Saved file '${item.filePath}' (${info.fileSize}B) for case $caseId in ${elapsed}ms (firstByte=${firstByteMs}ms, speed=${kbPerSec}KB/s)")
        } catch (e: Exception) {
            log.warn("Failed to download/save '${item.filePath}' for case $caseId: ${e.message}")
            throw e
        }
    }

    // Ktor's toInputStream() reports a channel closed with an error as a normal end of stream,
    // so a dropped connection would otherwise be saved as a complete, truncated file.
    private fun ByteReadChannel.toCompleteBodyInputStream(expectedLength: Long?, onProgress: (Long) -> Unit): InputStream {
        val channel = this
        val delegate = toInputStream()
        return object : InputStream() {
            private var received = 0L

            override fun read(): Int = delegate.read().also { if (it == -1) checkComplete() else countReceived(1) }

            override fun read(b: ByteArray, off: Int, len: Int): Int =
                delegate.read(b, off, len).also { if (it == -1) checkComplete() else countReceived(it) }

            override fun close() = delegate.close()

            private fun countReceived(bytes: Int) {
                received += bytes
                onProgress(received)
            }

            private fun checkComplete() {
                channel.closedCause?.let { throw IOException("Download interrupted after ${received}B", it) }
                if (expectedLength != null && received != expectedLength) {
                    throw IOException("Download ended after ${received}B of ${expectedLength}B")
                }
            }
        }
    }

    private fun InputStream.countingProgress(onProgress: (Long) -> Unit): InputStream {
        val delegate = this
        return object : InputStream() {
            private var sent = 0L

            override fun read(): Int = delegate.read().also { if (it != -1) countSent(1) }

            override fun read(b: ByteArray, off: Int, len: Int): Int =
                delegate.read(b, off, len).also { if (it > 0) countSent(it) }

            override fun available(): Int = delegate.available()

            override fun close() = delegate.close()

            private fun countSent(bytes: Int) {
                sent += bytes
                onProgress(sent)
            }
        }
    }

    private fun downloadProgressLogger(caseId: String, filePath: String, total: Long?) =
        transferProgressLogger("Downloading", caseId, filePath, total)

    private fun uploadProgressLogger(caseId: String, filePath: String, total: Long) =
        transferProgressLogger("Uploading", caseId, filePath, total)

    private fun transferProgressLogger(action: String, caseId: String, filePath: String, total: Long?): (Long) -> Unit {
        var lastLoggedAt = System.currentTimeMillis()
        var lastLoggedBytes = 0L
        return { transferred ->
            val now = System.currentTimeMillis()
            val sinceLastMs = now - lastLoggedAt
            if (sinceLastMs >= transferProgressLogIntervalMs) {
                val kbPerSec = (transferred - lastLoggedBytes) / 1024 * 1000 / sinceLastMs.coerceAtLeast(1)
                log.info("$action '$filePath' for case $caseId: ${transferred}/${total ?: "?"}B, last ${sinceLastMs / 1000}s at ${kbPerSec}KB/s")
                lastLoggedAt = now
                lastLoggedBytes = transferred
            }
        }
    }

    private suspend fun syncUpload(caseId: String, fileKeysToUpload: List<String>, creds: SyncCredentials): Boolean {
        if (fileKeysToUpload.isEmpty()) {
            log.info("No files to upload for case $caseId; skipping remote call")
            return true
        }
        val presignedUrlDtos = CloudApi.createUploadPresignedUrls(
            creds,
            caseId,
            CreateUploadUrlsRequestDto(filePaths = fileKeysToUpload)
        )
        log.info("Got ${presignedUrlDtos.size} presigned upload URLs for case $caseId")

        val uploadedFilesWithRemoteUids = if (presignedUrlDtos.isEmpty()) emptyList() else uploadToPresignedUrls(caseId, presignedUrlDtos)
        if (uploadedFilesWithRemoteUids.isNotEmpty()) {
            val resultFiles = matchLocalToRemoteFiles(caseId, uploadedFilesWithRemoteUids)
            CloudApi.completeUpload(creds, caseId, CompleteUploadExtendedDto(resultFiles))
        }
        log.info("syncUpload completed for case $caseId with ${uploadedFilesWithRemoteUids.size}/${fileKeysToUpload.size} file(s) uploaded")

        if (uploadedFilesWithRemoteUids.size != fileKeysToUpload.size) {
            log.warn(
                "Uploaded only ${uploadedFilesWithRemoteUids.size}/${fileKeysToUpload.size} file(s) for case $caseId; leaving it for a further sync"
            )
            return false
        }
        return true
    }

    suspend fun matchLocalToRemoteFiles(
        caseId: String,
        uploadedFilesWithRemoteUids: List<PresignedUrlResponseItemDto>
    ): List<CompleteUploadFileDto> {
        val localFilesInDb = filesRepository.findByCaseIdAndKeys(caseId, uploadedFilesWithRemoteUids.map { it.filePath })
        val mapKeysToRemoteFiles = uploadedFilesWithRemoteUids.associateBy { it.filePath }
        val mapKeysToFiles = localFilesInDb.associateBy { it.key }
        val resultFiles = uploadedFilesWithRemoteUids.map {
            val localFile = mapKeysToFiles[it.filePath]
            if (localFile == null || localFile.checksum == null || localFile.fileSize == null) {
                error("Local file record is missing checksum or fileSize for uploaded file '${it.filePath}' in case $caseId")
            }
            val remoteFile = mapKeysToRemoteFiles[it.filePath] ?: error("Remote file info is missing for uploaded file '${it.filePath}' in case $caseId")
            CompleteUploadFileDto(
                uid = remoteFile.uid,
                checksum = localFile.checksum,
                fileSize = localFile.fileSize
            )
        }
        return resultFiles
    }

    private suspend fun uploadToPresignedUrls(
        caseId: String,
        items: List<PresignedUrlResponseItemDto>
    ): List<PresignedUrlResponseItemDto> = coroutineScope {
        log.info("Uploading up to ${items.size} file(s) for case $caseId")

        val results = items.map { item ->
            async {
                networkOperationsSemaphore.withPermit {
                    if (tryUploadFile(caseId, item)) item else null
                }
            }
        }.awaitAll()

        val uploadedFiles = results.filterNotNull()
        log.info("Uploaded ${uploadedFiles.size}/${items.size} file(s) for case $caseId")
        uploadedFiles
    }

    private suspend fun tryUploadFile(
        caseId: String,
        item: PresignedUrlResponseItemDto
    ): Boolean = withContext(Dispatchers.IO) {
        val localFile = LocalFileStorage.getFileByKey(caseId, item.filePath)
        if (!localFile.exists()) {
            log.warn("Local file not found, removing orphan record: ${item.filePath} -> ${localFile.absolutePath}")
            filesRepository.deleteByCaseIdAndKeys(caseId, listOf(item.filePath))
            return@withContext false
        }
        return@withContext try {
            val fileSize = localFile.length()
            localFile.inputStream().countingProgress(uploadProgressLogger(caseId, item.filePath, fileSize)).use { input ->
                val started = System.currentTimeMillis()
                log.info(
                    "Uploading '${item.filePath}' (uid=${item.uid}, size=${fileSize}B) for case $caseId ..."
                )
                val response = HttpClientProvider.client.put(item.url) {
                    contentType(ContentType.Application.OctetStream)
                    headers.append(HttpHeaders.ContentLength, fileSize.toString())
                    timeout {
                        requestTimeoutMillis = fileTransferRequestTimeoutMs
                        socketTimeoutMillis = fileTransferSocketTimeoutMs
                    }
                    setBody(input)
                }
                if (response.status.value in 200..299) {
                    val elapsed = System.currentTimeMillis() - started
                    val kbPerSec = fileSize / 1024 * 1000 / elapsed.coerceAtLeast(1)
                    log.info("Uploaded '${item.filePath}' (uid=${item.uid}, ${fileSize}B) for case $caseId in ${elapsed}ms (speed=${kbPerSec}KB/s)")
                    true
                } else {
                    log.warn("Upload failed for '${item.filePath}' (status=${response.status})")
                    false
                }
            }
        } catch (e: Exception) {
            log.warn("Exception while uploading '${item.filePath}': ${e.message}")
            false
        }
    }

    suspend fun syncDeleteLocal(caseId: String, filesToDelete: List<String>) {
        if (filesToDelete.isEmpty()) {
            log.info("No files to delete for case $caseId; skipping local removal")
            return
        }
        log.info("Deleting ${filesToDelete.size} local file(s) for case $caseId")
        for (fileKey in filesToDelete) {
            log.info("Deleting local file '$fileKey' for case $caseId")
            LocalFileStorage.deleteFile(caseId, fileKey)
        }
        filesRepository.deleteByCaseIdAndKeys(caseId, filesToDelete)
        log.info("Deleted ${filesToDelete.size} local file record(s) for case $caseId")
    }

    suspend fun syncDeleteRemote(caseId: String, filesToDelete: List<String>, creds: SyncCredentials) {
        if (filesToDelete.isEmpty()) {
            log.info("No files to delete for case $caseId; skipping remote call")
            return
        }
        log.info("Requesting remote deletion of ${filesToDelete.size} file(s) for case $caseId")
        CloudApi.deleteFiles(creds, caseId, filesToDelete.toSet())
        log.info("Remote deletion completed for case $caseId")
    }

    fun deleteFileRemoteInBackground(caseId: String, filesToDelete: List<String>, creds: SyncCredentials) {
        log.info("Scheduling remote deletion for case $caseId: ${filesToDelete.size} file(s)")
        runBackground(scope) {
            CaseLockManager.withCaseLock(caseId) {
                try {
                    log.info("Executing remote deletion under lock for case $caseId")
                    syncDeleteRemote(caseId, filesToDelete, creds)
                    val diff = getDiffWithRemoteCase(caseId, creds)
                    syncCase(caseId, diff, creds)
                } catch (e: Exception) {
                    log.error("Failed to sync case $caseId", e)
                    caseRepository.updateStatus(caseId, CaseSyncStatus.ERROR, null)
                }
            }
        }
    }

    suspend fun pullUpLastCases() {
        if (!GlobalSyncCredentials.isAvailable()) {
            log.info("No logged-in user and no service account; skipping preload")
            return
        }
        val creds = GlobalSyncCredentials
        CloudApi.withRecentCases(creds, syncLastDays, preloadLastCount) { cases ->
            for (case in cases) {
                log.info("Checking case $case ... ")
                val localCase = caseRepository.findByCode(case.code)
                if (localCase == null) {
                    log.info("Marking case $case as NOTSYNC")
                    caseRepository.upsert(CaseRecord(
                        caseId = case.code,
                        name = case.caseName ?: "Case ${case.code}",
                        status = CaseSyncStatus.NOTSYNC,
                        lastSyncTime = null,
                    ))
                } else {
                    caseRepository.touch(case.code)
                }
            }
        }
        log.info("pullUpLastCases finished: (lastDays=$syncLastDays, lastCount=$preloadLastCount)")
    }

    suspend fun deleteStaleCases() {
        val now = LocalDateTime.now()
        val notUsedCutoff = now.minusDays(reserveLastDays.toLong())
        val expired = caseRepository.findInSyncCasesTouchedBefore(notUsedCutoff)
        log.info("Cleanup: ${expired.size} case(s) not used since $notUsedCutoff")
        expired.forEach { deleteCaseIfStillUnused(it.caseId, notUsedCutoff) }

        if (maxCacheSizeBytes <= 0) return
        var totalBytes = cacheSizeBytes()
        if (totalBytes <= maxCacheSizeBytes) {
            log.info("Cleanup: cache size ${totalBytes}B is within the limit ${maxCacheSizeBytes}B")
            return
        }
        log.info("Cleanup: cache size ${totalBytes}B exceeds the limit ${maxCacheSizeBytes}B, evicting least recently used cases")
        val evictionCutoff = now.minus(MIN_KEEP_AFTER_USE)
        for (case in caseRepository.findInSyncCasesTouchedBefore(evictionCutoff)) {
            if (totalBytes <= maxCacheSizeBytes) break
            val caseBytes = LocalFileStorage.caseSizeBytes(case.caseId)
            if (deleteCaseIfStillUnused(case.caseId, evictionCutoff)) {
                totalBytes -= caseBytes
            }
        }
        if (totalBytes > maxCacheSizeBytes) {
            log.warn("Cleanup: cache size ${totalBytes}B still exceeds the limit ${maxCacheSizeBytes}B; remaining cases are recently used or not fully synced")
        }
    }

    private suspend fun cacheSizeBytes(): Long =
        caseRepository.findAllCaseIds().sumOf { LocalFileStorage.caseSizeBytes(it) }

    private suspend fun deleteCaseIfStillUnused(caseId: String, touchedBefore: LocalDateTime): Boolean =
        try {
            CaseLockManager.withCaseLock(caseId) {
                val case = caseRepository.findByCode(caseId) ?: return@withCaseLock false
                val lastTouchedAt = case.lastTouchedAt ?: case.localModifiedAt
                if (case.status != CaseSyncStatus.INSYNC || lastTouchedAt == null || !lastTouchedAt.isBefore(touchedBefore)) {
                    log.info("Cleanup: skipping case $caseId (status=${case.status}, lastTouchedAt=$lastTouchedAt)")
                    return@withCaseLock false
                }
                LocalFileStorage.deleteCaseDirectory(caseId)
                caseRepository.deleteCasesByIds(listOf(caseId))
                log.info("Cleanup: deleted case $caseId (lastTouchedAt=$lastTouchedAt)")
                true
            }
        } catch (e: Exception) {
            log.error("Cleanup: failed to delete case $caseId. Continuing...", e)
            false
        }
}