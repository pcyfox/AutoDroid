package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrightnessDeviceTest {

    @Test
    fun autoBrightnessRejectsWriteAndManualWriteIsReadBack(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        val originalMode = readMode()
        val originalBrightness = parseBrightnessPercent(
            ExecDeviceSupport.rawOk("cmd display get-brightness --unit percentage"),
        )
        assertTrue("original brightness unreadable", originalBrightness != null)

        try {
            writeMode(1)
            assertEquals(ExecResult.Success(BrightnessMode.On), executor.readBrightnessMode())
            val manualBefore = executor.readBrightness()

            assertEquals(
                ExecResult.Failure(ExecError.AutoBrightnessOn),
                executor.setBrightness(40),
            )
            assertEquals("auto brightness was changed", "1", readMode())
            // 自动亮度开着时读值随环境光变化，只记录不比较。
            println("brightness with auto on before=$manualBefore after=${executor.readBrightness()}")

            writeMode(0)
            assertEquals(ExecResult.Success(BrightnessMode.Off), executor.readBrightnessMode())
            assertEquals(ExecResult.Success(Unit), executor.setBrightness(40))

            val written = executor.readBrightness()
            assertTrue("readback: $written", written is ExecResult.Success && abs(written.value - 40) <= 1)
            assertEquals("auto brightness changed by write", "0", readMode())
        } finally {
            writeMode(0)
            val restored = executor.setBrightness(originalBrightness!!)
            val restoredBrightness = executor.readBrightness()
            if (originalMode == "1") writeMode(1)

            assertEquals("restore mode failed", originalMode, readMode())
            assertEquals("restore write failed", ExecResult.Success(Unit), restored)
            if (originalMode == "0") {
                assertTrue(
                    "restored brightness: $restoredBrightness expected $originalBrightness",
                    restoredBrightness is ExecResult.Success &&
                        abs(restoredBrightness.value - originalBrightness) <= 1,
                )
            } else {
                println("brightness after restore with auto on: $restoredBrightness")
            }
        }
    }

    private suspend fun readMode(): String =
        ExecDeviceSupport.rawOk("settings get system screen_brightness_mode").trim()

    private suspend fun writeMode(value: Int) {
        ExecDeviceSupport.rawOk("settings put system screen_brightness_mode $value")
    }
}
