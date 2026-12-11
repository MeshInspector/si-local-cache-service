package io.smileinspector.cacheservice.config

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.config.MapApplicationConfig
import io.mockk.every
import io.mockk.mockk
import io.smileinspector.cacheservice.BuildInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppConfigTest {

    private fun load(): AppConfig {
        val env = mockk<ApplicationEnvironment>()
        every { env.config } returns MapApplicationConfig("smileinspector.apiBaseUrl" to "http://api")
        return AppConfig.load(env)
    }

    @Test
    fun `reported service version is the version the build was stamped with`() {
        assertEquals(BuildInfo.VERSION, load().metadata.serviceVersion)
    }

    @Test
    fun `build version is usable as a log field`() {
        assertTrue(BuildInfo.VERSION.isNotBlank())
        assertFalse(BuildInfo.VERSION.startsWith("v"))
    }
}
