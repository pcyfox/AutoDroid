package com.autodroid.assistant.perception

import com.autodroid.assistant.exec.ShellResult
import com.autodroid.assistant.exec.ShellRunner
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDumperTest {

    private val validXml = """
        <hierarchy>
          <node text="AutoDroid" bounds="[0,0][1080,200]" />
        </hierarchy>
    """.trimIndent()

    @Test
    fun successParsesFileAndDeletesIt() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            // 预创建的文件在命令执行时已经存在，且是空的。
            val file = fileOf(command)
            assertTrue("precreated file missing", file.isFile)
            assertEquals("", file.readText())
            file.writeText(validXml, Charsets.UTF_8)
            ok()
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        val observation = (result as DumpResult.Success).observation
        assertEquals(1L, observation.observationId)
        assertEquals(listOf("AutoDroid"), observation.nodes.map { it.text })
        assertEquals(
            listOf("uiautomator dump ${DumpFile.inCache(dir).absolutePath}"),
            runner.commands,
        )
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun staleFileIsDeletedAndReplacedBeforeExec() = withCacheDir { dir ->
        val stale = DumpFile.inCache(dir)
        stale.writeText(validXml.replace("AutoDroid", "stale"), Charsets.UTF_8)
        var seenAtExec = "missing"
        val runner = FakeShell { command ->
            val file = fileOf(command)
            seenAtExec = if (file.isFile) file.readText() else "missing"
            file.writeText(validXml, Charsets.UTF_8)
            ok()
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals("", seenAtExec)
        val observation = (result as DumpResult.Success).observation
        assertEquals(listOf("AutoDroid"), observation.nodes.map { it.text })
    }

    @Test
    fun undeletableStaleFileFailsWithoutRunningCommand() = withCacheDir { dir ->
        // 非空目录让 File.delete() 失败，模拟删不掉的残留。
        val blocker = DumpFile.inCache(dir)
        assertTrue(blocker.mkdirs())
        File(blocker, "keep.txt").writeText("keep")

        val runner = FakeShell { ok() }
        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertTrue(runner.commands.isEmpty())
    }

    @Test
    fun nonZeroExitIsFailedAndFileDeleted() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            fileOf(command).writeText(validXml, Charsets.UTF_8)
            ShellResult(1, "", "error: could not dump", timedOut = false, cancelled = false)
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun timeoutIsFailed() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            fileOf(command).writeText(validXml, Charsets.UTF_8)
            ShellResult(-1, "", "", timedOut = true, cancelled = false)
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun cancelledSkipsParsing() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            // 即使留下了坏 XML，取消也不解析。
            fileOf(command).writeText("<hierarchy><node", Charsets.UTF_8)
            ShellResult(-1, "", "", timedOut = false, cancelled = true)
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Cancelled, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun missingFileIsFailed() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            assertTrue(fileOf(command).delete())
            ok()
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun emptyFileIsFailed() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            fileOf(command).writeText("", Charsets.UTF_8)
            ok()
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun malformedXmlIsFailed() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            fileOf(command).writeText("""<hierarchy><node text="x"></hierarchy>""", Charsets.UTF_8)
            ok()
        }

        val result = runBlocking { ScreenDumper(runner, dir).read() }

        assertEquals(DumpResult.Failed, result)
        assertFalse(DumpFile.inCache(dir).exists())
    }

    @Test
    fun consecutiveReadsIncrementObservationId() = withCacheDir { dir ->
        val runner = FakeShell { command ->
            fileOf(command).writeText(validXml, Charsets.UTF_8)
            ok()
        }
        val dumper = ScreenDumper(runner, dir)

        val first = runBlocking { dumper.read() } as DumpResult.Success
        assertFalse(DumpFile.inCache(dir).exists())
        val second = runBlocking { dumper.read() } as DumpResult.Success
        assertFalse(DumpFile.inCache(dir).exists())

        assertEquals(1L, first.observation.observationId)
        assertEquals(2L, second.observation.observationId)
        assertEquals(2, runner.commands.size)
    }

    @Test
    fun dumpFileDeleteRemovesOnlyDumpFile() = withCacheDir { dir ->
        DumpFile.inCache(dir).writeText(validXml, Charsets.UTF_8)
        val other = File(dir, "other.txt")
        other.writeText("keep", Charsets.UTF_8)

        assertTrue(DumpFile.delete(dir))
        assertFalse(DumpFile.inCache(dir).exists())
        assertTrue(other.isFile)
        // 文件本来就不存在也算成功。
        assertTrue(DumpFile.delete(dir))
    }

    private fun ok() = ShellResult(0, "UI hierchary dumped to: ...", "", timedOut = false, cancelled = false)

    private fun fileOf(command: String): File =
        File(command.removePrefix("uiautomator dump "))

    private fun withCacheDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("screen-dumper-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private class FakeShell(private val onExec: (String) -> ShellResult) : ShellRunner {
        val commands = mutableListOf<String>()

        override suspend fun ensureRootShell(): Boolean = true

        override suspend fun exec(command: String, timeoutSec: Int): ShellResult {
            commands += command
            return onExec(command)
        }

        override fun close() {
        }
    }
}
