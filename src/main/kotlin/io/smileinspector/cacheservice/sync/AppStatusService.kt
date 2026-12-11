package io.smileinspector.cacheservice.sync

import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.dto.UICaseFileItemDto
import io.smileinspector.cacheservice.dto.UICaseItemDto
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.FilesRepository

object AppStatusService {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)
    private val filesRepository = FilesRepository
    private val caseRepository = CasesRepository

    suspend fun getAllLocalCases(): List<UICaseItemDto> {
        log.info("Getting all cases from local database")
        return caseRepository.findAllCasesForUI()
    }

    suspend fun getAllLocalFiles(caseId: String): List<UICaseFileItemDto> {
        log.info("Getting all files for case $caseId from local database")
        val files = filesRepository.findByCaseId(caseId)
        val result = files
            .sortedBy { it.key }
            .map {
                UICaseFileItemDto(
                    uid = it.uid.toString(),
                    key = it.key,
                    caseId = it.caseId,
                    checksum = it.checksum,
                    fileSize = it.fileSize,
                    fileUpdatedAt = it.fileUpdatedAt,
                )
            }
        return result
    }
}