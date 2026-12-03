package com.autodroid.assistant.task

import com.autodroid.assistant.probe.DeviceStatus
import com.autodroid.assistant.skill.OpenWlan
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskEngineStopTest {

    @Test
    fun stopDuringCheckingKeepsProbeStatusAndStops() {
        EngineFixture().use { f ->
            assertEquals(DeviceStatus.Available, runBlocking { f.probe.check() })
            f.shell.blockGetEnforce = true
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.commands.any { it == "getenforce" } }

                val start = System.nanoTime()
                f.engine.stop(StopReason.UserStop)
                val terminal = runBlocking { job.await() }
                val elapsedMs = (System.nanoTime() - start) / 1_000_000

                assertEquals(TaskTerminal(TaskState.Stopped, StopReason.UserStop), terminal)
                assertEquals(DeviceStatus.Available, f.probe.status.value)
                assertEquals(1, f.shell.closeCalls.get())
                assertOneTerminal(f)
                assertStoppingBeforeStopped(f)
                assertTrue("stop took ${elapsedMs}ms", elapsedMs < 2_000)
                assertEquals(0, f.shell.dumpCount)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun stopDuringObservingInterruptsBlockingDump() {
        EngineFixture().use { f ->
            f.shell.blockDumpAt = FakeTaskShell.ALWAYS
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.dumpCount == 1 }

                val start = System.nanoTime()
                f.engine.stop(StopReason.UserStop)
                val terminal = runBlocking { job.await() }
                val elapsedMs = (System.nanoTime() - start) / 1_000_000

                assertEquals(TaskTerminal(TaskState.Stopped, StopReason.UserStop), terminal)
                assertEquals(TaskState.Stopped, f.engine.state.value)
                assertEquals(1, f.shell.closeCalls.get())
                assertOneTerminal(f)
                assertStoppingBeforeStopped(f)
                assertTrue("stop took ${elapsedMs}ms", elapsedMs < 2_000)
                assertFalse(f.shell.commands.any { it.startsWith("am start") })

                val commandsAtStop = f.shell.commands.size
                Thread.sleep(150)
                assertEquals(commandsAtStop, f.shell.commands.size)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun stopDuringLocalSkillInterruptsBlockingCommand() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.home())
            f.shell.blockOpenSettings = true
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.commands.any { it.startsWith("am start") } }

                f.engine.stop(StopReason.UserStop)
                val terminal = runBlocking { job.await() }

                assertEquals(TaskTerminal(TaskState.Stopped, StopReason.UserStop), terminal)
                assertOneTerminal(f)
                assertStoppingBeforeStopped(f)
                assertEquals(1, f.shell.closeCalls.get())
                assertEquals(1, f.engine.progress.value.observations)
                assertEquals(0, f.engine.progress.value.actions)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun stopDuringTrailingObservationIsNotFailure() {
        EngineFixture().use { f ->
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = false),
            )
            f.shell.blockDumpAt = 5
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.dumpCount == 5 }

                f.engine.stop(StopReason.UserStop)
                val terminal = runBlocking { job.await() }

                assertEquals(TaskTerminal(TaskState.Stopped, StopReason.UserStop), terminal)
                assertOneTerminal(f)
                assertEquals(StopReason.UserStop, f.log.terminals().single().reason)
                assertEquals(3, f.shell.commands.count { it.startsWith("input tap") })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun secondStartIsRejectedWhileRunning() {
        EngineFixture().use { f ->
            f.shell.blockDumpAt = FakeTaskShell.ALWAYS
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.dumpCount == 1 }

                val rejected = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }
                val rejectedPhrase = runBlocking { f.engine.start(TaskRequest("打开 WLAN")) }

                assertNull(rejected)
                assertNull(rejectedPhrase)
                assertEquals(1, f.engine.currentTaskNumber)
                assertEquals(0, f.log.terminals().size)

                f.engine.stop(StopReason.UserStop)
                runBlocking { job.await() }
                assertOneTerminal(f)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun startIsRejectedWhileStopping() {
        EngineFixture().use { f ->
            f.shell.blockDumpAt = FakeTaskShell.ALWAYS
            val gate = TerminalGate()
            f.log.terminalGate = gate
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.dumpCount == 1 }

                f.engine.stop(StopReason.UserStop)
                assertTrue(gate.started.await(2, TimeUnit.SECONDS))
                assertEquals(TaskState.Stopping, f.engine.state.value)

                val rejected = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }
                assertNull(rejected)
                assertEquals(1, f.engine.currentTaskNumber)

                gate.release.countDown()
                assertEquals(
                    TaskTerminal(TaskState.Stopped, StopReason.UserStop),
                    runBlocking { job.await() },
                )
                assertOneTerminal(f)
            } finally {
                f.log.terminalGate = null
                scope.cancel()
            }
        }
    }

    @Test
    fun stopWhenIdleDoesNothing() {
        EngineFixture().use { f ->
            f.engine.stop(StopReason.UserStop)

            assertEquals(TaskState.Idle, f.engine.state.value)
            assertNull(f.stopController.reason.value)
            assertTrue(f.log.events.isEmpty())
            assertEquals(0, f.shell.closeCalls.get())
        }
    }

    @Test
    fun repeatedStopWritesOneTerminalLine() {
        EngineFixture().use { f ->
            f.shell.blockDumpAt = FakeTaskShell.ALWAYS
            val scope = newScope()
            try {
                val job = scope.async { f.engine.startProcedure(OpenWlan.NAME) }
                awaitUntil { f.shell.dumpCount == 1 }

                f.engine.stop(StopReason.UserStop)
                f.engine.stop(StopReason.ScreenUnclear)
                runBlocking { job.await() }

                assertOneTerminal(f)
                assertEquals(StopReason.UserStop, f.log.terminals().single().reason)
                assertEquals(0, f.engine.progress.value.actions)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun assertOneTerminal(f: EngineFixture) {
        assertEquals(1, f.log.terminals().size)
        assertEquals(TaskState.Stopped, f.engine.state.value)
        assertEquals(
            TaskTerminal(TaskState.Stopped, StopReason.UserStop),
            f.engine.lastTerminal.value,
        )
    }

    /** 停止中必须在已停止之前出现。 */
    private fun assertStoppingBeforeStopped(f: EngineFixture) {
        val states = f.states.toList()
        val stopping = states.indexOf(TaskState.Stopping)
        val stopped = states.lastIndexOf(TaskState.Stopped)
        assertTrue("states=$states", stopping >= 0)
        assertTrue("states=$states", stopped > stopping)
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun awaitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("condition not met within ${timeoutMs}ms")
    }
}
