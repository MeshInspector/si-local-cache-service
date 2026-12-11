package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.model.tables.UserTokensTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.andWhere
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update

object UserTokensRepository {

    suspend fun get(userUid: String): AuthTokenDto? = withContext(Dispatchers.IO) {
        transaction {
            UserTokensTable
                .selectAll()
                .andWhere { UserTokensTable.userUid eq userUid }
                .firstOrNull()
                ?.let {
                    AuthTokenDto(
                        accessToken = it[UserTokensTable.accessToken],
                        refreshToken = it[UserTokensTable.refreshToken],
                        expiresAtMs = it[UserTokensTable.expiresAtMs],
                    )
                }
        }
    }

    suspend fun upsert(userUid: String, token: AuthTokenDto): Int = withContext(Dispatchers.IO) {
        transaction {
            val now = System.currentTimeMillis()
            val updated = UserTokensTable.update({ UserTokensTable.userUid eq userUid }) {
                it[UserTokensTable.accessToken] = token.accessToken
                it[UserTokensTable.refreshToken] = token.refreshToken
                it[UserTokensTable.expiresAtMs] = token.expiresAtMs
                it[UserTokensTable.updatedAt] = now
            }
            if (updated == 0) {
                try {
                    UserTokensTable.insert {
                        it[UserTokensTable.userUid] = userUid
                        it[UserTokensTable.accessToken] = token.accessToken
                        it[UserTokensTable.refreshToken] = token.refreshToken
                        it[UserTokensTable.expiresAtMs] = token.expiresAtMs
                        it[UserTokensTable.updatedAt] = now
                    }
                    1
                } catch (e: ExposedSQLException) {
                    UserTokensTable.update({ UserTokensTable.userUid eq userUid }) {
                        it[UserTokensTable.accessToken] = token.accessToken
                        it[UserTokensTable.refreshToken] = token.refreshToken
                        it[UserTokensTable.expiresAtMs] = token.expiresAtMs
                        it[UserTokensTable.updatedAt] = now
                    }
                }
            } else updated
        }
    }

    suspend fun delete(userUid: String): Int = withContext(Dispatchers.IO) {
        transaction { UserTokensTable.deleteWhere { UserTokensTable.userUid eq userUid } }
    }

    suspend fun isEmpty(): Boolean = withContext(Dispatchers.IO) {
        transaction { UserTokensTable.selectAll().limit(1).empty() }
    }
}
