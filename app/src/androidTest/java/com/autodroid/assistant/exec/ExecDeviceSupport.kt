package com.autodroid.assistant.exec

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.perception.DumpResult
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenDumper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 设备测试夹具。这里的命令只出现在 androidTest，不进产品命令目录。
 * 每个测试自己控制界面状态，夹具只负责读值、恢复设置和 dump。
 */
internal object ExecDeviceSupport {

    const val SETTINGS = "com.android.settings"
    const val CLOCK = "com.google.android.deskclock"
    const val SELF = "com.autodroid.assistant"

    const val FOREGROUND = "dumpsys activity activities | grep -m1 ResumedActivity"
    const val HOME_RESOLVE =
        "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"

    /** 用真实构建号和唯一 root shell 创建执行器。 */
    fun executor(): CommandExecutor = CommandExecutor(RootShell, Build.DISPLAY)

    /** 每次新建都从编号 1 起；需要比较代次时同一个实例连读两次。 */
    fun newDumper(): ScreenDumper {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return ScreenDumper(RootShell, context.cacheDir)
    }

    suspend fun rawOk(command: String): String {
        val result = RootShell.exec(command)
        assertEquals(
            "command failed: $command exit=${result.exitCode} timedOut=${result.timedOut}",
            0,
            result.exitCode,
        )
        return result.stdout
    }

    suspend fun foregroundLine(): String = rawOk(FOREGROUND).trim()

    suspend fun foregroundPackage(): String {
        val line = foregroundLine()
        return parseForegroundPackage(line) ?: error("foreground package unavailable: $line")
    }

    suspend fun read(dumper: ScreenDumper): Observation {
        val result = dumper.read()
        assertTrue("dump failed: ${result::class.simpleName}", result is DumpResult.Success)
        return (result as DumpResult.Success).observation
    }

    /** 只比较结构字段，不含 text，避免状态栏时钟让「没有变化」误判成变化。 */
    fun structure(observation: Observation): Set<String> =
        observation.nodes.map { "${it.resourceId}|${it.bounds}|${it.clickable}" }.toSet()
}
