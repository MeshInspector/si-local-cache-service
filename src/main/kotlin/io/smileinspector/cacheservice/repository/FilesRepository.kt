package io.smileinspector.cacheservice.repository

import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.model.tables.FilesTable
import io.smileinspector.cacheservice.repository.entity.FileRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.andWhere
import org.jetbrains.exposed.sql.batchInsert
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.exceptions.ExposedSQLException
import java.util.UUID

object FilesRepository {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    suspend fun findByCaseId(caseId: String): List<FileRecord> = withContext(Dispatchers.IO) {
        transaction {
            FilesTable
                .selectAll()
                .andWhere { FilesTable.caseId eq caseId }
                .orderBy(FilesTable.key)
                .map { it.toFileRecord() }
        }
    }

    suspend fun upsert(record: FileRecord): Int = withContext(Dispatchers.IO) {
        transaction {
            val updated = FilesTable.update({ FilesTable.uid eq record.uid }) {
                it[FilesTable.key] = record.key
                it[FilesTable.checksum] = record.checksum
                it[FilesTable.fileSize] = record.fileSize
                it[FilesTable.caseId] = record.caseId
                it[FilesTable.fileUpdatedAt] = record.fileUpdatedAt
            }
            if (updated == 0) {
                try {
                    FilesTable.insert {
                        it[FilesTable.uid] = record.uid
                        it[FilesTable.key] = record.key
                        it[FilesTable.checksum] = record.checksum
                        it[FilesTable.fileSize] = record.fileSize
                        it[FilesTable.caseId] = record.caseId
                        it[FilesTable.fileUpdatedAt] = record.fileUpdatedAt
                    }
                    1
                } catch (e: ExposedSQLException) {
                    // concurrent insert happened, try update again
                    FilesTable.update({ FilesTable.uid eq record.uid }) {
                        it[FilesTable.key] = record.key
                        it[FilesTable.checksum] = record.checksum
                        it[FilesTable.fileSize] = record.fileSize
                        it[FilesTable.caseId] = record.caseId
                        it[FilesTable.fileUpdatedAt] = record.fileUpdatedAt
                    }
                }
            } else updated
        }
    }

    suspend fun findByCaseIdAndKeys(caseId: String, fileKeys: List<String>): List<FileRecord> = withContext(Dispatchers.IO) {
        transaction {
            if (fileKeys.isEmpty()) emptyList()
            else FilesTable.selectAll().where { (FilesTable.caseId eq caseId) and (FilesTable.key inList fileKeys) }
                .map { it.toFileRecord() }
        }
    }

    suspend fun findByCaseIdAndKey(caseId: String, fileKey: String): FileRecord? = withContext(Dispatchers.IO) {
        transaction {
            val rows = FilesTable
                .selectAll()
                .andWhere { (FilesTable.caseId eq caseId) and (FilesTable.key eq fileKey) }
                .toList()
            when (rows.size) {
                0 -> null
                1 -> rows.first().toFileRecord()
                else -> throw IllegalStateException("Multiple files found for case $caseId and key '$fileKey'")
            }
        }
    }

    suspend fun findByCaseIdAndUids(caseId: String, fileUids: List<UUID>): List<FileRecord> = withContext(Dispatchers.IO) {
        transaction {
            if (fileUids.isEmpty()) emptyList()
            else FilesTable.selectAll()
                .where { (FilesTable.caseId eq caseId) and (FilesTable.uid inList fileUids) }
                .map { it.toFileRecord() }
        }
    }

    suspend fun findByCaseIdAndUid(caseId: String, fileUid: UUID): FileRecord? = withContext(Dispatchers.IO) {
        transaction {
            FilesTable.selectAll()
                .where { (FilesTable.caseId eq caseId) and (FilesTable.uid eq fileUid) }
                .map { it.toFileRecord() }
                .singleOrNull()
        }
    }

    suspend fun saveAll(records: List<FileRecord>): Int = withContext(Dispatchers.IO) {
        transaction {
            if (records.isEmpty()) 0
            else FilesTable.batchInsert(records) { r ->
                this[FilesTable.uid] = r.uid
                this[FilesTable.key] = r.key
                this[FilesTable.checksum] = r.checksum
                this[FilesTable.fileSize] = r.fileSize
                this[FilesTable.caseId] = r.caseId
                this[FilesTable.fileUpdatedAt] = r.fileUpdatedAt
            }.size
        }
    }

    suspend fun deleteByCaseId(caseId: String): Int = withContext(Dispatchers.IO) {
        transaction {
            FilesTable.deleteWhere { FilesTable.caseId eq caseId }
        }
    }

    suspend fun deleteByCaseIdAndKeys(caseId: String, fileKeys: List<String>): Int = withContext(Dispatchers.IO) {
        transaction {
            if (fileKeys.isEmpty()) 0
            else FilesTable.deleteWhere { (FilesTable.caseId eq caseId) and (FilesTable.key inList fileKeys) }
        }
    }
}

fun ResultRow.toFileRecord(): FileRecord = FileRecord(
    uid = this[FilesTable.uid],
    key = this[FilesTable.key],
    caseId = this[FilesTable.caseId],
    checksum = this[FilesTable.checksum],
    fileSize = this[FilesTable.fileSize],
    fileUpdatedAt = this[FilesTable.fileUpdatedAt],
)