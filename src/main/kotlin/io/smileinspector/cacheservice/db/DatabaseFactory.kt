package io.smileinspector.cacheservice.db

import io.ktor.server.application.ApplicationEnvironment
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import io.smileinspector.cacheservice.model.tables.CasesTable
import io.smileinspector.cacheservice.model.tables.FilesTable
import io.smileinspector.cacheservice.model.tables.UserSettingsTable
import io.smileinspector.cacheservice.model.tables.UserTokensTable
import io.smileinspector.cacheservice.storage.LocalFileStorage
import java.io.File

object DatabaseFactory {
    fun init(environment: ApplicationEnvironment) {
        val dbFileName = environment.config.propertyOrNull("db.fileName")?.getString()
            ?: "cacheservice.db"
        val driver = environment.config.propertyOrNull("db.driver")?.getString() ?: "org.sqlite.JDBC"
        connect(dbFileName, driver)
    }

    fun initForTest() {
        LocalFileStorage.resetBaseDirForTest()
        connect("cacheservice.db", "org.sqlite.JDBC")
    }

    private fun connect(dbFileName: String, driver: String) {
        val dbDir = LocalFileStorage.createAndGetLocalDirectory()
        val dbFile = File(dbDir, dbFileName)
        val url = "jdbc:sqlite:${dbFile.absolutePath}?foreign_keys=on&journal_mode=WAL&busy_timeout=5000"
        Database.connect(url = url, driver = driver)

        transaction {
            SchemaUtils.createMissingTablesAndColumns(CasesTable, FilesTable, UserSettingsTable, UserTokensTable)
        }
    }
}
