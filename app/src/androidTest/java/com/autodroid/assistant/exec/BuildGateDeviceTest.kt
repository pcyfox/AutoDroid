package com.autodroid.assistant.exec

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuildGateDeviceTest {

    @Test
    fun buildDisplayMatchesTheVerifiedBuild(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())

        val property = ExecDeviceSupport.rawOk("getprop ro.build.display.id").trim()

        assertEquals(VerifiedCommands.VERIFIED_BUILD, property)
        assertEquals(property, Build.DISPLAY)
        assertTrue(VerifiedCommands.isBuildVerified(Build.DISPLAY))
    }

    @Test
    fun wrongBuildReturnsMismatchWithoutCommands(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())

        val executor = CommandExecutor(RootShell, "CP3A.261005.000")

        assertEquals(ExecResult.BuildMismatch, executor.pressKey(PressKey.Home))
        assertEquals(ExecResult.BuildMismatch, executor.openSettings())
        assertEquals(ExecResult.BuildMismatch, executor.readBrightness())
        assertEquals(ExecResult.BuildMismatch, executor.readVolume())
    }
}
