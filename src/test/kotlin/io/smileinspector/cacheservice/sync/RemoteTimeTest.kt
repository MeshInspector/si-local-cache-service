package io.smileinspector.cacheservice.sync

import io.ktor.server.application.ApplicationEnvironment
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.smileinspector.cacheservice.auth.SyncCredentialsProvider
import io.smileinspector.cacheservice.dto.SyncStateResponseDto
import io.smileinspector.cacheservice.external.CloudApi
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import java.nio.channels.UnresolvedAddressException
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RemoteTimeTest {

    @BeforeTest
    fun setUp() {
        RemoteTime.reset()
    }

    @AfterTest
    fun tearDown() {
        unmockkAll()
        RemoteTime.reset()
    }

    private fun assertServerAheadBy(expected: Duration) {
        val actual = RemoteTime.now() - Clock.System.now()
        assertTrue(abs((actual - expected).inWholeMilliseconds) < 500, "expected offset ~$expected, got $actual")
    }

    @Test
    fun `calibrate shifts now to server clock`() {
        val local = Clock.System.now()
        RemoteTime.calibrate(local + 45.seconds, local, local)

        assertServerAheadBy(45.seconds)
    }

    @Test
    fun `calibrate attributes server time to the middle of the request`() {
        val requestStartedAt = Clock.System.now() - 10.seconds
        val responseReceivedAt = Clock.System.now()
        RemoteTime.calibrate(requestStartedAt + 5.seconds, requestStartedAt, responseReceivedAt)

        assertServerAheadBy(Duration.ZERO)
    }

    @Test
    fun `calibrate replaces previous offset`() {
        val local = Clock.System.now()
        RemoteTime.calibrate(local + 45.seconds, local, local)
        RemoteTime.calibrate(local - 3.seconds, local, local)

        assertServerAheadBy((-3).seconds)
    }

    @Test
    fun `init retries until server time is fetched`() = runBlocking {
        mockkObject(CloudApi, SyncCredentialsProvider)
        coEvery { SyncCredentialsProvider.forUserUid(null) } returns null
        var calls = 0
        coEvery { CloudApi.getSyncState(null) } answers {
            calls++
            if (calls < 3) throw UnresolvedAddressException()
            SyncStateResponseDto((Clock.System.now() + 45.seconds).toString())
        }

        RemoteTime.init(mockk<ApplicationEnvironment>(relaxed = true), retryDelay = 1.milliseconds)

        assertTrue(calls == 3, "expected 3 attempts, got $calls")
        assertServerAheadBy(45.seconds)
    }
}
