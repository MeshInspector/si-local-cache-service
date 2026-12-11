package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.model.tables.FilesTable
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import org.jetbrains.exposed.sql.update
import kotlin.test.assertNotNull
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CasesRepositoryTest {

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
    fun findInSyncCasesTouchedBeforeExcludesCasesThatNeverSynced() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val casesRepo = CasesRepository
            casesRepo.upsert(CaseRecord("never-synced", "Never synced", null, CaseSyncStatus.NOTSYNC))
            casesRepo.upsert(
                CaseRecord("synced-before", "Synced before", Clock.System.now().toString(), CaseSyncStatus.INSYNC)
            )

            val old = casesRepo.findInSyncCasesTouchedBefore(LocalDateTime.now().plusSeconds(1))
            val ids = old.map { it.caseId }

            assertTrue("synced-before" in ids)
            assertFalse("never-synced" in ids)
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun findInSyncCasesTouchedBeforeOnlyReturnsInSyncCases() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val casesRepo = CasesRepository
            val nowIso = Clock.System.now().toString()
            casesRepo.upsert(CaseRecord("stale-insync", "Stale insync", nowIso, CaseSyncStatus.INSYNC))
            casesRepo.upsert(CaseRecord("stale-notsync", "Stale notsync", nowIso, CaseSyncStatus.NOTSYNC))
            casesRepo.upsert(CaseRecord("stale-inprogress", "Stale inprogress", nowIso, CaseSyncStatus.INPROGRESS))
            casesRepo.upsert(CaseRecord("stale-init", "Stale init", nowIso, CaseSyncStatus.INIT))
            casesRepo.upsert(CaseRecord("stale-error", "Stale error", nowIso, CaseSyncStatus.ERROR))

            val old = casesRepo.findInSyncCasesTouchedBefore(LocalDateTime.now().plusSeconds(1))
            val ids = old.map { it.caseId }

            assertEquals(listOf("stale-insync"), ids)
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    private fun setLastTouchedAt(caseId: String, value: LocalDateTime) = transaction {
        CasesTable.update({ CasesTable.caseId eq caseId }) { it[CasesTable.lastTouchedAt] = value }
    }

    @Test
    fun newCaseGetsLastTouchedAtOnInsert() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val before = LocalDateTime.now().minusSeconds(1)
            CasesRepository.upsert(CaseRecord("new-case", "New", null, CaseSyncStatus.INIT))

            val lastTouchedAt = assertNotNull(CasesRepository.findByCode("new-case")?.lastTouchedAt)
            assertTrue(lastTouchedAt.isAfter(before))
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun backgroundSyncDoesNotRefreshLastTouchedAt() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val repo = CasesRepository
            val longAgo = LocalDateTime.now().minusDays(30).withNano(0)
            repo.upsert(CaseRecord("bg-case", "Background", Clock.System.now().toString(), CaseSyncStatus.INSYNC))
            setLastTouchedAt("bg-case", longAgo)
            transaction {
                CasesTable.update({ CasesTable.caseId eq "bg-case" }) {
                    it[CasesTable.localModifiedAt] = LocalDateTime.now().minusHours(2)
                }
            }

            val claimed = repo.selectNextCaseForSynchronization()
            assertEquals("bg-case", claimed?.caseId)
            repo.acquireLocalSyncLock("bg-case")
            repo.releaseLocalSyncLock("bg-case")
            repo.updateStatus("bg-case", CaseSyncStatus.INSYNC, Clock.System.now())

            assertEquals(longAgo, repo.findByCode("bg-case")?.lastTouchedAt)
            assertEquals(listOf("bg-case"), repo.findInSyncCasesTouchedBefore(LocalDateTime.now().minusDays(10)).map { it.caseId })
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun updatingExistingCaseDoesNotRefreshLastTouchedAt() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val longAgo = LocalDateTime.now().minusDays(30).withNano(0)
            CasesRepository.upsert(CaseRecord("existing", "Existing", null, CaseSyncStatus.NOTSYNC))
            setLastTouchedAt("existing", longAgo)

            CasesRepository.upsert(CaseRecord("existing", "Existing", null, CaseSyncStatus.INSYNC))

            assertEquals(longAgo, CasesRepository.findByCode("existing")?.lastTouchedAt)
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun caseWithoutLastTouchedAtFallsBackToLocalModifiedAt() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            listOf("legacy-old" to 30L, "legacy-recent" to 1L).forEach { (id, daysAgo) ->
                CasesRepository.upsert(CaseRecord(id, id, Clock.System.now().toString(), CaseSyncStatus.INSYNC))
                transaction {
                    CasesTable.update({ CasesTable.caseId eq id }) {
                        it[CasesTable.lastTouchedAt] = null
                        it[CasesTable.localModifiedAt] = LocalDateTime.now().minusDays(daysAgo)
                    }
                }
            }

            val ids = CasesRepository.findInSyncCasesTouchedBefore(LocalDateTime.now().minusDays(10)).map { it.caseId }

            assertEquals(listOf("legacy-old"), ids)
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun touchRefreshesLastTouchedAt() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            CasesRepository.upsert(CaseRecord("opened", "Opened", null, CaseSyncStatus.INSYNC))
            setLastTouchedAt("opened", LocalDateTime.now().minusDays(30))
            val before = LocalDateTime.now().minusSeconds(1)

            CasesRepository.touch("opened")

            val lastTouchedAt = assertNotNull(CasesRepository.findByCode("opened")?.lastTouchedAt)
            assertTrue(lastTouchedAt.isAfter(before))
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }

    @Test
    fun findInSyncCasesTouchedBeforeReturnsLeastRecentlyOpenedFirstAndRespectsCutoff() = runBlocking {
        val dbFile = initSqliteDb()
        try {
            val now = LocalDateTime.now()
            listOf("mid" to 5L, "oldest" to 20L, "recent" to 1L, "older" to 10L).forEach { (id, daysAgo) ->
                CasesRepository.upsert(CaseRecord(id, id, Clock.System.now().toString(), CaseSyncStatus.INSYNC))
                setLastTouchedAt(id, now.minusDays(daysAgo))
            }

            val ids = CasesRepository.findInSyncCasesTouchedBefore(now.minusDays(3)).map { it.caseId }

            assertEquals(listOf("oldest", "older", "mid"), ids)
        } finally {
            Files.deleteIfExists(dbFile.toPath())
        }
    }
}
