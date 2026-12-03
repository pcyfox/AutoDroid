package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PressKeyDeviceTest {

    @Test
    fun homeReturnsToLauncher(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())

        assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Home))
        Thread.sleep(700)

        val launcher = parseResolvedComponent(ExecDeviceSupport.rawOk(ExecDeviceSupport.HOME_RESOLVE))
            ?.substringBefore('/')
        assertNotNull("home activity unresolved", launcher)
        assertEquals(launcher, ExecDeviceSupport.foregroundPackage())
    }

    @Test
    fun backLeavesSettings(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(400)

        assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Back))
        Thread.sleep(700)

        assertNotEquals(ExecDeviceSupport.SETTINGS, ExecDeviceSupport.foregroundPackage())
    }

    @Test
    fun recentsChangesTheScreen(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)
        val dumper = ExecDeviceSupport.newDumper()
        val before = ExecDeviceSupport.read(dumper)

        assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Recents))
        Thread.sleep(900)

        val after = ExecDeviceSupport.read(dumper)
        assertNotEquals(
            "recents did not change the structure",
            ExecDeviceSupport.structure(before),
            ExecDeviceSupport.structure(after),
        )
        executor.pressKey(PressKey.Home)
    }

    @Test
    fun enterIsAcceptedOnSettingsSearch(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        ExecDeviceSupport.rawOk("am start -a android.settings.APP_SEARCH_SETTINGS")
        Thread.sleep(1200)

        assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Enter))

        ExecDeviceSupport.rawOk("am force-stop com.google.android.settings.intelligence")
        executor.pressKey(PressKey.Home)
    }
}
