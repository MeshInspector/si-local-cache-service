package io.smileinspector.cacheservice.model.tables

import org.jetbrains.exposed.sql.Table

object UserSettingsTable : Table("settings") {
    val key = varchar("key", 100)
    val value = text("value")
    val updatedAt = long("updated_at").clientDefault { System.currentTimeMillis() }

    override val primaryKey = PrimaryKey(key)
    init {
        index(isUnique = true, key)
    }
}