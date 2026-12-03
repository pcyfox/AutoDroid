package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandOutputTest {

    @Test
    fun successNeedsOutputUnlessEmptyIsAllowed() {
        assertNull(commandError(result(stdout = ""), allowsEmptyStdout = true))
        assertEquals(
            ExecError.CommandFailed,
            commandError(result(stdout = ""), allowsEmptyStdout = false),
        )
    }

    @Test
    fun whitespaceOnlyStdoutCountsAsEmpty() {
        assertNull(commandError(result(stdout = " \n\t "), allowsEmptyStdout = true))
        assertEquals(
            ExecError.CommandFailed,
            commandError(result(stdout = "\n"), allowsEmptyStdout = false),
        )
    }

    @Test
    fun nonZeroExitIsCommandFailed() {
        assertEquals(
            ExecError.CommandFailed,
            commandError(result(exitCode = 1, stdout = "ok"), allowsEmptyStdout = true),
        )
    }

    @Test
    fun timeoutWinsOverExitCode() {
        assertEquals(
            ExecError.CommandTimeout,
            commandError(result(exitCode = -1, timedOut = true), allowsEmptyStdout = true),
        )
    }

    @Test
    fun stderrDoesNotChangeTheResult() {
        assertNull(
            commandError(
                result(stdout = "ok", stderr = "grep: Broken pipe"),
                allowsEmptyStdout = false,
            ),
        )
    }

    @Test
    fun resolvedComponentSkipsTheBriefHeader() {
        val stdout = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n" +
            "com.google.android.deskclock/com.android.deskclock.DeskClock"

        assertEquals(
            "com.google.android.deskclock/com.android.deskclock.DeskClock",
            parseResolvedComponent(stdout),
        )
    }

    @Test
    fun resolvedComponentAcceptsShorthand() {
        assertEquals(
            "com.autodroid.assistant/.ui.MainActivity",
            parseResolvedComponent("com.autodroid.assistant/.ui.MainActivity"),
        )
    }

    @Test
    fun resolvedComponentRejectsNoActivityFound() {
        assertNull(parseResolvedComponent("No activity found"))
        assertNull(parseResolvedComponent(""))
    }

    private fun result(
        exitCode: Int = 0,
        stdout: String = "",
        stderr: String = "",
        timedOut: Boolean = false,
        cancelled: Boolean = false,
    ) = ShellResult(
        exitCode = exitCode,
        stdout = stdout,
        stderr = stderr,
        timedOut = timedOut,
        cancelled = cancelled,
    )
}
