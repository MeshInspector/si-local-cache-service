package io.smileinspector.cacheservice.sync

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.dto.CaseFilesDiffResponseDto
import io.smileinspector.cacheservice.dto.CompleteUploadRequestDto
import io.smileinspector.cacheservice.dto.CreateDownloadUrlsRequestDto
import io.smileinspector.cacheservice.dto.CreateUploadUrlsRequestDto
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.FilesRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.entity.FileRecord
import io.smileinspector.cacheservice.storage.FileInfo
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.storage.LocalFileStorage.createAndGetLocalDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

fun CaseFilesDiffResponseDto.isRefreshOnClientRequired(): Boolean =
    this.download.isNotEmpty() || this.deleteLocal.isNotEmpty()

fun CaseFilesDiffResponseDto.isTherePendingFiles(): Boolean =
    this.download.isNotEmpty() || this.deleteLocal.isNotEmpty()

fun CaseFilesDiffResponseDto.isRefreshOnServerRequired(): Boolean =
    this.upload.isNotEmpty() || this.deleteRemote.isNotEmpty()

fun CaseFilesDiffResponseDto.isSyncRequired(): Boolean =
    this.upload.isNotEmpty() || this.deleteRemote.isNotEmpty() || this.deleteLocal.isNotEmpty() || this.download.isNotEmpty()

object CaseApiCachedProxy {
    private lateinit var basePath: String
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val filesRepository = FilesRepository
    private val caseRepository = CasesRepository
    private val synchronizationManager = AsyncCaseSynchronizationManager
    fun init(env: ApplicationEnvironment) {
        basePath = createAndGetLocalDirectory()
        CloudApi.init(env)
    }

    suspend fun createUploadPresignedUrls(
        caseId: String,
        request: CreateUploadUrlsRequestDto,
        callerUserUid: String?,
        fileBaseUrl: String? = null,
    ): List<PresignedUrlResponseItemDto> = withContext(Dispatchers.IO) {
        val creds = SyncCredentialsProvider.forUserUid(callerUserUid)
            ?: throw IllegalStateException("No credentials available for caller")
        // By this time the case is already on server, so we can safely create it in the local DB if needed
        val localCase = caseRepository.findByCode(caseId)
        val caseName = localCase?.name ?: CloudApi.getCase(creds, caseId).caseName ?: "Case $caseId"

        caseRepository.upsert(CaseRecord(caseId, caseName, null, CaseSyncStatus.INIT))
        caseRepository.setOwner(caseId, callerUserUid)
        caseRepository.touch(caseId)
        val savedFileRecords = request.filePaths.map { upsertFileInDb(caseId, it, null) }
        return@withContext getLocalFileUrls(caseId, savedFileRecords, fileBaseUrl)
    }

    suspend fun completeUpload(caseId: String, request: CompleteUploadRequestDto, callerUserUid: String?) = withContext(Dispatchers.IO) {
        val creds = SyncCredentialsProvider.forUserUid(callerUserUid)
            ?: throw IllegalStateException("No credentials available for caller")
        caseRepository.setOwner(caseId, callerUserUid)
        try {
            log.info("Starting remote upload for case $caseId from local cache ...")
            synchronizationManager.syncCaseInBackground(caseId, creds)
            log.info("Complete upload finished for case $caseId with ${request.uids.size} files")
            return@withContext
        } catch (e: Exception) {
            log.error("completeUpload failed for case $caseId: ${e.message}")
            throw e
        }
    }

    suspend fun getDownloadUrls(
        caseId: String,
        request: CreateDownloadUrlsRequestDto,
        callerUserUid: String?,
        fileBaseUrl: String? = null,
    ) = withContext(Dispatchers.IO) {
        val creds = SyncCredentialsProvider.forUserUid(callerUserUid)
            ?: throw IllegalStateException("No credentials available for caller")
        caseRepository.touch(caseId)
        synchronizationManager.syncCaseDownloadUnderLock(caseId, request.filePaths, creds)
        val files = filesRepository.findByCaseIdAndKeys(caseId, request.filePaths)
        return@withContext getLocalFileUrls(caseId, files, fileBaseUrl)
    }

    suspend fun getLocalFileUrls(
        caseId: String,
        files: List<FileRecord>,
        fileBaseUrl: String? = null,
    ): List<PresignedUrlResponseItemDto> = withContext(Dispatchers.IO) {
        return@withContext files.map { PresignedUrlResponseItemDto(
                uid = it.uid.toString(),
                filePath = it.key,
                url = LocalFileStorage.formLocalUrls(caseId, it.uid, fileBaseUrl)
        ) }
    }

    suspend fun upsertFileInDb(caseId: String, fileKey: String, fileInfo: FileInfo?): FileRecord = withContext(Dispatchers.IO) {
        try {
            var case = caseRepository.findByCode(caseId)
            if (case == null) {
                val caseName = "Case $caseId"
                caseRepository.upsert(CaseRecord(caseId, caseName, null, CaseSyncStatus.INIT))
                case = caseRepository.findByCode(caseId)
            }
            requireNotNull(case) { "Failed to ensure case $caseId before file upsert" }

            val existing = filesRepository.findByCaseIdAndKey(caseId, fileKey)
            val uid = existing?.uid ?: UUID.randomUUID()
            // TODO: Add MIME-type to file metadata, send it to the server and store it in the DB
            val record = FileRecord(
                uid = uid,
                key = fileKey,
                caseId = caseId,
                checksum = fileInfo?.checksum,
                fileSize = fileInfo?.fileSize,
                fileUpdatedAt = RemoteTime.now().toString()
            )
            filesRepository.upsert(record)
            log.info("Upserted file '$fileKey' into DB for case $caseId (uid=$uid)")
            return@withContext record
        } catch (e: Exception) {
            log.warn("Failed to upsert file '$fileKey' into DB for case $caseId: ${e.message}")
            throw e
        }
    }

    suspend fun getCaseFolder(caseId: String): String? = CaseLockManager.withCaseLock(caseId) {
        caseRepository.findByCode(caseId) ?: return@withCaseLock null
        val fileKeys = filesRepository.findByCaseId(caseId).map { it.key }
        LocalFileStorage.fillLocalCaseFolder(caseId, fileKeys).absolutePath
    }

    suspend fun deleteFiles(caseId: String, files: List<String>, callerUserUid: String?) = withContext(Dispatchers.IO) {
        val creds = SyncCredentialsProvider.forUserUid(callerUserUid)
            ?: throw IllegalStateException("No credentials available for caller")
        log.info("Starting delete files $files for case $caseId")
        AsyncCaseSynchronizationManager.syncDeleteLocal(caseId, files)
        AsyncCaseSynchronizationManager.deleteFileRemoteInBackground(caseId, files, creds)
        log.info("Deleted $files files for case $caseId")
    }
}

