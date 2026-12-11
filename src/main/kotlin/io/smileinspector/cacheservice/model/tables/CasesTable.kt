package io.smileinspector.cacheservice.model.tables

import io.smileinspector.cacheservice.model.CaseSyncStatus
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.datetime

object CasesTable : Table(name = "cases") {
    val caseId = varchar("caseId", length = 255)
    val name = varchar("name", length = 255)
    val lastSyncTime = varchar("lastSyncTime", length = 50).nullable()
    val attempts = long("attempts").default(0L)
    val status = enumerationByName<CaseSyncStatus>("status", length = 20)
        .default(CaseSyncStatus.NOTSYNC)
    val localModifiedAt = datetime("localModifiedAt").nullable()
    val lastTouchedAt = datetime("lastTouchedAt").nullable()
    val isSyncingLocally = bool("isSyncingLocally").default(false)
    val ownerUserUid = varchar("ownerUserUid", length = 255).nullable()

    init {
        index(isUnique = true, caseId)
    }
    override val primaryKey = PrimaryKey(caseId)
}
