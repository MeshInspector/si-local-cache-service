package io.smileinspector.cacheservice

import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import io.smileinspector.cacheservice.auth.GlobalSyncCredentials
import io.smileinspector.cacheservice.external.CloudApi
import io.smileinspector.cacheservice.model.CaseSyncStatus
import io.smileinspector.cacheservice.repository.CasesRepository
import io.smileinspector.cacheservice.repository.FilesRepository
import io.smileinspector.cacheservice.repository.entity.CaseRecord
import io.smileinspector.cacheservice.repository.entity.FileRecord
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.sync.AsyncCaseSynchronizationManager
import io.smileinspector.cacheservice.sync.SyncBackgroundScope
import io.smileinspector.cacheservice.testutil.RemoteCaseApiStub
import io.smileinspector.cacheservice.testutil.StreamedDownload
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Clock
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadStreamingITest {

    @BeforeTest
    fun setup() {
        SyncBackgroundScope.init()
        CloudApi.resetHttpClient()
    }

    @Test
    fun downloadedFileIsWrittenToDiskWhileBodyIsStillArriving() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18201
        val caseId = "streamCase1"
        val fileKey = "upper.ply"
        val firstHalf = ByteArray(256 * 1024) { 1 }
        val secondHalf = ByteArray(256 * 1024) { 2 }
        val body = ByteChannel()
        val stub = RemoteCaseApiStub(remotePort, diffDownloadKeys = listOf(fileKey), downloadStreams = mapOf(fileKey to StreamedDownload(512L * 1024) { body }))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8201, schedulingEnabled = false) }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            val sync = launch(Dispatchers.IO) { AsyncCaseSynchronizationManager.syncCaseUnderLock(caseId, GlobalSyncCredentials) }

            body.writeFully(firstHalf)
            body.flush()
            val caseDir = File(LocalFileStorage.createAndGetLocalDirectory(), caseId)
            withTimeout(10_000) {
                while (partialFiles(caseDir).none { it.length() >= firstHalf.size }) delay(20)
            }
            body.writeFully(secondHalf)
            body.flushAndClose()
            sync.join()

            val saved = File(LocalFileStorage.formFullFilePath(LocalFileStorage.createAndGetLocalDirectory(), caseId, fileKey))
            assertContentEquals(firstHalf + secondHalf, saved.readBytes())
            assertEquals(saved.length(), FilesRepository.findByCaseIdAndKey(caseId, fileKey)?.fileSize)
            assertTrue(partialFiles(caseDir).isEmpty(), "no partial file must be left after a successful download")
        }
    }

    @Test
    fun brokenDownloadKeepsPreviousFileAndItsRecord() = runBlocking {
        TestUtils.setTempHomeDir()
        val remotePort = 18202
        val caseId = "brokenDownloadCase1"
        val fileKey = "upper.ply"
        val previousBytes = ByteArray(4096) { 7 }
        val body = ByteChannel()
        val stub = RemoteCaseApiStub(remotePort, diffDownloadKeys = listOf(fileKey), downloadStreams = mapOf(fileKey to StreamedDownload(previousBytes.size * 2L) { body }))
        CloudApi.useHttpClient(stub.createClient())
        testApplication {
            environment { config = TestUtils.testConfig(remotePort = remotePort, localPort = 8202, schedulingEnabled = false) }
            application(Application::module)
            TestUtils.setAuthTokens(TestUtils.createJsonClient(this))

            CasesRepository.upsert(CaseRecord(caseId, "Broken download", null, CaseSyncStatus.NOTSYNC))
            val previousInfo = LocalFileStorage.saveFileFromStream(caseId, fileKey, previousBytes.inputStream())
            FilesRepository.upsert(
                FileRecord(
                    uid = UUID.randomUUID(),
                    key = fileKey,
                    caseId = caseId,
                    checksum = previousInfo.checksum,
                    fileSize = previousInfo.fileSize,
                    fileUpdatedAt = Clock.System.now().toString()
                )
            )

            val sync = launch(Dispatchers.IO) { AsyncCaseSynchronizationManager.syncCaseUnderLock(caseId, GlobalSyncCredentials) }
            body.writeFully(ByteArray(64 * 1024) { 9 })
            body.flush()
            body.cancel(IOException("connection reset"))
            sync.join()

            val caseDir = File(LocalFileStorage.createAndGetLocalDirectory(), caseId)
            val saved = File(LocalFileStorage.formFullFilePath(LocalFileStorage.createAndGetLocalDirectory(), caseId, fileKey))
            assertContentEquals(previousBytes, saved.readBytes())
            assertEquals(previousInfo.checksum, FilesRepository.findByCaseIdAndKey(caseId, fileKey)?.checksum)
            assertEquals(CaseSyncStatus.ERROR, CasesRepository.findByCode(caseId)?.status)
            assertTrue(partialFiles(caseDir).isEmpty(), "no partial file must be left after a broken download")
        }
    }

    private fun partialFiles(caseDir: File): List<File> =
        caseDir.listFiles()?.filter { it.name.endsWith(".~part") }.orEmpty()
}
