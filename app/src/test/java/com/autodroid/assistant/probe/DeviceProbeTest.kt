package com.autodroid.assistant.probe

import com.autodroid.assistant.exec.ShellResult
import com.autodroid.assistant.exec.ShellRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceProbeTest {

    @Test
    fun noRootStopsWithoutExec() {
        val runner = FakeShellRunner(hasRoot = false, result = enforcingResult())
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.NoRoot, status)
        assertEquals(0, runner.execCalls)
    }

    @Test
    fun enforcingBecomesAvailable() {
        val runner = FakeShellRunner(hasRoot = true, result = enforcingResult())
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.Available, status)
        assertEquals(1, runner.execCalls)
    }

    @Test
    fun permissiveBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(0, "Permissive\n", "", timedOut = false, cancelled = false))
    }

    @Test
    fun timeoutBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(-1, "", "", timedOut = true, cancelled = false))
    }

    @Test
    fun cancelledBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(-1, "", "", timedOut = false, cancelled = true))
    }

    @Test
    fun nonZeroExitBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(1, "Enforcing\n", "", timedOut = false, cancelled = false))
    }

    @Test
    fun emptyStdoutBecomesSelinuxNotEnforcing() {
        assertSelinuxNotEnforcing(ShellResult(0, "", "", timedOut = false, cancelled = false))
    }

    private fun assertSelinuxNotEnforcing(result: ShellResult) {
        val runner = FakeShellRunner(hasRoot = true, result = result)
        val status = runBlocking { DeviceProbe(runner).check() }

        assertEquals(DeviceStatus.SelinuxNotEnforcing, status)
        assertEquals(1, runner.execCalls)
    }

    private fun enforcingResult() = ShellResult(0, "Enforcing\n", "", timedOut = false, cancelled = false)

    private class FakeShellRunner(
        private val hasRoot: Boolean,
        private val result: ShellResult,
    ) : ShellRunner {

        var execCalls = 0

        override suspend fun ensureRootShell(): Boolean = hasRoot

        override suspend fun exec(command: String, timeoutSec: Int): ShellResult {
            execCalls++
            return result
        }
    }
}
