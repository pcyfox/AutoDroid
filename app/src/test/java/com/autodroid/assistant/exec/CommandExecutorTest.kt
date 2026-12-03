package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandExecutorTest {

    private val build = VerifiedCommands.VERIFIED_BUILD

    @Test
    fun buildMismatchSubmitsNothing() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, "CP3A.261005.006")
        val store = storeWith(1, clickableNode(1))

        assertEquals(ExecResult.BuildMismatch, executor.pressKey(PressKey.Home))
        assertEquals(ExecResult.BuildMismatch, executor.tapNode(store, 1, 1))
        assertEquals(ExecResult.BuildMismatch, executor.readBrightness())
        assertEquals(ExecResult.BuildMismatch, executor.readVolume())
        assertEquals(ExecResult.BuildMismatch, executor.launchApp("com.google.android.deskclock"))
        assertEquals(ExecResult.BuildMismatch, executor.openSettings())
        assertEquals(ExecResult.BuildMismatch, executor.setVolume(1))
        assertEquals(ExecResult.BuildMismatch, executor.setBrightness(40))
        assertEquals(ExecResult.BuildMismatch, executor.swipe(0, 0, 10, 10, 250))
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun pressKeyUsesTheCatalogRecord() = runBlocking {
        val expected = mapOf(
            PressKey.Home to "input keyevent KEYCODE_HOME",
            PressKey.Back to "input keyevent KEYCODE_BACK",
            PressKey.Recents to "input keyevent KEYCODE_APP_SWITCH",
            PressKey.Enter to "input keyevent KEYCODE_ENTER",
        )
        expected.forEach { (key, line) ->
            val shell = FakeShell { emptyOk() }
            val result = CommandExecutor(shell, build).pressKey(key)

            assertEquals(key.logName, ExecResult.Success(Unit), result)
            assertEquals(key.logName, listOf(line), shell.commands)
        }
    }

    @Test
    fun tapChecksForegroundThenTapsCenter() = runBlocking {
        val shell = FakeShell { command ->
            when {
                command.startsWith("dumpsys activity") -> ok("topResumedActivity=ActivityRecord{1 u0 com.android.settings/.Settings t1}")
                else -> emptyOk()
            }
        }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(
            4,
            clickableNode(1, bounds = Bounds(10, 20, 30, 60)),
        )

        assertEquals(ExecResult.Success(Unit), executor.tapNode(store, 1, 4))
        assertEquals(
            listOf(
                "dumpsys activity activities | grep -m1 ResumedActivity",
                "input tap 20 40",
            ),
            shell.commands,
        )
    }

    @Test
    fun staleGenerationIsRejectedBeforeLookup() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)
        // 新观察里恰好也有同号节点，旧代次仍必须拒绝。
        val store = storeWith(2, clickableNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor.tapNode(store, 1, expectedObservationId = 1),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun missingNodeIsExpiredWithoutForegroundRead() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(3, clickableNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor.tapNode(store, 99, 3),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun noClickableAncestorIsRejected() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, plainNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.TargetNotClickable),
            executor.tapNode(store, 1, 1),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun emptyBoundsIsRejected() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, clickableNode(1, bounds = Bounds(0, 0, 0, 0)))

        assertEquals(ExecResult.Failure(ExecError.EmptyBounds), executor.tapNode(store, 1, 1))
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun nodeWithoutPackageIsRejected() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, clickableNode(1, packageName = null))

        assertEquals(
            ExecResult.Failure(ExecError.ForegroundMismatch),
            executor.tapNode(store, 1, 1),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun foregroundUnavailableDoesNotTap() = runBlocking {
        val shell = FakeShell { ok("topResumedActivity=null") }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, clickableNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.ForegroundUnavailable),
            executor.tapNode(store, 1, 1),
        )
        assertEquals(listOf("dumpsys activity activities | grep -m1 ResumedActivity"), shell.commands)
    }

    @Test
    fun foregroundReadTimeoutIsUnavailable() = runBlocking {
        val shell = FakeShell { timeout() }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, clickableNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.ForegroundUnavailable),
            executor.tapNode(store, 1, 1),
        )
    }

    @Test
    fun foregroundMismatchDoesNotTap() = runBlocking {
        val shell = FakeShell { ok("ResumedActivity: ActivityRecord{1 u0 bitpit.launcher/.Launcher t1}") }
        val executor = CommandExecutor(shell, build)
        val store = storeWith(1, clickableNode(1))

        assertEquals(
            ExecResult.Failure(ExecError.ForegroundMismatch),
            executor.tapNode(store, 1, 1),
        )
        assertEquals(listOf("dumpsys activity activities | grep -m1 ResumedActivity"), shell.commands)
    }

    @Test
    fun tapCommandFailuresArePropagated() = runBlocking {
        val foreground = "ResumedActivity: ActivityRecord{1 u0 com.android.settings/.Settings t1}"

        val failed = FakeShell { command ->
            if (command.startsWith("dumpsys activity")) ok(foreground) else fail()
        }
        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(failed, build).tapNode(storeWith(1, clickableNode(1)), 1, 1),
        )

        val timedOut = FakeShell { command ->
            if (command.startsWith("dumpsys activity")) ok(foreground) else timeout()
        }
        assertEquals(
            ExecResult.Failure(ExecError.CommandTimeout),
            CommandExecutor(timedOut, build).tapNode(storeWith(1, clickableNode(1)), 1, 1),
        )
    }

    @Test
    fun cancelledShellReturnsCancelled() = runBlocking {
        val foreground = "ResumedActivity: ActivityRecord{1 u0 com.android.settings/.Settings t1}"

        val duringForeground = FakeShell { cancelled() }
        assertEquals(
            ExecResult.Cancelled,
            CommandExecutor(duringForeground, build).tapNode(storeWith(1, clickableNode(1)), 1, 1),
        )

        val duringTap = FakeShell { command ->
            if (command.startsWith("dumpsys activity")) ok(foreground) else cancelled()
        }
        assertEquals(
            ExecResult.Cancelled,
            CommandExecutor(duringTap, build).tapNode(storeWith(1, clickableNode(1)), 1, 1),
        )
    }

    @Test
    fun launchRejectsUnlistedPackageWithoutShell() = runBlocking {
        val shell = FakeShell { emptyOk() }

        assertEquals(
            ExecResult.Failure(ExecError.AppNotVerified),
            CommandExecutor(shell, build).launchApp("com.google.android.calculator"),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun launchRejectsMissingComponent() = runBlocking {
        val shell = FakeShell { ok("No activity found") }

        assertEquals(
            ExecResult.Failure(ExecError.AppNotVerified),
            CommandExecutor(shell, build).launchApp("com.google.android.deskclock"),
        )
        assertEquals(
            listOf("cmd package resolve-activity --brief com.google.android.deskclock"),
            shell.commands,
        )
    }

    @Test
    fun launchRejectsComponentFromAnotherPackage() = runBlocking {
        val shell = FakeShell {
            ok("priority=0 preferredOrder=0 isDefault=true\ncom.autodroid.assistant/.ui.MainActivity")
        }

        assertEquals(
            ExecResult.Failure(ExecError.AppNotVerified),
            CommandExecutor(shell, build).launchApp("com.google.android.deskclock"),
        )
        assertEquals(1, shell.commands.size)
    }

    @Test
    fun launchRunsResolveThenStart() = runBlocking {
        val shell = FakeShell { command ->
            when {
                command.startsWith("cmd package resolve-activity") ->
                    ok(
                        "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n" +
                            "com.google.android.deskclock/com.android.deskclock.DeskClock",
                    )
                else -> ok("Starting: Intent { ... }\nStatus: ok\nLaunchState: COLD")
            }
        }

        assertEquals(
            ExecResult.Success(Unit),
            CommandExecutor(shell, build).launchApp("com.google.android.deskclock"),
        )
        assertEquals(
            listOf(
                "cmd package resolve-activity --brief com.google.android.deskclock",
                "am start -W -n com.google.android.deskclock/com.android.deskclock.DeskClock",
            ),
            shell.commands,
        )
    }

    @Test
    fun launchRequiresStatusOk() = runBlocking {
        val shell = FakeShell { command ->
            if (command.startsWith("cmd package resolve-activity")) {
                ok("com.autodroid.assistant/.ui.MainActivity")
            } else {
                ok("Error: Activity not started")
            }
        }

        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(shell, build).launchApp("com.autodroid.assistant"),
        )
        assertEquals(
            "am start -W -n com.autodroid.assistant/.ui.MainActivity",
            shell.commands.last(),
        )
    }

    @Test
    fun openSettingsRequiresStatusOk() = runBlocking {
        val okShell = FakeShell { ok("Starting: Intent { ... }\nStatus: ok") }
        assertEquals(
            ExecResult.Success(Unit),
            CommandExecutor(okShell, build).openSettings(),
        )
        assertEquals(
            listOf("am start -W -a android.settings.SETTINGS --activity-clear-top"),
            okShell.commands,
        )

        val noStatus = FakeShell { ok("Starting: Intent { ... }") }
        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(noStatus, build).openSettings(),
        )
    }

    @Test
    fun autoBrightnessRejectsWrite() = runBlocking {
        val shell = FakeShell { ok("1") }

        assertEquals(
            ExecResult.Failure(ExecError.AutoBrightnessOn),
            CommandExecutor(shell, build).setBrightness(40),
        )
        assertEquals(listOf("settings get system screen_brightness_mode"), shell.commands)
    }

    @Test
    fun brightnessWriteUsesCatalogAndAllowsEmptyStdout() = runBlocking {
        val shell = FakeShell { command ->
            if (command.startsWith("settings get")) ok("0") else emptyOk()
        }

        assertEquals(ExecResult.Success(Unit), CommandExecutor(shell, build).setBrightness(40))
        assertEquals(
            listOf(
                "settings get system screen_brightness_mode",
                "cmd display set-brightness 40 --unit percentage",
            ),
            shell.commands,
        )
    }

    @Test
    fun unknownBrightnessModeDoesNotWrite() = runBlocking {
        val shell = FakeShell { ok("null") }

        assertEquals(
            ExecResult.Failure(ExecError.BrightnessModeUnavailable),
            CommandExecutor(shell, build).setBrightness(40),
        )
        assertEquals(1, shell.commands.size)
    }

    @Test
    fun brightnessModeFailureDoesNotWrite() = runBlocking {
        val shell = FakeShell { fail() }

        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(shell, build).setBrightness(40),
        )
        assertEquals(1, shell.commands.size)
    }

    @Test
    fun brightnessOutOfRangeNeverRunsCommand() = runBlocking {
        listOf(-1, 101).forEach { value ->
            val shell = FakeShell { emptyOk() }
            assertEquals(
                ExecResult.Failure(ExecError.BrightnessOutOfRange),
                CommandExecutor(shell, build).setBrightness(value),
            )
            assertEquals(emptyList<String>(), shell.commands)
        }
    }

    @Test
    fun brightnessWriteFailureIsPropagated() = runBlocking {
        val shell = FakeShell { command ->
            if (command.startsWith("settings get")) ok("0") else fail()
        }

        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(shell, build).setBrightness(40),
        )
    }

    @Test
    fun readBrightnessParsesPercent() = runBlocking {
        val shell = FakeShell { ok("55.066006") }

        assertEquals(ExecResult.Success(55), CommandExecutor(shell, build).readBrightness())
    }

    @Test
    fun invalidBrightnessReadIsRejected() = runBlocking {
        val shell = FakeShell { ok("101") }

        assertEquals(
            ExecResult.Failure(ExecError.BrightnessReadInvalid),
            CommandExecutor(shell, build).readBrightness(),
        )
    }

    @Test
    fun readVolumeParsesRange() = runBlocking {
        val shell = FakeShell { ok(volumeOutput(0, 0, 25)) }

        assertEquals(
            ExecResult.Success(VolumeLevel(0, 0, 25)),
            CommandExecutor(shell, build).readVolume(),
        )
        assertEquals(listOf("cmd media_session volume --stream 3 --get"), shell.commands)
    }

    @Test
    fun invalidVolumeRangeIsRejected() = runBlocking {
        val shell = FakeShell { ok("[V] volume is 0") }

        assertEquals(
            ExecResult.Failure(ExecError.VolumeRangeUnavailable),
            CommandExecutor(shell, build).readVolume(),
        )
    }

    @Test
    fun volumeOutOfRangeDoesNotWrite() = runBlocking {
        val shell = FakeShell { ok(volumeOutput(0, 0, 25)) }

        assertEquals(
            ExecResult.Failure(ExecError.VolumeOutOfRange),
            CommandExecutor(shell, build).setVolume(26),
        )
        assertEquals(listOf("cmd media_session volume --stream 3 --get"), shell.commands)
    }

    @Test
    fun volumeWriteUsesCatalogAndNeedsOutput() = runBlocking {
        val shell = FakeShell { command ->
            if (command.startsWith("cmd media_session volume --stream 3 --get")) {
                ok(volumeOutput(0, 0, 25))
            } else {
                ok("[V] volume is 1 in range [0..25]")
            }
        }

        assertEquals(ExecResult.Success(Unit), CommandExecutor(shell, build).setVolume(1))
        assertEquals(
            listOf(
                "cmd media_session volume --stream 3 --get",
                "cmd media_session volume --stream 3 --set 1",
            ),
            shell.commands,
        )
    }

    @Test
    fun emptyVolumeWriteOutputIsFailed() = runBlocking {
        val shell = FakeShell { command ->
            if (command.startsWith("cmd media_session volume --stream 3 --get")) {
                ok(volumeOutput(0, 0, 25))
            } else {
                emptyOk()
            }
        }

        assertEquals(
            ExecResult.Failure(ExecError.CommandFailed),
            CommandExecutor(shell, build).setVolume(1),
        )
    }

    @Test
    fun swipeRejectsInvalidArguments() = runBlocking {
        val shell = FakeShell { emptyOk() }
        val executor = CommandExecutor(shell, build)

        assertEquals(
            ExecResult.Failure(ExecError.InvalidArgument),
            executor.swipe(-1, 0, 10, 10, 250),
        )
        assertEquals(
            ExecResult.Failure(ExecError.InvalidArgument),
            executor.swipe(0, 0, 10, 10, 0),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun swipeRendersCatalogRecord() = runBlocking {
        val shell = FakeShell { emptyOk() }

        assertEquals(
            ExecResult.Success(Unit),
            CommandExecutor(shell, build).swipe(540, 1800, 540, 700, 250),
        )
        assertEquals(listOf("input swipe 540 1800 540 700 250"), shell.commands)
    }

    private fun volumeOutput(current: Int, minimum: Int, maximum: Int) =
        "[V] will control stream=3 (STREAM_MUSIC)\n" +
            "[V] volume is $current in range [$minimum..$maximum]"

    private fun storeWith(observationId: Long, vararg nodes: ScreenNode) =
        ObservationStore().apply { replace(Observation(observationId, nodes.toList())) }

    private fun clickableNode(
        id: Int,
        bounds: Bounds = Bounds(0, 0, 100, 100),
        packageName: String? = "com.android.settings",
    ) = node(id, clickable = true, bounds = bounds, packageName = packageName)

    private fun plainNode(id: Int) = node(id, clickable = false)

    private fun node(
        id: Int,
        clickable: Boolean,
        bounds: Bounds = Bounds(0, 0, 10, 10),
        packageName: String? = "com.android.settings",
    ) = ScreenNode(
        id = id,
        text = null,
        resourceId = null,
        bounds = bounds,
        clickable = clickable,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = packageName,
        contentDescription = null,
        parentId = null,
    )

    private fun ok(stdout: String) = ShellResult(0, stdout, "", false, false)

    private fun emptyOk() = ok("")

    private fun fail() = ShellResult(1, "", "", false, false)

    private fun timeout() = ShellResult(-1, "", "", true, false)

    private fun cancelled() = ShellResult(-1, "", "", false, true)

    private class FakeShell(
        private val respond: (String) -> ShellResult,
    ) : ShellRunner {
        val commands = mutableListOf<String>()

        override suspend fun ensureRootShell(): Boolean = true

        override suspend fun exec(command: String, timeoutSec: Int): ShellResult {
            commands += command
            return respond(command)
        }

        override fun close() {
        }
    }
}
