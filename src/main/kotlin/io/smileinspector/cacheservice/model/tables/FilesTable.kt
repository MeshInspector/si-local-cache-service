package io.smileinspector.cacheservice.model.tables

import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table

object FilesTable : Table(name = "files") {
    val uid = uuid("uid")
    val key = varchar("key", length = 255)
    val checksum = varchar("checksum", length = 44).nullable()
    val fileSize = long("fileSize").nullable()
    val fileUpdatedAt = varchar("fileUpdatedAt", length = 50)
    val caseId = varchar("caseId", length = 255)
        .references(
            CasesTable.caseId,
            onDelete = ReferenceOption.CASCADE,
            onUpdate = ReferenceOption.CASCADE
        )

    override val primaryKey = PrimaryKey(uid)

    init {
        index(isUnique = true, uid)
        index(isUnique = false, key)
        index(isUnique = false, caseId)
        index(isUnique = true, caseId, key)
    }
}
