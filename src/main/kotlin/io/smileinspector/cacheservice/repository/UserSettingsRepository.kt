package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.model.tables.UserSettingsTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.andWhere
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.transactions.transaction

object UserSettingsRepository {
    suspend fun get(key: String): String? = withContext(Dispatchers.IO) {
        transaction { retrieve(key) }
    }

    suspend fun set(key: String, value: String): Int = withContext(Dispatchers.IO) {
        transaction { upsert(key, value) }
    }

    suspend fun delete(key: String): Int = withContext(Dispatchers.IO) {
        transaction { UserSettingsTable.deleteWhere { UserSettingsTable.key eq key } }
    }

    fun retrieve(key: String): String? {
        return UserSettingsTable
            .selectAll()
            .andWhere { UserSettingsTable.key eq key }
            .map { it[UserSettingsTable.value] }
            .singleOrNull()
    }

    fun upsert(key: String, value: String): Int {
        val updated = UserSettingsTable.update({ UserSettingsTable.key eq key }) {
            it[UserSettingsTable.value] = value
        }
        return if (updated == 0) {
            UserSettingsTable.insert {
                it[UserSettingsTable.key] = key
                it[UserSettingsTable.value] = value
            }
            1
        } else updated
    }
}
