package com.autodroid.assistant.perception

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenDumperDeviceTest {

    @Test
    fun consecutiveDumpsProduceObservations() = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            // 等首帧布局完成，dump 才能看到标题和设置按钮。
            Thread.sleep(1500)
            val dumper = ScreenDumper(RootShell, context.cacheDir)

            val first = dumper.read()
            assertTrue("first dump: ${first::class.simpleName}", first is DumpResult.Success)
            assertObservation((first as DumpResult.Success).observation, expectedId = 1L)
            assertFalse(
                "dump file left after first read",
                DumpFile.inCache(context.cacheDir).exists(),
            )

            val second = dumper.read()
            assertTrue("second dump: ${second::class.simpleName}", second is DumpResult.Success)
            assertObservation((second as DumpResult.Success).observation, expectedId = 2L)
            assertFalse(
                "dump file left after second read",
                DumpFile.inCache(context.cacheDir).exists(),
            )
        } finally {
            scenario.close()
        }
    }

    private fun assertObservation(observation: Observation, expectedId: Long) {
        assertEquals(expectedId, observation.observationId)
        val nodes = observation.nodes
        assertTrue("node count ${nodes.size}", nodes.isNotEmpty())
        assertEquals(
            "ids must be 1..N",
            (1..nodes.size).toList(),
            nodes.map { it.id },
        )

        val ids = nodes.map { it.id }.toSet()
        nodes.forEach { node ->
            val parentId = node.parentId ?: return@forEach
            assertTrue("parent $parentId missing for node ${node.id}", parentId in ids)
            assertTrue("parent $parentId >= node ${node.id}", parentId < node.id)
        }

        val title = nodes.firstOrNull { it.text?.contains("AutoDroid") == true }
        assertNotNull("title node missing among ${nodes.size} nodes", title)

        val button = nodes.firstOrNull { it.resourceId?.endsWith(":id/open_settings") == true }
        assertNotNull("settings button missing among ${nodes.size} nodes", button)
        assertFalse("settings button bounds empty", button!!.bounds.isEmpty)
    }
}
