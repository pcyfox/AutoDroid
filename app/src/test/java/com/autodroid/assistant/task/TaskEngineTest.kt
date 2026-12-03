package com.autodroid.assistant.task

import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.skill.OpenWlan
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskEngineTest {

    @Test
    fun happyPathCompletesWritesPhraseAndLogs() {
        EngineFixture().use { f ->
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = true),
            )

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertEquals(TaskTerminal(TaskState.Completed, null), terminal)
            assertEquals(TaskState.Completed, f.engine.state.value)
            assertEquals(TaskProgress(4, 3, f.engine.progress.value.lastDumpMs), f.engine.progress.value)
            assertEquals(4, f.engine.progress.value.observations)
            assertEquals(3, f.engine.progress.value.actions)
            assertNotNull(f.engine.progress.value.lastDumpMs)

            assertEquals(4, f.log.tools().count { it.tool == "get_screen" })
            assertEquals(1, f.log.tools().count { it.tool == "open_settings" })
            assertEquals(2, f.log.tools().count { it.tool == "tap_node" })
            assertTrue(f.log.tools().all { it.ms != null })
            val terminalEvent = f.log.terminals().single()
            assertNull(terminalEvent.reason)
            assertEquals(1, terminalEvent.task)

            assertTrue(f.states.contains(TaskState.CheckingDevice))
            assertTrue(f.states.contains(TaskState.Observing))
            assertTrue(f.states.contains(TaskState.ExecutingLocalSkill))
            assertFalse(f.states.contains(TaskState.RequestingModel))
            assertFalse(f.states.contains(TaskState.ExecutingTool))

            assertTrue(f.phraseFile.isFile)
            val phrases = JSONObject(f.phraseFile.readText()).getJSONArray("phrases")
            assertEquals(1, phrases.length())
            assertEquals("打开 WLAN", phrases.getJSONObject(0).getString("phrase"))
            assertEquals("OpenWlan", phrases.getJSONObject(0).getString("procedure"))
        }
    }

    @Test
    fun phraseReuseRunsAgainWithoutDuplicate() {
        EngineFixture().use { f ->
            val dumps = arrayOf(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = true),
            )
            f.shell.enqueue(*dumps)
            assertEquals(
                TaskTerminal(TaskState.Completed, null),
                runBlocking { f.engine.startProcedure(OpenWlan.NAME) },
            )

            f.shell.enqueue(*dumps)
            assertEquals(
                TaskTerminal(TaskState.Completed, null),
                runBlocking { f.engine.start(TaskRequest("打开 WLAN")) },
            )

            val phrases = JSONObject(f.phraseFile.readText()).getJSONArray("phrases")
            assertEquals(1, phrases.length())
            assertEquals(2, f.engine.currentTaskNumber)
        }
    }

    @Test
    fun corruptPhraseFileIsNotOverwritten() {
        EngineFixture().use { f ->
            f.phraseFile.parentFile?.mkdirs()
            f.phraseFile.writeText("not json")
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = true),
            )

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertEquals(TaskTerminal(TaskState.Completed, null), terminal)
            assertEquals("not json", f.phraseFile.readText())
        }
    }

    @Test
    fun unknownProcedureInFileDoesNotRun() {
        EngineFixture().use { f ->
            f.phraseFile.parentFile?.mkdirs()
            f.phraseFile.writeText("""{"phrases":[{"phrase":"打开 WLAN","procedure":"Unknown"}]}""")

            val terminal = runBlocking { f.engine.start(TaskRequest("打开 WLAN")) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ApiKeyMissing)
            assertTrue(f.shell.commands.none { it.startsWith("uiautomator") })
        }
    }

    @Test
    fun slotPhraseDoesNotMatch() {
        EngineFixture().use { f ->
            f.phraseFile.parentFile?.mkdirs()
            f.phraseFile.writeText("""{"phrases":[{"phrase":"把亮度调到 {n}","procedure":"SetBrightness"}]}""")

            val terminal = runBlocking { f.engine.start(TaskRequest("把亮度调到 40")) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ApiKeyMissing)
        }
    }

    @Test
    fun noRootFailsWithoutDump() {
        EngineFixture(hasRoot = false).use { f ->
            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.NoRoot)
            assertEquals(0, f.shell.dumpCount)
        }
    }

    @Test
    fun selinuxNotEnforcingFails() {
        EngineFixture(enforcing = false).use { f ->
            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.SelinuxNotEnforcing)
        }
    }

    @Test
    fun buildMismatchStopsBeforeDump() {
        EngineFixture(build = "CP3A.261005.999").use { f ->
            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.BuildMismatch)
            assertEquals(0, f.shell.dumpCount)
        }
    }

    @Test
    fun phraseMissStopsApiKeyMissing() {
        EngineFixture().use { f ->
            val terminal = runBlocking { f.engine.start(TaskRequest("请打开 WLAN")) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ApiKeyMissing)
            assertEquals(0, f.shell.dumpCount)
        }
    }

    @Test
    fun dumpFailureStopsWithDumpFailed() {
        EngineFixture().use { f ->
            f.shell.failDumpAt = 1

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.DumpFailed)
            assertNull(f.log.terminals().single().cause)
        }
    }

    @Test
    fun unchangedStructureStopsWithNoScreenChange() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.home(), TaskScenes.home(clock = "09:31"))

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.NoScreenChange)
            // 动作已经发出，停止发生在动作后的复查。
            assertEquals(1, f.shell.commands.count { it.startsWith("am start") })
        }
    }

    @Test
    fun selectorMissStopsWithScreenUnclear() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.home(), TaskScenes.internetPage(checked = true))

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ScreenUnclear)
        }
    }

    @Test
    fun observationLimitFixtureStops() {
        EngineFixture(budget = { TaskBudget(2, 2) }).use { f ->
            f.shell.enqueue(TaskScenes.home(), TaskScenes.settingsHome())

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ObservationLimit)
            assertEquals(2, f.shell.dumpCount)
        }
    }

    @Test
    fun actionLimitFixtureStops() {
        EngineFixture(budget = { TaskBudget(2, 1) }).use { f ->
            f.shell.enqueue(TaskScenes.home(), TaskScenes.settingsHome())

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.ActionLimit)
            assertEquals(1, f.shell.commands.count { it.startsWith("am start") })
            assertEquals(0, f.shell.commands.count { it.startsWith("input tap") })
        }
    }

    @Test
    fun trailingObservationFailureCarriesCause() {
        EngineFixture().use { f ->
            // 开关已开时，步号 3 的读取就是收尾读取。
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
            )
            f.shell.failDumpAt = 4

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.TrailingObservationFailed)
            assertEquals(StopReason.DumpFailed, f.log.terminals().single().cause)
            assertFalse(f.phraseFile.exists())
        }
    }

    @Test
    fun foregroundMismatchStopsWithNodeIdExpired() {
        EngineFixture(foregroundPackage = "com.google.android.deskclock").use { f ->
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = true),
            )

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.NodeIdExpired)
            assertEquals(0, f.shell.commands.count { it.startsWith("input tap") })
        }
    }

    @Test
    fun commandTimeoutFails() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.home())
            f.shell.openSettingsFailure = commandTimeout()

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.CommandTimeout)
        }
    }

    @Test
    fun commandFailedFails() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.home())
            f.shell.openSettingsFailure = commandFailed()

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Failed, StopReason.CommandFailed)
        }
    }

    @Test
    fun lockscreenDenyRedactsBeforeStopping() {
        EngineFixture().use { f ->
            f.shell.enqueue(TaskScenes.lockscreen())

            val terminal = runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertTerminal(f, terminal, TaskState.Stopped, StopReason.SensitiveLockscreen)
            // 通知标题和正文节点在存储里不存在；其余节点保留原编号。
            assertNotNull(f.store.node(1))
            assertNull(f.store.node(2))
            assertNull(f.store.node(3))
            assertNotNull(f.store.node(4))
            assertTrue(f.shell.commands.none { it.startsWith("am start") || it.startsWith("input tap") })
        }
    }

    @Test
    fun storeHoldsLatestObservationAndActionsUseItsGeneration() {
        EngineFixture().use { f ->
            f.shell.enqueue(
                TaskScenes.home(),
                TaskScenes.settingsHome(),
                TaskScenes.networkPage(),
                TaskScenes.internetPage(checked = true),
            )

            runBlocking { f.engine.startProcedure(OpenWlan.NAME) }

            assertEquals(4L, f.store.currentObservationId())
            // 最新一份是 Internet 页：编号 1 是标题，编号 2 是可点击行，编号 3 是开关。
            assertEquals(OpenWlan.TITLE_TEXT, f.store.node(1)?.text)
            assertTrue(f.store.node(2)?.clickable == true)
            assertEquals(OpenWlan.SWITCH_ID, f.store.node(3)?.resourceId)
            assertEquals(2, f.shell.commands.count { it.startsWith("input tap") })
        }
    }

    @Test
    fun startProcedureUnknownNameIsRejected() {
        EngineFixture().use { f ->
            val terminal = runBlocking { f.engine.startProcedure("Unknown") }

            assertNull(terminal)
            assertEquals(TaskState.Idle, f.engine.state.value)
            assertEquals(0, f.engine.currentTaskNumber)
            assertTrue(f.log.events.isEmpty())
        }
    }

    private fun assertTerminal(
        f: EngineFixture,
        terminal: TaskTerminal?,
        state: TaskState,
        reason: StopReason,
    ) {
        assertEquals(TaskTerminal(state, reason), terminal)
        assertEquals(state, f.engine.state.value)
        assertEquals(1, f.log.terminals().size)
        assertEquals(reason, f.log.terminals().single().reason)
    }
}
