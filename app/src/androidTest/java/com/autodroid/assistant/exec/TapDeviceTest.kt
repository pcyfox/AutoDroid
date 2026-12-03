package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TapDeviceTest {

    @Test
    fun clickableRowAndTextChildAreTapped(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        val dumper = ExecDeviceSupport.newDumper()
        val store = ObservationStore()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)

        val first = ExecDeviceSupport.read(dumper)
        store.replace(first)
        val row = first.nodes.firstOrNull(::isSettingsRow)
        assertNotNull("no clickable settings row among ${first.nodes.size} nodes", row)
        val before = ExecDeviceSupport.structure(first)

        assertEquals(ExecResult.Success(Unit), executor.tapNode(store, row!!.id, first.observationId))
        Thread.sleep(900)

        val second = ExecDeviceSupport.read(dumper)
        store.replace(second)
        assertNotEquals(
            "screen did not change after tapping node ${row.id}",
            before,
            ExecDeviceSupport.structure(second),
        )

        val foreground = ExecDeviceSupport.foregroundPackage()
        val textNode = second.nodes.firstOrNull { node ->
            node.packageName == foreground &&
                !node.clickable &&
                !node.text.isNullOrEmpty() &&
                !node.bounds.isEmpty &&
                resolveTapTarget(node.id) { id -> second.nodes.firstOrNull { it.id == id } } is TapResolution.Target
        }
        assertNotNull(
            "no non-clickable text node with clickable ancestor among ${second.nodes.size} nodes",
            textNode,
        )
        assertEquals(
            ExecResult.Success(Unit),
            executor.tapNode(store, textNode!!.id, second.observationId),
        )
        executor.pressKey(PressKey.Home)
    }

    @Test
    fun staleGenerationAndExpiredIdDoNotTap(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        val dumper = ExecDeviceSupport.newDumper()
        val store = ObservationStore()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)

        val first = ExecDeviceSupport.read(dumper)
        val second = ExecDeviceSupport.read(dumper)
        store.replace(second)
        val row = second.nodes.firstOrNull(::isSettingsRow)
        assertNotNull("no clickable settings row among ${second.nodes.size} nodes", row)
        val before = ExecDeviceSupport.structure(second)

        // 新观察里同号节点仍然存在，旧代次必须在解析前拒绝。
        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor.tapNode(store, row!!.id, first.observationId),
        )
        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor.tapNode(store, 999_999, second.observationId),
        )
        Thread.sleep(400)

        val after = ExecDeviceSupport.read(dumper)
        assertEquals("screen changed without a tap", before, ExecDeviceSupport.structure(after))
        executor.pressKey(PressKey.Home)
    }

    @Test
    fun foregroundMismatchDoesNotTap(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()
        val dumper = ExecDeviceSupport.newDumper()
        val store = ObservationStore()
        assertEquals(ExecResult.Success(Unit), executor.openSettings())
        Thread.sleep(500)

        val observation = ExecDeviceSupport.read(dumper)
        store.replace(observation)
        val row = observation.nodes.firstOrNull(::isSettingsRow)
        assertNotNull("no clickable settings row among ${observation.nodes.size} nodes", row)

        assertEquals(ExecResult.Success(Unit), executor.pressKey(PressKey.Home))
        Thread.sleep(900)
        val before = ExecDeviceSupport.read(dumper)

        assertEquals(
            ExecResult.Failure(ExecError.ForegroundMismatch),
            executor.tapNode(store, row!!.id, observation.observationId),
        )
        Thread.sleep(400)

        val after = ExecDeviceSupport.read(dumper)
        assertEquals("launcher changed without a tap", ExecDeviceSupport.structure(before), ExecDeviceSupport.structure(after))
    }

    /** 设置首页的整行：宽、较高、在搜索栏下方。 */
    private fun isSettingsRow(node: ScreenNode): Boolean =
        node.packageName == ExecDeviceSupport.SETTINGS &&
            node.clickable &&
            !node.bounds.isEmpty &&
            node.bounds.width > 800 &&
            node.bounds.height in 120..500 &&
            node.bounds.top > 300
}
