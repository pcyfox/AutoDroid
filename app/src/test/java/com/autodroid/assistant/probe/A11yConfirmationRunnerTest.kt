package com.autodroid.assistant.probe

import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A11yConfirmationRunnerTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun recordsEachCombinationAndWritesOnce() = runBlocking {
        for (mask in 0 until 8) {
            val root = folder.newFolder("combo-$mask")
            val checks = FakeChecks().apply {
                coexistsResult = mask and 1 != 0
                launcherResult = LauncherReadResult(
                    passed = mask and 2 != 0,
                    packageName = "bitpit.launcher",
                    visibleNodeCount = 30,
                )
                writesResult = mask and 4 != 0
            }
            val store = store(root)
            val runner = runner(checks, store)

            val result = runner.run()

            assertNotNull("mask $mask", result)
            val run = result!!
            val expected = run.confirmation
            assertEquals("mask $mask", mask and 1 != 0, expected.coexistsWithScene)
            assertEquals("mask $mask", mask and 2 != 0, expected.readsLauncherNodes)
            assertEquals("mask $mask", mask and 4 != 0, expected.writesChineseText)
            assertTrue("mask $mask", run.saved)
            assertEquals(
                "mask $mask",
                if (expected.allPassed) {
                    A11yConfirmationState.Confirmed
                } else {
                    A11yConfirmationState.Failed
                },
                store.state.value,
            )
            assertEquals(expected, parseConfirmation(confirmationFile(root).readText()))
            assertEquals(
                listOf("confirmation.json"),
                File(root, "a11y").listFiles()?.map { it.name },
            )
        }
    }

    @Test
    fun checksRunInFixedOrder() = runBlocking {
        val checks = FakeChecks()
        val runner = runner(checks, store(folder.newFolder()))

        runner.run()

        // 第 3 项在本应用前台，必须排在第 2 项回桌面之前。
        assertEquals(
            listOf("coexists", "writes", "launcher", "coexists"),
            checks.calls,
        )
    }

    @Test
    fun notReadyDoesNotStartOrWrite() = runBlocking {
        val root = folder.newFolder()
        val checks = FakeChecks().apply { ready = false }
        val store = store(root)
        val runner = runner(checks, store)

        assertEquals(StartResult.ServiceNotConnected, runner.start())
        assertNull(runner.run())

        assertEquals(A11yConfirmationState.Unconfirmed, store.state.value)
        assertNull(store.confirmation.value)
        assertFalse(File(root, "a11y").exists())
        assertTrue(checks.calls.isEmpty())
    }

    @Test
    fun midRunDisconnectRecordsFalseForTheWholeFirstItem() = runBlocking {
        val root = folder.newFolder()
        val checks = FakeChecks().apply {
            coexistsResults = ArrayDeque(listOf(true, false))
        }
        val store = store(root)
        val runner = runner(checks, store)

        val result = runner.run()

        assertNotNull(result)
        val run = result!!
        assertFalse(run.confirmation.coexistsWithScene)
        assertTrue(run.confirmation.readsLauncherNodes)
        assertTrue(run.confirmation.writesChineseText)
        assertEquals(A11yConfirmationState.Failed, store.state.value)
        assertEquals(
            run.confirmation,
            parseConfirmation(confirmationFile(root).readText()),
        )
    }

    @Test
    fun failedSaveReturnsFalseAndKeepsTheOldState() = runBlocking {
        val root = folder.newFolder()
        val store = store(root)
        val old = store.newConfirmation(true, true, true)
        assertTrue(store.save(old))
        val tmp = File(root, "a11y/confirmation.json.tmp")
        assertTrue(tmp.mkdirs())
        File(tmp, "keep").writeText("x")
        val before = confirmationFile(root).readText()
        val runner = runner(FakeChecks(), store)

        val result = runner.run()

        assertNotNull(result)
        val run = result!!
        assertFalse(run.saved)
        assertTrue(run.confirmation.allPassed)
        assertEquals(A11yConfirmationState.Confirmed, store.state.value)
        assertEquals(old, store.confirmation.value)
        assertEquals(before, confirmationFile(root).readText())
    }

    @Test
    fun secondStartWhileRunningIsRejected() = runBlocking {
        val root = folder.newFolder()
        val checks = FakeChecks()
        val gate = CompletableDeferred<Unit>()
        checks.gate = gate
        val store = store(root)
        val runner = runner(checks, store)

        assertEquals(StartResult.Started, runner.start())
        assertTrue(runner.running.value)
        assertEquals(StartResult.AlreadyRunning, runner.start())

        gate.complete(Unit)

        assertFalse(runner.running.value)
        assertEquals(
            listOf("coexists", "writes", "launcher", "coexists"),
            checks.calls,
        )
        assertNotNull(runner.lastRun.value)
        assertTrue(confirmationFile(root).isFile)
        assertEquals(
            listOf("confirmation.json"),
            File(root, "a11y").listFiles()?.map { it.name },
        )
    }

    @Test
    fun runningResetsWhenRunReturnsNullAndCanRestart() = runBlocking {
        val checks = FakeChecks().apply {
            readyResults = ArrayDeque(listOf(true, false))
        }
        val root = folder.newFolder()
        val runner = runner(checks, store(root))

        assertEquals(StartResult.Started, runner.start())
        assertFalse(runner.running.value)
        assertNull(runner.lastRun.value)
        assertFalse(File(root, "a11y").exists())

        checks.readyResults = ArrayDeque(listOf(true, true))
        assertEquals(StartResult.Started, runner.start())

        assertFalse(runner.running.value)
        assertNotNull(runner.lastRun.value)
        assertTrue(confirmationFile(root).isFile)
    }

    @Test
    fun launcherValuesStayInLastRunOnly() = runBlocking {
        val root = folder.newFolder()
        val checks = FakeChecks().apply {
            launcherResult = LauncherReadResult(true, "bitpit.launcher", 30)
        }
        val runner = runner(checks, store(root))

        assertEquals(StartResult.Started, runner.start())
        val last = runner.lastRun.value
        assertNotNull(last)
        val run = last!!
        assertEquals("bitpit.launcher", run.launcherPackage)
        assertEquals(30, run.visibleNodeCount)
        val text = confirmationFile(root).readText()
        assertFalse(text.contains("bitpit"))
        assertFalse(text.contains("visible"))
    }

    private fun runner(
        checks: ConfirmationChecks,
        store: A11yConfirmationStore,
    ): A11yConfirmationRunner = A11yConfirmationRunner(
        checks = checks,
        store = store,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    private fun store(root: File): A11yConfirmationStore = A11yConfirmationStore(
        file = confirmationFile(root),
        build = BUILD,
        clock = Clock.fixed(Instant.parse("2026-12-03T02:00:00Z"), ZoneOffset.ofHours(8)),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun confirmationFile(root: File): File =
        File(root, "a11y/confirmation.json")

    private class FakeChecks : ConfirmationChecks {
        var ready = true
        var readyResults: ArrayDeque<Boolean>? = null
        var coexistsResult = true
        var coexistsResults: ArrayDeque<Boolean>? = null
        var launcherResult = LauncherReadResult(true, "bitpit.launcher", 30)
        var writesResult = true
        var gate: CompletableDeferred<Unit>? = null
        val calls = mutableListOf<String>()

        override fun isReady(): Boolean =
            readyResults?.removeFirstOrNull() ?: ready

        override suspend fun coexistsWithScene(): Boolean {
            calls += "coexists"
            gate?.await()
            return coexistsResults?.removeFirstOrNull() ?: coexistsResult
        }

        override suspend fun readsLauncherNodes(): LauncherReadResult {
            calls += "launcher"
            return launcherResult
        }

        override suspend fun writesChineseText(): Boolean {
            calls += "writes"
            return writesResult
        }
    }

    private companion object {
        const val BUILD = "CP3A.261005.005"
    }
}
