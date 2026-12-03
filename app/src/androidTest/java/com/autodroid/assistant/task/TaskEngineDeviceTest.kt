package com.autodroid.assistant.task

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.skill.OpenWlan
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机跑一次 WLAN 过程：设置 → 网络和互联网 → 互联网。
 * 设备必须已解锁、通知栏已收起、WLAN 开关保持原状态（开时过程不会点开关）。
 */
@RunWith(AndroidJUnit4::class)
class TaskEngineDeviceTest {

    @Test
    fun openWlanCompletesAndWritesPhrase() = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val app = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as AutoDroidApp
        // 从桌面起步，起始预检看到的是本应用或桌面都行；这里固定回到桌面。
        RootShell.exec("input keyevent KEYCODE_HOME")
        Thread.sleep(800)
        val before = app.operationLog.snapshot()

        val terminal = app.taskEngine.startProcedure(OpenWlan.NAME)

        assertEquals(TaskTerminal(TaskState.Completed, null), terminal)
        assertEquals(TaskState.Completed, app.taskEngine.state.value)

        val phraseFile = File(app.filesDir, "skills/verified_phrases.json")
        assertTrue("phrase file missing", phraseFile.isFile)
        val phrases = JSONObject(phraseFile.readText()).getJSONArray("phrases")
        val entry = (0 until phrases.length())
            .map { phrases.getJSONObject(it) }
            .firstOrNull { it.getString("phrase") == OpenWlan.PHRASE }
        assertTrue("phrase not recorded", entry != null)
        assertEquals(OpenWlan.NAME, entry!!.getString("procedure"))

        // 只比较这次任务新增的行；日志跨进程保留，任务序号会重新从 1 开始。
        val newLines = app.operationLog.snapshot().drop(before.size)
        assertEquals(1, newLines.count { JSONObject(it).getString("tool") == "-" })
        assertEquals("ok", JSONObject(newLines.last()).getString("result"))
    }
}
