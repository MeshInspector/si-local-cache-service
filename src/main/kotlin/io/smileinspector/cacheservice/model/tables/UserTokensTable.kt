package io.smileinspector.cacheservice.model.tables

import org.jetbrains.exposed.sql.Table

object UserTokensTable : Table("user_tokens") {
    val userUid = varchar("userUid", 255)
    val accessToken = text("accessToken")
    val refreshToken = text("refreshToken")
    val expiresAtMs = long("expiresAtMs")
    val updatedAt = long("updatedAt").clientDefault { System.currentTimeMillis() }

    override val primaryKey = PrimaryKey(userUid)
}
