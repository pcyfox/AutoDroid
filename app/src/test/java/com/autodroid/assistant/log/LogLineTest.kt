package com.autodroid.assistant.log

import com.autodroid.assistant.task.StopReason
import java.time.OffsetDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogLineTest {

    @Test
    fun userStopLineIsExactJson() {
        val line = encode(
            LogEvent.Terminal(task = 0, reason = StopReason.UserStop),
            "2026-12-02T19:30:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-02T19:30:00+08:00","task":0,"tool":"-","result":"stop:UserStop"}""",
            line,
        )
        assertRoundTrip(
            line = line,
            t = "2026-12-02T19:30:00+08:00",
            task = 0,
            tool = "-",
            result = "stop:UserStop",
        )
    }

    @Test
    fun uncaughtLineIsExactJson() {
        val line = encode(
            LogEvent.Uncaught(task = 0, exceptionClass = "java.lang.IllegalStateException"),
            "2026-12-02T19:31:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-02T19:31:00+08:00","task":0,"tool":"-","result":"fail:Uncaught:java.lang.IllegalStateException"}""",
            line,
        )
        assertRoundTrip(
            line = line,
            t = "2026-12-02T19:31:00+08:00",
            task = 0,
            tool = "-",
            result = "fail:Uncaught:java.lang.IllegalStateException",
        )
    }

    @Test
    fun argAndMsAreOmittedWhenAbsent() {
        val line = LogLine.encode(
            LogRecord(
                t = "2026-12-02T19:30:00+08:00",
                task = 0,
                tool = "-",
                arg = null,
                result = "stop:UserStop",
                ms = null,
            ),
        )
        val parsed = JSONObject(line)

        assertFalse(parsed.has("arg"))
        assertFalse(parsed.has("ms"))
        assertEquals(setOf("t", "task", "tool", "result"), parsed.keys().asSequence().toSet())
    }

    @Test
    fun argAndMsRoundTripWhenPresent() {
        val line = LogLine.encode(
            LogRecord(
                t = "2026-12-02T19:32:00+08:00",
                task = 1,
                tool = "tap_node",
                arg = "node:4",
                result = "ok",
                ms = 120,
            ),
        )

        assertEquals(
            """{"t":"2026-12-02T19:32:00+08:00","task":1,"tool":"tap_node","arg":"node:4","result":"ok","ms":120}""",
            line,
        )
        val parsed = JSONObject(line)
        assertEquals("node:4", parsed.getString("arg"))
        assertEquals(120, parsed.getInt("ms"))
        assertEquals("ok", parsed.getString("result"))
        assertEquals("tap_node", parsed.getString("tool"))
        assertEquals(1, parsed.getInt("task"))
    }

    @Test
    fun completedLineIsOk() {
        val line = encode(
            LogEvent.Terminal(task = 1, reason = null),
            "2026-12-02T19:33:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-02T19:33:00+08:00","task":1,"tool":"-","result":"ok"}""",
            line,
        )
        assertRoundTrip(
            line = line,
            t = "2026-12-02T19:33:00+08:00",
            task = 1,
            tool = "-",
            result = "ok",
        )
    }

    @Test
    fun trailingFailureCarriesCauseInResult() {
        val line = encode(
            LogEvent.Terminal(
                task = 2,
                reason = StopReason.TrailingObservationFailed,
                cause = StopReason.DumpFailed,
            ),
            "2026-12-02T19:34:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-02T19:34:00+08:00","task":2,"tool":"-","result":"fail:TrailingObservationFailed:DumpFailed"}""",
            line,
        )
        assertRoundTrip(
            line = line,
            t = "2026-12-02T19:34:00+08:00",
            task = 2,
            tool = "-",
            result = "fail:TrailingObservationFailed:DumpFailed",
        )
    }

    @Test
    fun toolLineKeepsSixFieldShape() {
        val line = encode(
            LogEvent.Tool(task = 1, tool = "tap_node", arg = "node:4", ms = 120),
            "2026-12-02T19:35:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-02T19:35:00+08:00","task":1,"tool":"tap_node","arg":"node:4","result":"ok","ms":120}""",
            line,
        )
        val parsed = JSONObject(line)
        assertEquals(
            setOf("t", "task", "tool", "arg", "result", "ms"),
            parsed.keys().asSequence().toSet(),
        )
    }

    @Test
    fun observationLineOmitsArg() {
        val line = encode(
            LogEvent.Tool(task = 1, tool = "get_screen", ms = 2400),
            "2026-12-02T19:36:00+08:00",
        )

        val parsed = JSONObject(line)
        assertFalse(parsed.has("arg"))
        assertEquals("ok", parsed.getString("result"))
        assertEquals(2400, parsed.getInt("ms"))
    }

    @Test
    fun inputChannelUnavailableIsStopLine() {
        val line = encode(
            LogEvent.Terminal(task = 3, reason = StopReason.InputChannelUnavailable),
            "2026-12-03T20:00:00+08:00",
        )

        assertEquals(
            """{"t":"2026-12-03T20:00:00+08:00","task":3,"tool":"-","result":"stop:InputChannelUnavailable"}""",
            line,
        )
        assertRoundTrip(
            line = line,
            t = "2026-12-03T20:00:00+08:00",
            task = 3,
            tool = "-",
            result = "stop:InputChannelUnavailable",
        )
    }

    private fun encode(event: LogEvent, time: String): String {
        return LogLine.encode(LogLine.record(event, OffsetDateTime.parse(time)))
    }

    private fun assertRoundTrip(line: String, t: String, task: Int, tool: String, result: String) {
        val parsed = JSONObject(line)
        assertEquals(t, parsed.getString("t"))
        assertEquals(task, parsed.getInt("task"))
        assertEquals(tool, parsed.getString("tool"))
        assertEquals(result, parsed.getString("result"))
        assertFalse(parsed.has("arg"))
        assertFalse(parsed.has("ms"))
    }
}
