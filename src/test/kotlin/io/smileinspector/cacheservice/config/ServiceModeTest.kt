package io.smileinspector.cacheservice.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServiceModeTest {

    @Test
    fun missingOrBlankModeMeansLocal() {
        assertEquals(LcsMode.LOCAL, ServiceMode.parse(null))
        assertEquals(LcsMode.LOCAL, ServiceMode.parse(""))
        assertEquals(LcsMode.LOCAL, ServiceMode.parse("local"))
    }

    @Test
    fun networkModeIsCaseInsensitive() {
        assertEquals(LcsMode.NETWORK, ServiceMode.parse("network"))
        assertEquals(LcsMode.NETWORK, ServiceMode.parse(" Network "))
    }

    @Test
    fun unknownModeStopsStartup() {
        assertFailsWith<IllegalStateException> { ServiceMode.parse("cluster") }
    }
}
