package com.autodroid.assistant.log

import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UncaughtExceptionLoggerTest {

    @Test
    fun logKeepsClassNameAndCallsPreviousHandler() {
        val screenText = "请输入密码-不要写入日志"
        val log = RecordingLog()
        var called = false
        val logger = UncaughtExceptionLogger(log, Thread.UncaughtExceptionHandler { _, _ -> called = true })

        logger.uncaughtException(Thread.currentThread(), IllegalStateException(screenText))

        val event = log.events.single() as LogEvent.Uncaught
        assertEquals(0, event.task)
        assertEquals("java.lang.IllegalStateException", event.exceptionClass)
        val line = LogLine.encode(
            LogLine.record(event, OffsetDateTime.parse("2026-12-02T19:31:00+08:00")),
        )
        assertFalse(line.contains(screenText))
        assertTrue(line.contains("fail:Uncaught:java.lang.IllegalStateException"))
        assertTrue(called)
    }

    @Test
    fun taskNumberComesFromSupplier() {
        val log = RecordingLog()
        val logger = UncaughtExceptionLogger(log, null) { 7 }

        logger.uncaughtException(Thread.currentThread(), IllegalStateException("x"))

        val event = log.events.single() as LogEvent.Uncaught
        assertEquals(7, event.task)
    }

    @Test
    fun previousHandlerRunsWhenAppendBlockingThrows() {
        val log = RecordingLog()
        log.failure = Error("disk")
        var called = false
        val logger = UncaughtExceptionLogger(log, Thread.UncaughtExceptionHandler { _, _ -> called = true })

        logger.uncaughtException(Thread.currentThread(), IllegalStateException("界面文字"))

        assertTrue(called)
    }

    private class RecordingLog : LogSink {
        val events = mutableListOf<LogEvent>()
        var failure: Throwable? = null

        override suspend fun append(event: LogEvent) {
            failure?.let { throw it }
            events += event
        }

        override fun appendBlocking(event: LogEvent) {
            failure?.let { throw it }
            events += event
        }
    }
}
