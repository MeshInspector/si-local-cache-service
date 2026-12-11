package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.dto.UICaseItemDto
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.model.tables.FilesTable
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.LocalDateTime

object CasesRepository {
    suspend fun acquireLocalSyncLock(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            val now = LocalDateTime.now()
            CasesTable.update({ (CasesTable.caseId eq caseId) and (CasesTable.isSyncingLocally eq false) }) {
                it[CasesTable.isSyncingLocally] = true
                it[CasesTable.localModifiedAt] = now
            }
        }
    }

    suspend fun releaseLocalSyncLock(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            val now = LocalDateTime.now()
            CasesTable.update({ CasesTable.caseId eq caseId }) {
                it[CasesTable.isSyncingLocally] = false
                it[CasesTable.localModifiedAt] = now
            }
        }
    }

    suspend fun releaseClaim(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            CasesTable.update({ (CasesTable.caseId eq caseId) and (CasesTable.status eq CaseSyncStatus.INIT) }) {
                it[CasesTable.status] = CaseSyncStatus.NOTSYNC
            }
        }
    }

    suspend fun upsert(case: CaseRecord): CaseRecord = withContext(Dispatchers.IO) {
        transaction {
            val now = LocalDateTime.now()
            val updated = CasesTable.update({ CasesTable.caseId eq case.caseId }) {
                it[CasesTable.name] = case.name
                it[CasesTable.status] = case.status
                if (case.lastSyncTime != null) {
                    it[CasesTable.lastSyncTime] = case.lastSyncTime
                }
                it[CasesTable.localModifiedAt] = now
            }
            if (updated == 0) {
                CasesTable.insert {
                    it[CasesTable.caseId] = case.caseId
                    it[CasesTable.name] = case.name
                    it[CasesTable.lastSyncTime] = case.lastSyncTime
                    it[CasesTable.status] = case.status
                    it[CasesTable.localModifiedAt] = now
                    it[CasesTable.lastTouchedAt] = now
                    it[CasesTable.isSyncingLocally] = case.isSyncingLocally
                    it[CasesTable.ownerUserUid] = case.ownerUserUid
                }
            }
            CasesTable
                .selectAll()
                .andWhere { CasesTable.caseId eq case.caseId }
                .first()
                .toCaseRecord()
        }
    }

    suspend fun setOwner(caseId: String, userUid: String?): Int = withContext(Dispatchers.IO) {
        if (userUid == null) return@withContext 0
        transaction {
            CasesTable.update({ CasesTable.caseId eq caseId }) {
                it[CasesTable.ownerUserUid] = userUid
            }
        }
    }

    suspend fun deleteByCaseId(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            CasesTable.deleteWhere { CasesTable.caseId eq caseId }
        }
    }

    suspend fun findByCode(caseId: String): CaseRecord? = withContext(Dispatchers.IO) {
        transaction {
            CasesTable
                .selectAll()
                .andWhere { CasesTable.caseId eq caseId }
                .firstOrNull()?.toCaseRecord()
        }
    }

    suspend fun selectNextCaseForSynchronization(): CaseRecord? = withContext(Dispatchers.IO) {
        transaction {
            val now = LocalDateTime.now()
            val oneHourAgo = now.minusHours(1)

            var rowNotSync = CasesTable
                .selectAll()
                .andWhere { CasesTable.status eq CaseSyncStatus.NOTSYNC } // NOTSYNC is our priority
                .orderBy(CasesTable.localModifiedAt to SortOrder.ASC)
                .limit(1)
                .firstOrNull()

            rowNotSync = rowNotSync ?: CasesTable
                .selectAll()
                .andWhere {
                    (CasesTable.status eq CaseSyncStatus.ERROR) and
                            ((CasesTable.attempts less 5) or
                                    (CasesTable.localModifiedAt.isNull() or (CasesTable.localModifiedAt lessEq oneHourAgo))
                            )
                }
                .limit(1)
                .firstOrNull()

            val targetRow = rowNotSync ?: CasesTable
                .selectAll()
                .andWhere { (CasesTable.status eq CaseSyncStatus.INSYNC) and (CasesTable.localModifiedAt lessEq oneHourAgo) }
                .orderBy(CasesTable.lastSyncTime to SortOrder.ASC) // The oldest synced case
                .limit(1)
                .firstOrNull()

            if (targetRow == null) return@transaction null

            val caseId = targetRow[CasesTable.caseId]
            val updated = CasesTable.update({
                (CasesTable.caseId eq caseId) and (CasesTable.status neq CaseSyncStatus.INIT)
            }) {
                it[CasesTable.status] = CaseSyncStatus.INIT
                it[CasesTable.localModifiedAt] = now
            }

            if (updated > 0) {
                CasesTable
                    .selectAll()
                    .andWhere { CasesTable.caseId eq caseId }
                    .first()
                    .toCaseRecord()
            } else null
        }
    }

    suspend fun findAllCasesForUI(): List<UICaseItemDto> = withContext(Dispatchers.IO) {
        transaction {
            val cases = CasesTable
                .selectAll()
                .map { it.toCaseRecord() }

            val counts = FilesTable
                .select(FilesTable.caseId, FilesTable.uid.count())
                .groupBy(FilesTable.caseId)
                .associate { row ->
                    row[FilesTable.caseId] to row[FilesTable.uid.count()]
                }

            cases.map { case ->
                UICaseItemDto(
                    caseId = case.caseId,
                    name = case.name,
                    lastSyncTime = case.lastSyncTime,
                    status = case.status,
                    localModifiedAt = case.localModifiedAt?.toString(),
                    filesCount = counts[case.caseId] ?: 0L,
                    attempts = case.attempts,
                    ownerUserUid = case.ownerUserUid
                )
            }
        }
    }

    suspend fun updateStatus(caseId: String, status: CaseSyncStatus, lastSyncTime: Instant? = null): Int = withContext(Dispatchers.IO) {
        transaction {
            val now = LocalDateTime.now()
            CasesTable.update({ CasesTable.caseId eq caseId }) {
                it[CasesTable.status] = status
                it[CasesTable.localModifiedAt] = now
                when (status) {
                    CaseSyncStatus.INSYNC if lastSyncTime != null -> {
                        it[CasesTable.lastSyncTime] = lastSyncTime.toString()
                        it[CasesTable.attempts] = 0L
                    }
                    CaseSyncStatus.ERROR -> {
                        it[CasesTable.attempts] = CasesTable.attempts + 1
                    }
                    else -> {
                        it[CasesTable.attempts] = 0L
                    }
                }
            }
        }
    }

    suspend fun touch(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            CasesTable.update({ CasesTable.caseId eq caseId }) {
                it[CasesTable.lastTouchedAt] = LocalDateTime.now()
            }
        }
    }

    suspend fun findInSyncCasesTouchedBefore(cutoff: LocalDateTime): List<CaseRecord> = withContext(Dispatchers.IO) {
        transaction {
            val touchedAt = Coalesce(CasesTable.lastTouchedAt, CasesTable.localModifiedAt)
            CasesTable
                .selectAll()
                .andWhere {
                    (CasesTable.status eq CaseSyncStatus.INSYNC) and
                        touchedAt.isNotNull() and
                        (touchedAt less cutoff)
                }
                .orderBy(touchedAt to SortOrder.ASC)
                .map { it.toCaseRecord() }
        }
    }

    suspend fun findAllCaseIds(): List<String> = withContext(Dispatchers.IO) {
        transaction {
            CasesTable.select(CasesTable.caseId).map { it[CasesTable.caseId] }
        }
    }

    suspend fun deleteCasesByIds(ids: List<String>): Int = withContext(Dispatchers.IO) {
        transaction {
            if (ids.isEmpty()) 0
            else {
                // Files will be deleted via CASCADE
                CasesTable.deleteWhere { CasesTable.caseId inList ids }
            }
        }
    }
}

fun ResultRow.toCaseRecord(): CaseRecord = CaseRecord(
    caseId = this[CasesTable.caseId],
    name = this[CasesTable.name],
    lastSyncTime = this[CasesTable.lastSyncTime],
    status = this[CasesTable.status],
    localModifiedAt = this[CasesTable.localModifiedAt],
    attempts = this[CasesTable.attempts],
    isSyncingLocally = this[CasesTable.isSyncingLocally],
    ownerUserUid = this[CasesTable.ownerUserUid],
    lastTouchedAt = this[CasesTable.lastTouchedAt]
)