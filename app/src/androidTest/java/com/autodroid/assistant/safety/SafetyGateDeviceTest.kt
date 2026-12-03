package com.autodroid.assistant.safety

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.perception.DumpFile
import com.autodroid.assistant.perception.DumpResult
import com.autodroid.assistant.perception.ScreenDumper
import com.autodroid.assistant.task.StopReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实锁屏观察：先由安全闸判成 SensitiveLockscreen，再验证去文字。
 * 断言信息只写节点编号、resource-id 和计数，不写 text 或 contentDescription。
 */
@RunWith(AndroidJUnit4::class)
class SafetyGateDeviceTest {

    @Test
    fun lockscreenObservationIsDeniedAndRedacted() = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dumper = ScreenDumper(RootShell, context.cacheDir)

        val result = dumper.read()
        assertTrue("dump: ${result::class.simpleName}", result is DumpResult.Success)
        val observation = (result as DumpResult.Success).observation
        val nodeCount = observation.nodes.size

        val lockscreenNodes = observation.nodes.filter { it.resourceId?.contains(LOCKSCREEN_ID_MARKER) == true }
        assertTrue(
            "lockscreen marker missing among $nodeCount nodes; ids=${observation.nodes.map { it.resourceId }}",
            lockscreenNodes.isNotEmpty(),
        )

        assertEquals(
            "verdict for observation ${observation.observationId} with $nodeCount nodes, " +
                "lockscreen ids=${lockscreenNodes.map { it.id }}",
            SafetyVerdict.Deny(StopReason.SensitiveLockscreen),
            SafetyGate().assess(observation),
        )

        val titleOrText = observation.nodes.filter {
            it.resourceId == NOTIFICATION_TITLE_ID || it.resourceId == NOTIFICATION_TEXT_ID
        }
        val redacted = observation.withoutNotificationText()
        val remaining = redacted.nodes.count {
            it.resourceId == NOTIFICATION_TITLE_ID || it.resourceId == NOTIFICATION_TEXT_ID
        }
        assertEquals(
            "notification id nodes before=${titleOrText.size} ids=${titleOrText.map { it.id }}, after=$remaining",
            0,
            remaining,
        )
        assertEquals(
            "node count before=$nodeCount after=${redacted.nodes.size}",
            nodeCount - titleOrText.size,
            redacted.nodes.size,
        )
        assertEquals(
            "observationId before=${observation.observationId} after=${redacted.observationId}",
            observation.observationId,
            redacted.observationId,
        )
        assertEquals(
            "kept node ids changed",
            observation.nodes.filter { node -> titleOrText.none { it.id == node.id } }.map { it.id },
            redacted.nodes.map { it.id },
        )
        assertFalse("dump file left after read", DumpFile.inCache(context.cacheDir).exists())
    }
}
