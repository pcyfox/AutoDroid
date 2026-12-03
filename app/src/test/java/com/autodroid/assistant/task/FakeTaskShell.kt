package com.autodroid.assistant.task

import com.autodroid.assistant.exec.ShellResult
import com.autodroid.assistant.exec.ShellRunner
import java.io.File
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

/**
 * JVM 测试用的假 shell。dump 直接写下一份合成 XML，不碰真机。
 * close() 解开阻塞中的 dump / 命令，效果和 libsu 的 Shell.close() 一样以 cancelled 返回。
 */
class FakeTaskShell(
    private val hasRoot: Boolean = true,
    private val enforcing: Boolean = true,
) : ShellRunner {

    val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val closeCalls = AtomicInteger(0)

    private val dumps = Collections.synchronizedList(mutableListOf<String>())
    private val closed = CompletableFuture<Unit>()

    /** 第几次 dump（从 1 起）成功前失败；null 表示都成功。 */
    @Volatile
    var failDumpAt: Int? = null

    /** 第几次 dump（从 1 起）在返回前等 close()。 */
    @Volatile
    var blockDumpAt: Int? = null

    @Volatile
    var blockOpenSettings = false

    @Volatile
    var blockTap = false

    @Volatile
    var blockGetEnforce = false

    /** 启动设置命令的返回；null 表示成功。 */
    @Volatile
    var openSettingsFailure: ShellResult? = null

    @Volatile
    var foregroundPackage: String = "com.android.settings"

    @Volatile
    var dumpCount = 0

    @Volatile
    private var closeRequested = false

    fun enqueue(vararg xml: String) {
        dumps += xml
    }

    override suspend fun ensureRootShell(): Boolean = hasRoot

    override suspend fun exec(command: String, timeoutSec: Int): ShellResult {
        commands += command
        return when {
            command.startsWith("uiautomator dump ") -> dump(command)
            command.startsWith("dumpsys activity") -> ok(
                "topResumedActivity=ActivityRecord{1 u0 $foregroundPackage/.Main t1}",
            )
            command.startsWith("am start -W -a android.settings.SETTINGS") -> {
                if (blockOpenSettings) {
                    awaitClose()
                    if (closeRequested) return cancelled()
                }
                openSettingsFailure ?: ok("Status: ok")
            }
            command.startsWith("input tap") -> {
                if (blockTap) {
                    awaitClose()
                    if (closeRequested) return cancelled()
                }
                ok("")
            }
            command == "getenforce" -> {
                if (blockGetEnforce) {
                    awaitClose()
                    if (closeRequested) return cancelled()
                }
                ok(if (enforcing) "Enforcing\n" else "Permissive\n")
            }
            else -> ok("")
        }
    }

    override fun close() {
        closeRequested = true
        closeCalls.incrementAndGet()
        closed.complete(Unit)
    }

    private suspend fun dump(command: String): ShellResult {
        if (closeRequested) return cancelled()
        dumpCount += 1
        val index = dumpCount
        if (blockDumpAt == index || blockDumpAt == ALWAYS) {
            awaitClose()
            if (closeRequested) return cancelled()
        }
        if (failDumpAt == index) return fail()
        val xml = synchronized(dumps) {
            if (dumps.isEmpty()) return@synchronized null else dumps.removeAt(0)
        } ?: return fail()
        File(command.removePrefix("uiautomator dump ")).writeText(xml)
        return ok("")
    }

    private fun awaitClose() {
        try {
            closed.get()
        } catch (e: Exception) {
            // 测试线程中断时按取消继续
        }
    }

    private fun ok(stdout: String) = ShellResult(0, stdout, "", timedOut = false, cancelled = false)

    private fun fail() = ShellResult(1, "", "", timedOut = false, cancelled = false)

    private fun cancelled() = ShellResult(-1, "", "", timedOut = false, cancelled = true)

    companion object {
        /** blockDumpAt / failDumpAt 的特殊值：每一次都命中。 */
        const val ALWAYS = -1
    }
}

/** 合成 dump。节点文字只用方案里的候选文字，不拷真机 dump。 */
object TaskScenes {

    const val SETTINGS = "com.android.settings"
    const val SELF = "com.autodroid.assistant"
    const val SYSTEM_UI = "com.android.systemui"

    fun home(clock: String = "09:30"): String = hierarchy(
        node(text = "AutoDroid", bounds = "[0,0][1080,200]", packageName = SELF),
        node(text = clock, bounds = "[0,300][200,400]", packageName = SELF),
        node(text = "任务", bounds = "[0,500][400,600]", clickable = true, packageName = SELF),
    )

    fun settingsHome(): String = hierarchy(
        node(text = "设置", bounds = "[0,0][1080,200]"),
        clickableRow(text = "网络和互联网", bounds = "[0,400][1080,560]"),
    )

    fun networkPage(): String = hierarchy(
        node(text = "网络和互联网", bounds = "[0,0][1080,200]"),
        node(text = "移动网络", bounds = "[0,300][1080,400]"),
        clickableRow(text = "互联网", bounds = "[0,600][1080,760]"),
    )

    fun internetPage(checked: Boolean): String = hierarchy(
        node(text = "WLAN", bounds = "[0,0][1080,200]"),
        node(
            bounds = "[0,300][1080,420]",
            clickable = true,
            children = node(
                resourceId = "com.android.settings:id/switchWidget",
                className = "android.widget.Switch",
                bounds = "[900,300][1000,400]",
                checkable = true,
                checked = checked,
            ),
        ),
        node(text = "已连接的网络", bounds = "[0,500][1080,600]"),
    )

    fun lockscreen(): String = hierarchy(
        node(
            resourceId = "com.android.systemui:id/element:lockscreen",
            bounds = "[0,0][1080,200]",
            packageName = SYSTEM_UI,
        ),
        node(
            resourceId = "android:id/title",
            text = "通知标题",
            bounds = "[0,300][1080,400]",
            packageName = SYSTEM_UI,
        ),
        node(
            resourceId = "android:id/text",
            text = "通知正文",
            bounds = "[0,400][1080,500]",
            packageName = SYSTEM_UI,
        ),
        node(text = "滑动解锁", bounds = "[0,900][1080,1000]", packageName = SYSTEM_UI),
    )

    private fun clickableRow(text: String, bounds: String): String = node(
        bounds = bounds,
        clickable = true,
        children = node(text = text, bounds = bounds),
    )

    private fun hierarchy(vararg nodes: String): String =
        """<hierarchy rotation="0">${nodes.joinToString("")}</hierarchy>"""

    private fun node(
        text: String = "",
        resourceId: String = "",
        contentDescription: String = "",
        bounds: String = "[0,0][100,100]",
        clickable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        packageName: String = SETTINGS,
        className: String = "android.widget.TextView",
        children: String = "",
    ): String = buildString {
        append("<node")
        append(" text=\"$text\"")
        append(" resource-id=\"$resourceId\"")
        append(" class=\"$className\"")
        append(" package=\"$packageName\"")
        append(" content-desc=\"$contentDescription\"")
        append(" checkable=\"$checkable\"")
        append(" checked=\"$checked\"")
        append(" clickable=\"$clickable\"")
        append(" enabled=\"true\"")
        append(" bounds=\"$bounds\">")
        append(children)
        append("</node>")
    }
}
