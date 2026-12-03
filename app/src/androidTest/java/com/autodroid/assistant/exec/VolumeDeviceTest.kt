package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VolumeDeviceTest {

    @Test
    fun volumeReadWriteAndRestore(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        val read = executor.readVolume()
        assertTrue("read volume: $read", read is ExecResult.Success)
        val original = (read as ExecResult.Success).value
        assertEquals("minimum", 0, original.minimum)
        assertEquals("maximum", 25, original.maximum)

        // 写一个与测试前值不同的合法值；当前是下限时写下限加一。
        val target = if (original.current != original.minimum) {
            original.minimum
        } else {
            original.minimum + 1
        }
        assertNotEquals(original.current, target)

        try {
            assertEquals(ExecResult.Success(Unit), executor.setVolume(target))
            Thread.sleep(300)
            assertEquals(
                ExecResult.Success(VolumeLevel(target, original.minimum, original.maximum)),
                executor.readVolume(),
            )
        } finally {
            assertEquals(ExecResult.Success(Unit), executor.setVolume(original.current))
            Thread.sleep(300)
        }

        assertEquals(
            ExecResult.Success(VolumeLevel(original.current, original.minimum, original.maximum)),
            executor.readVolume(),
        )

        assertEquals(
            ExecResult.Failure(ExecError.VolumeOutOfRange),
            executor.setVolume(original.maximum + 1),
        )
        assertEquals(
            "volume changed by out-of-range write",
            ExecResult.Success(VolumeLevel(original.current, original.minimum, original.maximum)),
            executor.readVolume(),
        )
    }
}
