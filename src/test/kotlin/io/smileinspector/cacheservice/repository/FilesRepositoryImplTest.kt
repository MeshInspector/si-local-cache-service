package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.model.tables.FilesTable
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.entity.FileRecord
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.andWhere
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FilesRepositoryImplTest {

    private fun initSqliteDb(): File {
        val temp = createTempFile(prefix = "lcs-test-", suffix = ".db").toFile()
        val url = "jdbc:sqlite:${temp.absolutePath}?foreign_keys=on"
        Database.connect(url = url, driver = "org.sqlite.JDBC")
        transaction {
            SchemaUtils.createMissingTablesAndColumns(CasesTable, FilesTable)
        }
        return temp
    }

    @Test
    fun testCrudQueries() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val filesRepo = FilesRepository
            val casesRepo = CasesRepository

            val case = CaseRecord(
                caseId = "case-1",
                name = "Case One",
                lastSyncTime = null,
                status = CaseSyncStatus.NOTSYNC,
            )
            val savedCase = casesRepo.upsert(case)
            assertEquals("case-1", savedCase.caseId)

            val f1 = FileRecord(UUID.randomUUID(), "a.jpg", "case-1", fileUpdatedAt = "2024-01-01T00:00:00Z")
            val f2 = FileRecord(UUID.randomUUID(), "b.jpg", "case-1", fileUpdatedAt = "2024-01-01T00:00:00Z")
            val f3 = FileRecord(UUID.randomUUID(), "c.jpg", "case-1", fileUpdatedAt = "2024-01-01T00:00:00Z")
            assertEquals(3, filesRepo.saveAll(listOf(f1, f2, f3)))

            val all = filesRepo.findByCaseId("case-1")
            assertEquals(3, all.size)
            assertTrue(all.map { it.key }.toSet().containsAll(setOf("a.jpg", "b.jpg", "c.jpg")))

            val subset = filesRepo.findByCaseIdAndKeys("case-1", listOf("a.jpg", "c.jpg"))
            assertEquals(2, subset.size)
            assertTrue(subset.map { it.key }.toSet().containsAll(setOf("a.jpg", "c.jpg")))

            assertEquals(1, filesRepo.deleteByCaseIdAndKeys("case-1", listOf("b.jpg")))
            val afterKeyDelete = filesRepo.findByCaseId("case-1")
            assertEquals(2, afterKeyDelete.size)
            assertTrue(afterKeyDelete.map { it.key }.toSet().containsAll(setOf("a.jpg", "c.jpg")))

            assertEquals(2, filesRepo.deleteByCaseId("case-1"))
            val empty = filesRepo.findByCaseId("case-1")
            assertTrue(empty.isEmpty())
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun testCasesUpsertUpdateAndCascadeDeleteFiles() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val filesRepo = FilesRepository
            val casesRepo = CasesRepository

            val initial = CaseRecord(
                caseId = "case-2",
                name = "Initial Name",
                lastSyncTime = "2024-02-02",
                status = CaseSyncStatus.NOTSYNC,
            )
            val savedInitial = casesRepo.upsert(initial)
            assertEquals("case-2", savedInitial.caseId)

            val updated = initial.copy(name = "Updated Name", status = CaseSyncStatus.INSYNC)
            val savedUpdated = casesRepo.upsert(updated)
            assertEquals("Updated Name", savedUpdated.name)
            assertEquals(CaseSyncStatus.INSYNC, savedUpdated.status)

            transaction {
                val rows = CasesTable
                    .selectAll()
                    .andWhere { CasesTable.caseId eq "case-2" }
                    .toList()
                assertEquals(1, rows.size)
                val row = rows.first()
                assertEquals("case-2", row[CasesTable.caseId])
                assertEquals("Updated Name", row[CasesTable.name])
                assertEquals(CaseSyncStatus.INSYNC, row[CasesTable.status])
                assertNotNull(row[CasesTable.lastSyncTime])
            }

            val f1 = FileRecord(UUID.randomUUID(), "x.png", "case-2", fileUpdatedAt = "2024-01-02T00:00:00Z")
            val f2 = FileRecord(UUID.randomUUID(), "y.png", "case-2", fileUpdatedAt = "2024-01-02T00:00:00Z")
            assertEquals(2, filesRepo.saveAll(listOf(f1, f2)))

            assertEquals(1, casesRepo.deleteByCaseId("case-2"))
            val remaining = filesRepo.findByCaseId("case-2")
            assertTrue(remaining.isEmpty())
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }
}