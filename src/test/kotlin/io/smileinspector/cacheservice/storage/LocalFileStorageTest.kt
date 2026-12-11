package io.smileinspector.cacheservice.storage

import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalFileStorageTest {

    @Test
    fun saveFileFromStreamWritesFullContentAndChecksum() = runBlocking {
        TestUtils.setTempHomeDir()
        val baseDir = LocalFileStorage.createAndGetLocalDirectory()
        val caseId = "atomicCase2"
        val fileKey = "a.bin"
        val info = LocalFileStorage.saveFileFromStream(caseId, fileKey, ByteArrayInputStream(ByteArray(1024) { 7 }))
        assertEquals(1024L, info.fileSize)
        assertEquals(44, info.checksum.length)

        val target = File(LocalFileStorage.formFullFilePath(baseDir, caseId, fileKey))
        assertTrue(target.exists(), "destination file must exist after a successful write")
        assertEquals(1024L, target.length())
    }

    @Test
    fun saveFileFromStreamKeepsPreviousFileWhenStreamBreaks() = runBlocking {
        TestUtils.setTempHomeDir()
        val baseDir = LocalFileStorage.createAndGetLocalDirectory()
        val caseId = "brokenStreamCase"
        val fileKey = "upper.ply"
        LocalFileStorage.saveFileFromStream(caseId, fileKey, ByteArrayInputStream(ByteArray(512) { 1 }))
        val brokenStream = object : InputStream() {
            private var sent = 0
            override fun read(): Int = if (sent++ < 100) 2 else throw IOException("connection reset")
        }

        assertFailsWith<IOException> {
            LocalFileStorage.saveFileFromStream(caseId, fileKey, brokenStream)
        }

        val caseDir = File(baseDir, caseId)
        val target = File(LocalFileStorage.formFullFilePath(baseDir, caseId, fileKey))
        assertTrue(target.readBytes().all { it == 1.toByte() } && target.length() == 512L, "previous file must stay intact")
        assertEquals(listOf(target.name), caseDir.list()?.toList(), "no partial file must be left behind")
    }

    @Test
    fun caseSizeBytesCountsCaseFilesAndItsLocalFolderCopyOnly() = runBlocking {
        TestUtils.setTempHomeDir()
        LocalFileStorage.resetBaseDirForTest()
        val baseDir = LocalFileStorage.createAndGetLocalDirectory()
        File(baseDir, "sizeCase/nested").mkdirs()
        File(baseDir, "sizeCase/a.bin").writeBytes(ByteArray(100))
        File(baseDir, "sizeCase/nested/b.bin").writeBytes(ByteArray(50))
        LocalFileStorage.getLocalCaseFolder("sizeCase").mkdirs()
        File(LocalFileStorage.getLocalCaseFolder("sizeCase"), "a.bin").writeBytes(ByteArray(100))
        File(baseDir, "otherCase").mkdirs()
        File(baseDir, "otherCase/c.bin").writeBytes(ByteArray(1000))

        assertEquals(250L, LocalFileStorage.caseSizeBytes("sizeCase"))
        assertEquals(0L, LocalFileStorage.caseSizeBytes("missingCase"))
    }

    @Test
    fun resolveBaseDirUsesHomeFolderWhenOverrideIsNotSet() {
        val home = TestUtils.setTempHomeDir().toFile()

        val dir = LocalFileStorage.resolveBaseDir(null, home.path)

        assertEquals(home.absoluteFile, dir.parentFile)
    }

    @Test
    fun resolveBaseDirMovesExistingHomeFolderToOverride() {
        val home = TestUtils.setTempHomeDir().toFile()
        val homeDir = LocalFileStorage.resolveBaseDir(null, home.path)
        File(homeDir, "case1").mkdirs()
        File(homeDir, "cacheservice.db").writeText("db")
        val target = File(createTempDirectory("lcs-data-").toFile(), "SmileInspector/LCS/data")

        val dir = LocalFileStorage.resolveBaseDir(target.path, home.path)

        assertEquals(target.absoluteFile, dir)
        assertEquals("db", File(target, "cacheservice.db").readText())
        assertTrue(File(target, "case1").isDirectory)
        assertFalse(homeDir.exists())
    }

    @Test
    fun resolveBaseDirKeepsExistingOverrideFolderUntouched() {
        val home = TestUtils.setTempHomeDir().toFile()
        val homeDir = LocalFileStorage.resolveBaseDir(null, home.path)
        homeDir.mkdirs()
        File(homeDir, "cacheservice.db").writeText("old")
        val target = createTempDirectory("lcs-data-").toFile()
        File(target, "cacheservice.db").writeText("new")

        LocalFileStorage.resolveBaseDir(target.path, home.path)

        assertEquals("new", File(target, "cacheservice.db").readText())
        assertEquals("old", File(homeDir, "cacheservice.db").readText())
    }
}
