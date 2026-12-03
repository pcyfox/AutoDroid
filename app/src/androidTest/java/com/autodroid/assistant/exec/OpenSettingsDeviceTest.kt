package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpenSettingsDeviceTest {

    @Test
    fun openSettingsLandsOnHomepageFromEveryState(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        try {
            // 从桌面。
            assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Home))
            Thread.sleep(600)
            assertHomepage(executor)

            // 从设置子页（搜索页）。
            ExecDeviceSupport.rawOk("am start -a android.settings.APP_SEARCH_SETTINGS")
            Thread.sleep(800)
            assertHomepage(executor)

            // 从本应用前台。
            assertEquals(
                ExecResult.Success(Unit),
                executor.launchApp(ExecDeviceSupport.SELF),
            )
            Thread.sleep(700)
            assertHomepage(executor)
        } finally {
            ExecDeviceSupport.rawOk("am force-stop com.google.android.settings.intelligence")
            executor.launchApp(ExecDeviceSupport.SELF)
        }
    }

    private suspend fun assertHomepage(executor: CommandExecutor) {
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(400)

        val line = ExecDeviceSupport.foregroundLine()
        assertTrue("not settings: $line", line.contains("com.android.settings/"))
        assertTrue("not settings homepage: $line", line.contains("SettingsHomepageActivity"))
    }
}
