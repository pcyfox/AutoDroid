package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autodroid.assistant.perception.Bounds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwipeDeviceTest {

    @Test
    fun swipeScrollsSettings(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)

        val dumper = ExecDeviceSupport.newDumper()
        val before = ExecDeviceSupport.read(dumper)
        val union = unionBounds(before.nodes.map { it.bounds })
        assertNotNull("no non-empty bounds in observation", union)
        val bounds = union!!
        val x = bounds.centerX
        val fromY = bounds.top + bounds.height * 8 / 10
        val toY = bounds.top + bounds.height * 3 / 10

        assertEquals(ExecResult.Success(Unit), executor.swipe(x, fromY, x, toY, 250))
        Thread.sleep(700)

        val after = ExecDeviceSupport.read(dumper)
        assertNotEquals(
            "swipe did not change the structure",
            ExecDeviceSupport.structure(before),
            ExecDeviceSupport.structure(after),
        )
        executor.pressKey(PressKey.Home)
    }

    private fun unionBounds(bounds: List<Bounds>): Bounds? {
        val nonEmpty = bounds.filter { !it.isEmpty }
        if (nonEmpty.isEmpty()) return null
        return Bounds(
            left = nonEmpty.minOf { it.left },
            top = nonEmpty.minOf { it.top },
            right = nonEmpty.maxOf { it.right },
            bottom = nonEmpty.maxOf { it.bottom },
        )
    }
}
