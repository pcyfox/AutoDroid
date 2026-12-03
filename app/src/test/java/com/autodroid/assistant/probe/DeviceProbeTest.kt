package com.autodroid.assistant.probe

import com.autodroid.assistant.exec.ShellResult
import com.autodroid.assistant.exec.ShellRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceProbeTest {

    @Test
    fun noRootStopsWithoutExec() {
        val runner = FakeShellRunner(hasRoot = false, results = listOf(enforcingResult()))
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.NoRoot, status)
        assertEquals(0, runner.execCalls)
    }

    @Test
    fun enforcingBecomesAvailable() {
        val runner = FakeShellRunner(hasRoot = true, results = listOf(enforcingResult()))
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.Available, status)
        assertEquals(1, runner.execCalls)
    }

    @Test
    fun permissiveBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(0, "Permissive\n", "", timedOut = false, cancelled = false))
    }

    @Test
    fun nonZeroExitBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(1, "Enforcing\n", "", timedOut = false, cancelled = false))
    }

    @Test
    fun emptyStdoutBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(0, "", "", timedOut = false, cancelled = false))
    }

    @Test
    fun timeoutKeepsPreviousStatus() {
        assertKeepsAvailable(ShellResult(-1, "", "", timedOut = true, cancelled = false))
    }

    @Test
    fun cancelledKeepsPreviousStatus() {
        assertKeepsAvailable(ShellResult(-1, "", "", timedOut = false, cancelled = true))
    }

    private fun assertSelinuxNotEnforcing(result: ShellResult) {
        val runner = FakeShellRunner(hasRoot = true, results = listOf(result))
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.SelinuxNotEnforcing, status)
        assertEquals(1, runner.execCalls)
    }

    /** 先成功一次让状态变成 Available，再让 getenforce 被取消或超时，状态必须保持。 */
    private fun assertKeepsAvailable(laterResult: ShellResult) {
        val runner = FakeShellRunner(hasRoot = true, results = listOf(enforcingResult(), laterResult))
        val probe = DeviceProbe(runner)
        assertEquals(DeviceStatus.Available, runBlocking { probe.check() })
        assertEquals(DeviceStatus.Available, runBlocking { probe.check() })

        assertEquals(DeviceStatus.Available, probe.status.value)
        assertEquals(2, runner.execCalls)
    }

    private fun enforcingResult() = ShellResult(0, "Enforcing\n", "", timedOut = false, cancelled = false)

    private class FakeShellRunner(
        private val hasRoot: Boolean,
        private val results: List<ShellResult>,
    ) : ShellRunner {

        var execCalls = 0

        override suspend fun ensureRootShell(): Boolean = hasRoot

        override suspend fun exec(command: String, timeoutSec: Int): ShellResult {
            val result = results[execCalls.coerceAtMost(results.lastIndex)]
            execCalls++
            return result
        }

        override fun close() {
        }
    }
}
