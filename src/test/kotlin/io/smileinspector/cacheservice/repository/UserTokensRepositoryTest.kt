package io.smileinspector.cacheservice.repository

import io.smileinspector.cacheservice.db.DatabaseFactory
import io.smileinspector.cacheservice.dto.AuthTokenDto
import io.smileinspector.cacheservice.testutil.TestUtils
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserTokensRepositoryTest {

    @Test
    fun upsertThenGetReturnsStoredTriple() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()

        assertTrue(UserTokensRepository.isEmpty())
        assertNull(UserTokensRepository.get("user-1"))

        UserTokensRepository.upsert("user-1", AuthTokenDto("a1", "r1", 111L))
        val stored = UserTokensRepository.get("user-1")

        assertEquals("a1", stored?.accessToken)
        assertEquals("r1", stored?.refreshToken)
        assertEquals(111L, stored?.expiresAtMs)
        assertFalse(UserTokensRepository.isEmpty())
    }

    @Test
    fun upsertOverwritesExistingRowForSameUserUid() = runBlocking {
        TestUtils.setTempHomeDir()
        DatabaseFactory.initForTest()

        UserTokensRepository.upsert("user-2", AuthTokenDto("a1", "r1", 1L))
        UserTokensRepository.upsert("user-2", AuthTokenDto("a2", "r2", 2L))

        val stored = UserTokensRepository.get("user-2")
        assertEquals("a2", stored?.accessToken)
        assertEquals("r2", stored?.refreshToken)
        assertEquals(2L, stored?.expiresAtMs)
    }
}
