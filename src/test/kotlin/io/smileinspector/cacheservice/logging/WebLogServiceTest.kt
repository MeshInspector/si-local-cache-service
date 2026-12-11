package io.smileinspector.cacheservice.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.IThrowableProxy
import ch.qos.logback.classic.spi.ThrowableProxy
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WebLogServiceTest {

    @Test
    fun `levelName covers all standard levels`() {
        assertEquals("TRACE", WebLogService.levelName(Level.TRACE))
        assertEquals("DEBUG", WebLogService.levelName(Level.DEBUG))
        assertEquals("INFO",  WebLogService.levelName(Level.INFO))
        assertEquals("WARN",  WebLogService.levelName(Level.WARN))
        assertEquals("ERROR", WebLogService.levelName(Level.ERROR))
    }

    @Test
    fun `levelName falls back to INFO for unknown levels`() {
        assertEquals("INFO", WebLogService.levelName(Level.OFF))
        @Suppress("DEPRECATION")
        assertEquals("INFO", WebLogService.levelName(Level.ALL))
    }

    @Test
    fun `isoTimestamp formats epoch ms as ISO-8601 UTC`() {
        val epoch = 1_704_164_645_678L
        assertEquals("2024-01-02T03:04:05.678Z", WebLogService.isoTimestamp(epoch))
    }

    @Test
    fun `buildMessage returns plain message when no exception`() {
        val ev = stubEvent(message = "hello world")
        assertEquals("hello world", WebLogService.buildMessage(ev))
    }

    @Test
    fun `buildMessage appends exception class, message and stack`() {
        val ex = IllegalStateException("boom").apply {
            stackTrace = arrayOf(
                StackTraceElement("Cls", "doIt", "MyClass.kt", 42),
                StackTraceElement("Cls", "call", "Other.kt", 7),
            )
        }
        val ev = stubEvent(message = "failed", throwable = ThrowableProxy(ex))
        val out = WebLogService.buildMessage(ev)
        assertTrue(out.startsWith("failed\n"))
        assertTrue(out.contains("java.lang.IllegalStateException: boom"))
        assertTrue(out.contains("\tat Cls.doIt(MyClass.kt:42)"), "frame 1 missing in:\n$out")
        assertTrue(out.contains("\tat Cls.call(Other.kt:7)"), "frame 2 missing in:\n$out")
    }

    @Test
    fun `encodeBatch produces SI-shaped JSON with all required fields`() {
        val item = LogItem(
            timestamp = "2024-01-02T03:04:05.678Z",
            logLevel = "WARN",
            serviceName = "lcs",
            serviceVersion = "1.2.3",
            platform = "desktop",
            environment = "qa",
            message = "queue almost full",
        )
        val payload = HttpLogTransport.encodeBatch(listOf(item))
        val root: JsonObject = Json.parseToJsonElement(payload.toString(Charsets.UTF_8)).jsonObject
        val items = root["items"]!!.jsonArray
        assertEquals(1, items.size)

        val parsed = items[0].jsonObject
        assertEquals("2024-01-02T03:04:05.678Z", parsed["timestamp"]!!.jsonPrimitive.content)
        assertEquals("WARN",                      parsed["logLevel"]!!.jsonPrimitive.content)
        assertEquals("lcs",                       parsed["serviceName"]!!.jsonPrimitive.content)
        assertEquals("1.2.3",                     parsed["serviceVersion"]!!.jsonPrimitive.content)
        assertEquals("desktop",                   parsed["platform"]!!.jsonPrimitive.content)
        assertEquals("qa",                        parsed["environment"]!!.jsonPrimitive.content)
        assertEquals("queue almost full",         parsed["message"]!!.jsonPrimitive.content)
        assertEquals(
            setOf("timestamp", "logLevel", "serviceName", "serviceVersion", "platform", "environment", "message"),
            parsed.keys,
        )
    }

    @Test
    fun `encodeBatch escapes special characters via kotlinx_serialization`() {
        val item = logItem(message = "line1\nline2 \"quoted\" \\back")
        val payload = HttpLogTransport.encodeBatch(listOf(item))
        val parsed = Json.parseToJsonElement(payload.toString(Charsets.UTF_8))
            .jsonObject["items"]!!.jsonArray[0].jsonObject
        assertEquals("line1\nline2 \"quoted\" \\back", parsed["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun `customFields is populated from MDC and omitted when empty`() {
        val cfg = WebLogService.Config(
            transport = FakeTransport(TransportResult.Success),
            tokenProvider = { null },
            serviceName = "lcs",
            serviceVersion = "0",
            envName = "test",
            platform = "test",
        )
        with(WebLogService.Companion) {
            val withMdc = stubEvent(message = "m", mdc = mapOf("caseCode" to "CASE-42"))
                .toLogItem(cfg)
            val withoutMdc = stubEvent(message = "m").toLogItem(cfg)
            assertEquals(mapOf("caseCode" to "CASE-42"), withMdc.customFields)
            assertEquals(null, withoutMdc.customFields)

            val payload = HttpLogTransport.encodeBatch(listOf(withoutMdc))
            val parsed = Json.parseToJsonElement(payload.toString(Charsets.UTF_8))
                .jsonObject["items"]!!.jsonArray[0].jsonObject
            assertTrue("customFields" !in parsed.keys, "customFields must be omitted from JSON when null")
        }
    }

    @Test
    fun `encodeBatch preserves event order across the batch`() {
        val items = (0 until 5).map { logItem(message = "evt-$it") }
        val payload = HttpLogTransport.encodeBatch(items)
        val parsed = Json.parseToJsonElement(payload.toString(Charsets.UTF_8))
            .jsonObject["items"]!!.jsonArray
        assertEquals(
            listOf("evt-0", "evt-1", "evt-2", "evt-3", "evt-4"),
            parsed.map { it.jsonObject["message"]!!.jsonPrimitive.content },
        )
    }

    @Test
    fun `append over capacity drops events and increments dropped counter`() {
        val appender = WebLogService().apply {
            context = LoggerContext()
            maxQueueSize = 3
            start()
        }
        try {
            // 5 offers into a 3-slot queue → 2 drops (no consumer = no executor = no drains).
            repeat(5) { appender.doAppend(stubEvent(message = "evt-$it")) }
            assertEquals(2L, appender.droppedCount.get())
        } finally {
            appender.stop()
        }
    }

    @Test
    fun `configure is idempotent w_r_t the scope`() {
        val appender = WebLogService().apply { context = LoggerContext(); start() }
        try {
            val cfg = config(
                transport = FakeTransport(TransportResult.Success),
                tokenProvider = { "tok" },
                flushIntervalSec = 60,
            )
            appender.configure(cfg)
            val first = appender.scope.get()
            assertNotNull(first, "scope must be created on first configure()")

            appender.configure(cfg.copy(serviceVersion = "different"))
            assertSame(first, appender.scope.get())
        } finally {
            appender.stop()
        }
    }

    @Test
    fun `ship reports Unauthorized as failed`() = runBlocking {
        val transport = FakeTransport(TransportResult.Unauthorized)
        val appender = WebLogService().apply { context = LoggerContext(); start() }
        try {
            val ok = appender.ship(
                cfg = config(transport = transport, tokenProvider = { null }),
                events = listOf(stubEvent(message = "x")),
                token = "stale-token",
            )
            assertFalse(ok, "Unauthorized must be reported as a failed ship")
            assertEquals(1, transport.calls.size, "transport must be called exactly once")
        } finally {
            appender.stop()
        }
    }

    @Test
    fun `ship reports Failure as failed`() = runBlocking {
        val transport = FakeTransport(TransportResult.Failure("boom"))
        val appender = WebLogService().apply { context = LoggerContext(); start() }
        try {
            val ok = appender.ship(
                cfg = config(transport = transport, tokenProvider = { null }),
                events = listOf(stubEvent(message = "x")),
                token = "tok",
            )
            assertFalse(ok)
            assertEquals(1, transport.calls.size)
        } finally {
            appender.stop()
        }
    }

    private fun config(
        transport: LogTransport,
        tokenProvider: suspend () -> String?,
        serviceName: String = "lcs",
        serviceVersion: String = "0.0.0",
        envName: String = "test",
        platform: String = "test",
        batchSize: Int = 20,
        flushIntervalSec: Long = 10,
    ) = WebLogService.Config(
        transport = transport,
        tokenProvider = tokenProvider,
        serviceName = serviceName,
        serviceVersion = serviceVersion,
        envName = envName,
        platform = platform,
        batchSize = batchSize,
        flushIntervalSec = flushIntervalSec,
    )

    private fun logItem(
        message: String,
        timestamp: String = "2024-01-02T03:04:05.678Z",
        logLevel: String = "INFO",
    ) = LogItem(
        timestamp = timestamp,
        logLevel = logLevel,
        serviceName = "lcs",
        serviceVersion = "0",
        platform = "desktop",
        environment = "dev",
        message = message,
    )

    private fun stubEvent(
        timestampMs: Long = 0L,
        eventLevel: Level = Level.INFO,
        message: String = "",
        throwable: IThrowableProxy? = null,
        mdc: Map<String, String> = emptyMap(),
    ): ILoggingEvent {
        val ev = mockk<ILoggingEvent>()
        every { ev.timeStamp } returns timestampMs
        every { ev.level } returns eventLevel
        every { ev.formattedMessage } returns message
        every { ev.throwableProxy } returns throwable
        every { ev.mdcPropertyMap } returns mdc
        return ev
    }

    private class FakeTransport(private val result: TransportResult) : LogTransport {
        val calls = mutableListOf<List<LogItem>>()
        override suspend fun send(items: List<LogItem>, token: String, requestTimeout: Duration): TransportResult {
            calls += items
            return result
        }
    }
}
