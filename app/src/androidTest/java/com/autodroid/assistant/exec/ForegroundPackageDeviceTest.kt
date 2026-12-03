package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ForegroundPackageDeviceTest {

    @Test
    fun clockForegroundReadsTheApplicationPackage(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        assertEquals(ExecResult.Success(Unit), executor.launchApp(ExecDeviceSupport.CLOCK))
        Thread.sleep(900)

        val line = ExecDeviceSupport.foregroundLine()
        assertTrue("not an activity record: $line", line.contains("ActivityRecord"))
        assertEquals(ExecDeviceSupport.CLOCK, parseForegroundPackage(line))
    }

    @Test
    fun settingsForegroundReadsTheApplicationPackage(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)

        val line = ExecDeviceSupport.foregroundLine()
        assertEquals(ExecDeviceSupport.SETTINGS, parseForegroundPackage(line))
    }

    @Test
    fun keyboardDoesNotReplaceTheApplicationPackage(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        ExecDeviceSupport.rawOk("am start -a android.settings.APP_SEARCH_SETTINGS")
        Thread.sleep(1500)

        val input = ExecDeviceSupport.rawOk("dumpsys input_method | grep -m1 mInputShown")
        assertTrue("keyboard not shown: $input", input.contains("true"))

        val line = ExecDeviceSupport.foregroundLine()
        assertEquals("com.google.android.settings.intelligence", parseForegroundPackage(line))
        assertFalse("input method leaked into foreground: $line", line.contains("doubaoime"))

        ExecDeviceSupport.rawOk("am force-stop com.google.android.settings.intelligence")
        ExecDeviceSupport.executor().pressKey(PressKey.Home)
    }
}
