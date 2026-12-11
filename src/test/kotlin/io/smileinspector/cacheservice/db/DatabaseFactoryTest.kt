package io.smileinspector.cacheservice.db

import io.ktor.server.testing.createTestEnvironment
import io.smileinspector.cacheservice.storage.LocalFileStorage
import io.smileinspector.cacheservice.testutil.TestUtils
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DatabaseFactoryTest {

    @Test
    fun initEnablesWalJournalMode() {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()

        val mode = transaction {
            exec("PRAGMA journal_mode;") { rs ->
                rs.next()
                rs.getString(1)
            }
        }
        assertEquals("wal", mode?.lowercase())
    }

    @Test
    fun initEnablesBusyTimeout() {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()

        val timeout = transaction {
            exec("PRAGMA busy_timeout;") { rs ->
                rs.next()
                rs.getInt(1)
            }
        }
        assertEquals(5000, timeout)
    }

    @Test
    fun initForTestIsolatesDirectoryAcrossCycles() {
        TestUtils.setTempHomeDir()
        LocalFileStorage.init(createTestEnvironment())

        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        val firstDir = LocalFileStorage.createAndGetLocalDirectory()

        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()
        val secondDir = LocalFileStorage.createAndGetLocalDirectory()

        assertNotEquals(firstDir, secondDir)
    }
}
