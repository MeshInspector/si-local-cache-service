package io.smileinspector.cacheservice

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.dto.PresignedUrlResponseItemDto
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.FilesRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.entity.FileRecord
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import java.io.File
import java.time.LocalDateTime
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

class AsyncCaseSynchronizationManagerTest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun testPullUpLastCasesRespectsPreloadCount() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18101
        // Mark A3 as stale case
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("A1", "A2", "A3"), staleCases = setOf("A3"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort)
            cfg.put("io.smileinspector.cacheservice.preload.lastCount", "2")
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            AsyncCaseSynchronizationManager.pullUpLastCases()

            val repo: CasesRepository = CasesRepository
            val a1 = repo.findByCode("A1")
            val a2 = repo.findByCode("A2")
            val a3 = repo.findByCode("A3")

            assertNotNull(a1)
            assertNotNull(a2)
            assertEquals(CaseSyncStatus.NOTSYNC, a1.status)
            assertEquals(CaseSyncStatus.NOTSYNC, a2.status)
            assertNull(a3)
        }
    }

    @Test
    fun pullUpLastCasesDoesNothingWithoutGlobalToken() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18180
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("B1", "B2"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8180) }
            application(Application::module)
            startApplication()

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertNull(CasesRepository.findByCode("B1"))
            assertNull(stub.lastAuthorizationHeader)
        }
    }

    @Test
    fun pullUpLastCasesStopsAtConfiguredCount() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18181
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("C1", "C2", "C3", "C4"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8181)
            cfg.put("io.smileinspector.cacheservice.preload.lastCount", "2")
            environment { config = cfg }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertNotNull(CasesRepository.findByCode("C1"))
            assertNotNull(CasesRepository.findByCode("C2"))
            assertNull(CasesRepository.findByCode("C3"))
            assertNull(CasesRepository.findByCode("C4"))
            assertNull(CasesRepository.findByCode("C1")?.ownerUserUid)
        }
    }

    @Test
    fun pullUpLastCasesDoesNotThrowWhenPreloadCountIsZero() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18183
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("D1", "D2"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8183)
            cfg.put("io.smileinspector.cacheservice.preload.lastCount", "0")
            environment { config = cfg }
            application(Application::module)
            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertNull(CasesRepository.findByCode("D1"))
            assertNull(CasesRepository.findByCode("D2"))
        }
    }

    @Test
    fun startupFailsWhenPreloadPeriodExceedsCleanupPeriod() {
        TestUtils.setTempHomeDir()
        val error = assertFails {
            testApplication {
                val cfg = TestUtils.testConfig(remotePort = 18189, localPort = 8189, schedulingEnabled = false)
                cfg.put("io.smileinspector.cacheservice.preload.enabled", "true")
                cfg.put("io.smileinspector.cacheservice.preload.syncLastDays", "11")
                cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "10")
                environment { config = cfg }
                application(Application::module)
                startApplication()
            }
        }
        assertTrue(
            generateSequence(error) { it.cause }.any { it.message?.contains("must not exceed cleanup.reserveLastDays") == true },
            "unexpected startup error: $error"
        )
    }

    @Test
    fun startupSucceedsWhenPreloadPeriodEqualsCleanupPeriod() {
        TestUtils.setTempHomeDir()
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = 18199, localPort = 8199, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.preload.enabled", "true")
            cfg.put("io.smileinspector.cacheservice.preload.syncLastDays", "10")
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "10")
            environment { config = cfg }
            application(Application::module)
            startApplication()
        }
    }

    @Test
    fun pullUpLastCasesSkipsCaseNotUpdatedWithinThePeriod() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18187
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("E1", "E2"), staleCases = setOf("E2"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8187, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.preload.syncLastDays", "10")
            cfg.put("io.smileinspector.cacheservice.preload.lastCount", "10")
            environment { config = cfg }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertNotNull(CasesRepository.findByCode("E1"))
            assertNull(CasesRepository.findByCode("E2"), "a case last updated 11 days ago must not be preloaded with a 10-day period")
        }
    }

    @Test
    fun fullCacheMakesRoomForRecentlyUpdatedCaseByEvictingLeastRecentlyUsedOnes() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18188
        val stub = RemoteCaseApiStub(port = remotePort, listCases = listOf("UPDATED-REMOTELY", "WANTED-LOCAL"))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8188, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.cleanup.maxCacheSizeMb", "3")
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "10")
            cfg.put("io.smileinspector.cacheservice.preload.lastCount", "10")
            environment { config = cfg }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            val repo = CasesRepository
            val oneMb = 1024 * 1024
            val now = LocalDateTime.now()
            listOf(
                "WANTED-LOCAL" to now.minusDays(5),
                "USED-3D" to now.minusDays(3),
                "USED-2D" to now.minusDays(2),
            ).forEach { (id, touchedAt) ->
                repo.upsert(CaseRecord(id, id, Clock.System.now().toString(), CaseSyncStatus.INSYNC))
                setCaseTimes(id, lastTouchedAt = touchedAt)
                createCaseDirWithFile(id, oneMb)
            }

            AsyncCaseSynchronizationManager.pullUpLastCases()

            assertEquals(CaseSyncStatus.NOTSYNC, repo.findByCode("UPDATED-REMOTELY")?.status, "a full cache must not stop preloading a recently updated case")
            val wantedTouchedAt = assertNotNull(repo.findByCode("WANTED-LOCAL")?.lastTouchedAt)
            assertTrue(wantedTouchedAt.isAfter(now.minusMinutes(1)), "a local case still among the recently updated ones must count as used")

            repo.updateStatus("UPDATED-REMOTELY", CaseSyncStatus.INSYNC)
            createCaseDirWithFile("UPDATED-REMOTELY", oneMb)
            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNull(repo.findByCode("USED-3D"), "the least recently used case must make room")
            assertNotNull(repo.findByCode("USED-2D"), "eviction must stop as soon as the cache fits the limit")
            assertNotNull(repo.findByCode("WANTED-LOCAL"), "a case preload wants must not be evicted, or it would be downloaded again next hour")
            assertNotNull(repo.findByCode("UPDATED-REMOTELY"))
        }
    }

    @Test
    fun testDeleteStaleCasesRemovesOldCaseDirAndDbRecords() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18102
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort)
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "0")
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val repo = CasesRepository
            val oldCaseId = "OLD-1"

            repo.upsert(CaseRecord(oldCaseId, "Old", Clock.System.now().toString(), CaseSyncStatus.INSYNC))

            val baseDir = LocalFileStorage.createAndGetLocalDirectory()
            File(baseDir, oldCaseId).mkdirs()

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNull(repo.findByCode(oldCaseId))
            assertFalse(File(baseDir, oldCaseId).exists())
        }
    }

    @Test
    fun deleteStaleCasesSparesCaseThatNeverSynced() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18182
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8182)
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "0")
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val repo = CasesRepository
            val abandonedCaseId = "ABANDONED-1"

            repo.upsert(CaseRecord(abandonedCaseId, "Abandoned upload", null, CaseSyncStatus.INIT))

            val baseDir = LocalFileStorage.createAndGetLocalDirectory()
            File(baseDir, abandonedCaseId).mkdirs()

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNotNull(repo.findByCode(abandonedCaseId))
            assertTrue(File(baseDir, abandonedCaseId).exists())
        }
    }

    @Test
    fun deleteStaleCasesSparesStaleCaseThatFailedToFullySync() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18185
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8185)
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "0")
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val repo = CasesRepository
            val staleErrorCaseId = "STALE-ERROR-1"
            repo.upsert(CaseRecord(staleErrorCaseId, "Stale but erroring", Clock.System.now().toString(), CaseSyncStatus.ERROR))

            val baseDir = LocalFileStorage.createAndGetLocalDirectory()
            File(baseDir, staleErrorCaseId).mkdirs()

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNotNull(repo.findByCode(staleErrorCaseId), "a stale case that never fully synced must never be deleted, even though it has a lastSyncTime")
            assertTrue(File(baseDir, staleErrorCaseId).exists())
        }
    }

    private fun setCaseTimes(caseId: String, lastTouchedAt: LocalDateTime, localModifiedAt: LocalDateTime = LocalDateTime.now()) = transaction {
        CasesTable.update({ CasesTable.caseId eq caseId }) {
            it[CasesTable.lastTouchedAt] = lastTouchedAt
            it[CasesTable.localModifiedAt] = localModifiedAt
        }
    }

    private fun createCaseDirWithFile(caseId: String, bytes: Int): File {
        val dir = File(LocalFileStorage.createAndGetLocalDirectory(), caseId)
        dir.mkdirs()
        File(dir, "scan.ply").writeBytes(ByteArray(bytes))
        return dir
    }

    @Test
    fun deleteStaleCasesRemovesCaseNotOpenedForReserveDaysEvenIfBackgroundSyncTouchedItRecently() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18196
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8196, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "10")
            environment { config = cfg }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            val repo = CasesRepository
            repo.upsert(CaseRecord("NOT-OPENED", "Not opened", Clock.System.now().toString(), CaseSyncStatus.INSYNC))
            setCaseTimes("NOT-OPENED", lastTouchedAt = LocalDateTime.now().minusDays(11), localModifiedAt = LocalDateTime.now())
            val notOpenedDir = createCaseDirWithFile("NOT-OPENED", 10)

            repo.upsert(CaseRecord("OPENED-RECENTLY", "Opened recently", Clock.System.now().toString(), CaseSyncStatus.INSYNC))
            setCaseTimes("OPENED-RECENTLY", lastTouchedAt = LocalDateTime.now().minusDays(9), localModifiedAt = LocalDateTime.now().minusDays(30))
            val openedDir = createCaseDirWithFile("OPENED-RECENTLY", 10)

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNull(repo.findByCode("NOT-OPENED"))
            assertFalse(notOpenedDir.exists())
            assertNotNull(repo.findByCode("OPENED-RECENTLY"))
            assertTrue(openedDir.exists())
        }
    }

    @Test
    fun deleteStaleCasesEvictsLeastRecentlyOpenedCasesUntilCacheFitsTheLimit() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18197
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8197, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.cleanup.reserveLastDays", "10")
            cfg.put("io.smileinspector.cacheservice.cleanup.maxCacheSizeMb", "3")
            environment { config = cfg }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            val repo = CasesRepository
            val oneMb = 1024 * 1024
            val now = LocalDateTime.now()
            listOf(
                Triple("OPENED-5D", CaseSyncStatus.INSYNC, now.minusDays(5)),
                Triple("OPENED-3D", CaseSyncStatus.INSYNC, now.minusDays(3)),
                Triple("OPENED-2D", CaseSyncStatus.INSYNC, now.minusDays(2)),
                Triple("NOT-UPLOADED-9D", CaseSyncStatus.NOTSYNC, now.minusDays(9)),
                Triple("OPENED-1H", CaseSyncStatus.INSYNC, now.minusHours(1)),
            ).forEach { (id, status, openedAt) ->
                repo.upsert(CaseRecord(id, id, Clock.System.now().toString(), status))
                setCaseTimes(id, lastTouchedAt = openedAt)
                createCaseDirWithFile(id, oneMb)
            }

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNull(repo.findByCode("OPENED-5D"))
            assertNull(repo.findByCode("OPENED-3D"))
            assertNotNull(repo.findByCode("OPENED-2D"), "eviction must stop as soon as the cache fits the limit")
            assertNotNull(repo.findByCode("NOT-UPLOADED-9D"), "a case with changes not uploaded yet must never be evicted")
            assertNotNull(repo.findByCode("OPENED-1H"))
            val baseDir = LocalFileStorage.createAndGetLocalDirectory()
            assertFalse(File(baseDir, "OPENED-5D").exists())
            assertFalse(File(baseDir, "OPENED-3D").exists())
            assertTrue(File(baseDir, "OPENED-2D").exists())
        }
    }

    @Test
    fun deleteStaleCasesNeverEvictsCaseOpenedWithinTheLastDayEvenOverTheLimit() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18198
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8198, schedulingEnabled = false)
            cfg.put("io.smileinspector.cacheservice.cleanup.maxCacheSizeMb", "1")
            environment { config = cfg }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            val repo = CasesRepository
            repo.upsert(CaseRecord("JUST-OPENED", "Just opened", Clock.System.now().toString(), CaseSyncStatus.INSYNC))
            setCaseTimes("JUST-OPENED", lastTouchedAt = LocalDateTime.now().minusHours(2))
            val dir = createCaseDirWithFile("JUST-OPENED", 3 * 1024 * 1024)

            AsyncCaseSynchronizationManager.deleteStaleCases()

            assertNotNull(repo.findByCode("JUST-OPENED"))
            assertTrue(dir.exists())
        }
    }

    @Test
    fun uploadLogsProgressAndFinalSizeWithSpeed() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18203
        val fileKey = "big.bin"
        val stub = RemoteCaseApiStub(port = remotePort, diffUploadKeys = listOf(fileKey))
        CloudApi.useHttpClient(stub.createClient())
        val logs = captureSyncLogs()
        try {
            testApplication {
                val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8203, schedulingEnabled = false)
                cfg.put("io.smileinspector.cacheservice.transferProgressLogIntervalMillis", "0")
                environment { config = cfg }
                application(Application::module)
                TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

                val caseId = "UPLOAD-LOG-1"
                val content = ByteArray(512 * 1024) { (it % 251).toByte() }
                CasesRepository.upsert(CaseRecord(caseId, "Upload logging", null, CaseSyncStatus.NOTSYNC))
                val info = LocalFileStorage.saveFileFromStream(caseId, fileKey, content.inputStream())
                FilesRepository.upsert(
                    FileRecord(
                        uid = UUID.randomUUID(),
                        key = fileKey,
                        caseId = caseId,
                        checksum = info.checksum,
                        fileSize = info.fileSize,
                        fileUpdatedAt = Clock.System.now().toString()
                    )
                )

                AsyncCaseSynchronizationManager.syncCaseUnderLock(caseId, GlobalSyncCredentials)

                assertContentEquals(content, stub.uploadedBodies[fileKey])
                val messages = logs.list.map { it.formattedMessage }
                val progress = messages.filter { it.startsWith("Uploading '$fileKey' for case $caseId: ") }
                assertTrue(progress.isNotEmpty(), "upload progress must be logged, got: $messages")
                assertTrue(progress.all { Regex(""".*: \d+/${content.size}B, last \d+s at \d+KB/s""").matches(it) }, "unexpected progress format: $progress")
                assertTrue(progress.last().contains(": ${content.size}/${content.size}B"), "last progress line must reach the full size: ${progress.last()}")
                assertTrue(
                    messages.any { Regex("""Uploaded '$fileKey' \(uid=.+, ${content.size}B\) for case $caseId in \d+ms \(speed=\d+KB/s\)""").matches(it) },
                    "final upload line must carry size and speed, got: $messages"
                )
            }
        } finally {
            logs.stop()
            (LoggerFactory.getLogger("AsyncCaseSynchronizationManager") as Logger).detachAppender(logs)
        }
    }

    private fun captureSyncLogs(): ListAppender<ILoggingEvent> {
        val logger = LoggerFactory.getLogger("AsyncCaseSynchronizationManager") as Logger
        return ListAppender<ILoggingEvent>().also {
            it.start()
            logger.addAppender(it)
        }
    }

    @Test
    fun findNextCaseAndSyncLeavesCaseNotSyncWhenSomeUploadsFail() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18186
        val stub = RemoteCaseApiStub(
            port = remotePort,
            diffUploadKeys = listOf("ok.bin", "bad.bin"),
            failUploadPaths = setOf("bad.bin")
        )
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort, localPort = 8186)
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "UPLOAD-PARTIAL-1"
            CasesRepository.upsert(CaseRecord(caseId, "Upload partial", null, CaseSyncStatus.NOTSYNC))

            val nowIso = Clock.System.now().toString()
            for (key in listOf("ok.bin", "bad.bin")) {
                LocalFileStorage.saveFileFromStream(caseId, key, "content-$key".byteInputStream())
                FilesRepository.upsert(
                    FileRecord(
                        uid = UUID.randomUUID(),
                        key = key,
                        caseId = caseId,
                        checksum = "checksum-$key",
                        fileSize = 10,
                        fileUpdatedAt = nowIso
                    )
                )
            }

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            assertEquals(
                CaseSyncStatus.NOTSYNC,
                CasesRepository.findByCode(caseId)?.status,
                "a case must not be marked INSYNC when some of its files failed to upload, but it must stay retryable rather than burn error attempts"
            )
        }
    }

    @Test
    fun matchLocalWithRemoteFilesReturnsOnlyValidMatchesToProperFields() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18104
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort)
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val caseId = "CASE-MATCH-1"
            val casesRepo = CasesRepository
            casesRepo.upsert(CaseRecord(caseId, "Case $caseId", null, CaseSyncStatus.NOTSYNC))

            // Prepare DB: case record and three files (two valid with checksum+size, one invalid)
            val nowIso = Clock.System.now().toString()
            val filesRepo = FilesRepository
            val file1 = FileRecord(
                uid = UUID.randomUUID(),
                key = "dir/a.txt",
                caseId = caseId,
                checksum = "abc123",
                fileSize = 100,
                fileUpdatedAt = nowIso
            )
            val file2 = FileRecord(
                uid = UUID.randomUUID(),
                key = "dir/b.txt",
                caseId = caseId,
                checksum = "def456",
                fileSize = 200,
                fileUpdatedAt = nowIso
            )
            val fileWithoutMeta = FileRecord(
                uid = UUID.randomUUID(),
                key = "dir/c.txt",
                caseId = caseId,
                checksum = null,
                fileSize = null,
                fileUpdatedAt = nowIso
            )

            filesRepo.upsert(file1)
            filesRepo.upsert(file2)
            filesRepo.upsert(fileWithoutMeta)

            val uploaded = listOf(
                PresignedUrlResponseItemDto(uid = "remote-uid-1", filePath = file1.key, url = "http://u1"),
                PresignedUrlResponseItemDto(uid = "remote-uid-2", filePath = file2.key, url = "http://u2"),
                PresignedUrlResponseItemDto(uid = "remote-uid-3", filePath = "dir/missing.txt", url = "http://u3"),
            )

            assertFailsWith<IllegalStateException> {
                AsyncCaseSynchronizationManager.matchLocalToRemoteFiles(caseId, uploaded)
            }
        }
    }

    @Test
    fun findNextCaseAndSyncUpdatesStatusToInSync() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18103
        val stub = RemoteCaseApiStub(port = remotePort)
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            val cfg = TestUtils.testConfig(remotePort = remotePort)
            environment { config = cfg }
            application(Application::module)

            val client = TestUtils.createJsonClient(this)
            TestUtils.setAuthTokens(client)

            val repo = CasesRepository
            val caseId = "SYNC-1"
            repo.upsert(CaseRecord(caseId, "To Sync", null, CaseSyncStatus.NOTSYNC))

            AsyncCaseSynchronizationManager.findNextCaseAndSync()

            val updated = repo.findByCode(caseId)
            assertNotNull(updated)
            assertEquals(CaseSyncStatus.INSYNC, updated.status)
        }
    }
}
