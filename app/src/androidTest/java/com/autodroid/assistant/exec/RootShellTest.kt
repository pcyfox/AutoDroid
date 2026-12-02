package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootShellTest {

    @Test
    fun rootShellRunsIdInMagiskDomain() = runBlocking {
        assertTrue(RootShell.ensureRootShell())

        val result = RootShell.exec("id")

        assertEquals(0, result.exitCode)
        assertFalse(result.timedOut)
        assertFalse(result.cancelled)
        assertTrue(result.stdout.contains("uid=0"))
        assertTrue(result.stdout.contains("u:r:magisk:s0"))
    }

    @Test
    fun timeoutClosesShellAndNextCommandRebuilds() = runBlocking {
        assertTrue(RootShell.ensureRootShell())

        val timedOut = RootShell.exec("sleep 20", timeoutSec = 1)

        assertEquals(-1, timedOut.exitCode)
        assertTrue(timedOut.timedOut)
        assertFalse(timedOut.cancelled)

        val after = RootShell.exec("getenforce")
        assertEquals(0, after.exitCode)
        assertEquals("Enforcing", after.stdout.trim())
    }

    @Test
    fun externalCloseCancelsRunningCommandAndNextCommandRebuilds() = runBlocking {
        assertTrue(RootShell.ensureRootShell())

        val running = async(start = CoroutineStart.UNDISPATCHED) {
            RootShell.exec("sleep 20")
        }

        val shell = withContext(Dispatchers.IO) {
            repeat(100) {
                val cached = Shell.getCachedShell()
                if (cached != null && cached.isAlive()) {
                    return@withContext cached
                }
                Thread.sleep(100)
            }
            error("cached shell never became alive")
        }
        // Give the command time to reach the shell before the external close.
        delay(1000)
        shell.close()

        val cancelled = running.await()
        assertEquals(-1, cancelled.exitCode)
        assertTrue(cancelled.cancelled)
        assertFalse(cancelled.timedOut)

        val after = RootShell.exec("getenforce")
        assertEquals(0, after.exitCode)
        assertEquals("Enforcing", after.stdout.trim())
    }
}
