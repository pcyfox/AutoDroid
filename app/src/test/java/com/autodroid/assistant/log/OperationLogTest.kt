package com.autodroid.assistant.log

import com.autodroid.assistant.task.StopReason
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.time.Clock
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OperationLogTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun appendKeepsFileOrder() = runBlocking {
        val log = newLog()
        log.append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))
        log.append(LogEvent.Uncaught(task = 0, exceptionClass = "java.lang.IllegalStateException"))

        val lines = log.snapshot()

        assertEquals(2, lines.size)
        assertTrue(lines[0].contains(""""result":"stop:UserStop""""))
        assertTrue(lines[1].contains(""""result":"fail:Uncaught:java.lang.IllegalStateException""""))
        assertEquals(lines, logFile().readLines())
    }

    @Test
    fun lineOlderThanSevenDaysIsDroppedAndExactSevenDaysStays() = runBlocking {
        val now = "2026-12-02T19:30:00+08:00"
        val eightDays = "2026-11-24T19:30:00+08:00"
        val sevenDays = "2026-11-25T19:30:00+08:00"
        val file = logFile()
        file.parentFile!!.mkdirs()
        file.writeText(
            line(eightDays, "stop:Old") + "\n" + line(sevenDays, "stop:Kept") + "\n",
        )
        val log = newLog(now)

        log.append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))

        val text = file.readText()
        assertFalse(text.contains(eightDays))
        assertTrue(text.contains(sevenDays))
        assertTrue(text.contains(""""result":"stop:UserStop""""))
        assertFalse(tmpFile().exists())
    }

    @Test
    fun snapshotRewritesExpiredLines() = runBlocking {
        val now = "2026-12-02T19:30:00+08:00"
        val old = "2026-11-24T19:30:00+08:00"
        val fresh = line(now, "stop:UserStop")
        val file = logFile()
        file.parentFile!!.mkdirs()
        file.writeText(line(old, "stop:Old") + "\n" + fresh + "\n")

        val lines = newLog(now).snapshot()

        assertEquals(listOf(fresh), lines)
        assertEquals(fresh + "\n", file.readText())
    }

    @Test
    fun snapshotOnMissingFileDoesNotCreateTheLog() = runBlocking {
        val lines = newLog().snapshot()

        assertTrue(lines.isEmpty())
        assertFalse(logFile().parentFile!!.exists())
        assertFalse(logFile().exists())
    }

    @Test
    fun snapshotReadFailureKeepsOriginalBytes() = runBlocking {
        val file = logFile()
        file.parentFile!!.mkdirs()
        val payload = "keep-these-bytes\n".toByteArray()
        file.writeBytes(payload)
        Files.setPosixFilePermissions(file.toPath(), emptySet())
        try {
            assertTrue(newLog().snapshot().isEmpty())
            assertFalse(tmpFile().exists())
        } finally {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }

        assertArrayEquals(payload, file.readBytes())
    }

    @Test
    fun appendReturnsWhenWriteFails() = runBlocking {
        val file = logFile()
        val log = newLog()
        log.append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))
        val before = file.readBytes()
        assertTrue(file.setWritable(false))
        try {
            log.append(LogEvent.Uncaught(task = 0, exceptionClass = "java.lang.IllegalStateException"))
        } finally {
            file.setWritable(true)
        }

        assertArrayEquals(before, file.readBytes())
        assertFalse(tmpFile().exists())
    }

    @Test
    fun appendNearOneMebibyteDropsTheOldestLine() = runBlocking {
        val now = "2026-12-02T19:30:00+08:00"
        val max = 1024 * 1024
        val newerSize = 8 * 1024
        val oldest = lineOfSize(now, "old-0-", max - newerSize)
        val newer = lineOfSize(now, "new-1-", newerSize)
        val file = logFile()
        file.parentFile!!.mkdirs()
        file.writeText(oldest + "\n" + newer + "\n")
        assertEquals(max.toLong(), file.length())

        newLog(now).append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))

        val text = file.readText()
        assertTrue(file.length() <= max)
        assertFalse(text.contains("old-0-"))
        assertTrue(text.contains("new-1-"))
        assertTrue(text.contains(""""result":"stop:UserStop""""))
        assertTrue(text.trimEnd().lines().last().contains(""""result":"stop:UserStop""""))
    }

    @Test
    fun unparseableFirstLineIsRewritten() = runBlocking {
        val now = "2026-12-02T19:30:00+08:00"
        val fresh = line(now, "stop:UserStop")
        val file = logFile()
        file.parentFile!!.mkdirs()
        file.writeText("not-json\n$fresh\n")

        newLog(now).append(LogEvent.Uncaught(task = 0, exceptionClass = "java.lang.IllegalStateException"))

        val text = file.readText()
        assertFalse(text.contains("not-json"))
        assertTrue(text.contains(fresh))
        assertTrue(text.contains("fail:Uncaught:java.lang.IllegalStateException"))
    }

    @Test
    fun clearDeletesLogFilesAndKeepsDirectory() = runBlocking {
        val log = newLog()
        log.append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))
        tmpFile().writeText("partial\n")

        assertTrue(log.clear())

        assertFalse(logFile().exists())
        assertFalse(tmpFile().exists())
        assertTrue(logFile().parentFile!!.isDirectory)
    }

    @Test
    fun deleteRemovesDirectoryAndLeavesSiblingFile() = runBlocking {
        val log = newLog()
        log.append(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))
        val sibling = File(folder.root, "other.txt")
        sibling.writeText("keep")

        assertTrue(log.delete())
        assertFalse(logFile().parentFile!!.exists())
        assertEquals("keep", sibling.readText())
        assertTrue(log.delete())
    }

    @Test
    fun appendBlockingDoesNotCompact() = runBlocking {
        val now = "2026-12-02T19:30:00+08:00"
        val old = "2026-11-24T19:30:00+08:00"
        val file = logFile()
        file.parentFile!!.mkdirs()
        file.writeText(line(old, "stop:Old") + "\n")

        newLog(now).appendBlocking(LogEvent.Terminal(task = 0, reason = StopReason.UserStop))

        val text = file.readText()
        assertTrue(text.contains(old))
        assertTrue(text.contains(""""result":"stop:UserStop""""))
    }

    private fun newLog(time: String = "2026-12-02T19:30:00+08:00"): OperationLog {
        return OperationLog(logFile(), clockAt(time), Dispatchers.Unconfined)
    }

    private fun logFile(): File = File(folder.root, "logs/ops.jsonl")

    private fun tmpFile(): File = File(folder.root, "logs/ops.jsonl.tmp")

    private fun clockAt(text: String): Clock {
        val time = OffsetDateTime.parse(text)
        return Clock.fixed(time.toInstant(), time.offset)
    }

    private fun line(time: String, result: String): String {
        return """{"t":"$time","task":0,"tool":"-","result":"$result"}"""
    }

    private fun lineOfSize(time: String, marker: String, totalBytes: Int): String {
        val prefix = """{"t":"$time","task":0,"tool":"-","arg":"$marker"""
        val suffix = """","result":"ok"}"""
        val pad = totalBytes - prefix.toByteArray().size - suffix.toByteArray().size - 1
        check(pad >= 0)
        return prefix + "a".repeat(pad) + suffix
    }
}
