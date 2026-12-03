package com.autodroid.assistant.probe

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.R
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.exec.ServiceAccessibilityTextInput
import com.autodroid.assistant.exec.TextInputService
import com.autodroid.assistant.ui.A11yConfirmationActivity
import java.io.File
import java.time.Clock
import java.time.OffsetDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 三项确认真机运行。结果写到缓存目录，不覆盖应用自己的 files/a11y/confirmation.json。
 *
 * instrumentation 启动时会 force-stop 应用，Android 会把已启用的无障碍服务记为 crashed
 * 并拒绝重新绑定。夹具只在测试里用 root 重写一次 secure 设置来恢复绑定，结束后还原；
 * 产品里仍然只由用户在系统设置启用，确认流程本身不调用 shell。
 */
@RunWith(AndroidJUnit4::class)
class A11yConfirmationDeviceTest {

    private val context: Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun threeConfirmationsPassOnThisDevice() {
        val checks = AndroidConfirmationChecks(context, ServiceAccessibilityTextInput())
        val original = ensureServiceBound(checks)
        val root = File(context.cacheDir, "a11y_device_test")
        root.deleteRecursively()
        val store = A11yConfirmationStore(
            file = File(root, "confirmation.json"),
            build = Build.DISPLAY,
            clock = Clock.systemDefaultZone(),
            ioDispatcher = Dispatchers.IO,
        )
        val runner = A11yConfirmationRunner(
            checks = checks,
            store = store,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )

        try {
            ActivityScenario.launch(A11yConfirmationActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertNotNull(activity.findViewById<EditText>(R.id.a11y_test_input))
                }
                val run = runBlocking(Dispatchers.Main) { runner.run() }
                assertNotNull("run() returned null", run)
                val result = run!!
                assertTrue("saved", result.saved)
                assertTrue("coexistsWithScene", result.confirmation.coexistsWithScene)
                assertTrue("readsLauncherNodes", result.confirmation.readsLauncherNodes)
                assertTrue("writesChineseText", result.confirmation.writesChineseText)
                assertTrue("allPassed", result.confirmation.allPassed)
                assertEquals(Build.DISPLAY, result.confirmation.build)
                assertNotNull("launcher package", result.launcherPackage)
                assertTrue("visible nodes", result.visibleNodeCount >= 2)
                assertTrue(result.launcherPackage != context.packageName)
                assertTrue(result.launcherPackage != "com.android.systemui")

                val saved = File(root, "confirmation.json")
                assertTrue(saved.isFile)
                val parsed = parseConfirmation(saved.readText())
                assertEquals(result.confirmation, parsed)
                assertEquals(
                    setOf(
                        "build",
                        "coexistsWithScene",
                        "readsLauncherNodes",
                        "writesChineseText",
                        "confirmedAt",
                    ),
                    JSONObject(saved.readText()).keys().asSequence().toSet(),
                )
                assertEquals(0, OffsetDateTime.parse(parsed!!.confirmedAt).nano)
                scenario.onActivity { }
            }
            // 第 2 项离开过应用，服务应仍然连接。
            assertTrue(checks.isReady())
        } finally {
            root.deleteRecursively()
            restoreSettings(original)
        }
    }

    /**
     * 服务被 instrumentation 杀掉后要用一次设置变更才会重新绑定。
     * 先记下原值，去掉本服务再写回，测试结束由 [restoreSettings] 还原。
     */
    private fun ensureServiceBound(checks: ConfirmationChecks): OriginalSettings {
        assertTrue("root shell unavailable", runBlocking { RootShell.ensureRootShell() })
        val original = OriginalSettings(
            services = settingsGet("enabled_accessibility_services"),
            enabled = settingsGet("accessibility_enabled"),
        )
        val component = ComponentName(context, TextInputService::class.java).flattenToString()
        val others = original.services
            ?.split(':')
            ?.filter { it.isNotBlank() && it != component }
            .orEmpty()

        settingsPut("enabled_accessibility_services", others.joinToString(":").ifEmpty { null })
        Thread.sleep(300)
        settingsPut("enabled_accessibility_services", (others + component).joinToString(":"))
        settingsPut("accessibility_enabled", "1")

        assertTrue(
            "AutoDroid 文字输入 did not connect; enable it in system accessibility settings",
            waitUntilReady(checks),
        )
        return original
    }

    private fun restoreSettings(original: OriginalSettings) {
        settingsPut("enabled_accessibility_services", original.services)
        settingsPut("accessibility_enabled", original.enabled)
    }

    private fun settingsGet(key: String): String? = runBlocking {
        val result = RootShell.exec("settings get secure $key")
        if (result.exitCode != 0) {
            null
        } else {
            result.stdout.trim().takeUnless { it.isEmpty() || it == "null" }
        }
    }

    private fun settingsPut(key: String, value: String?) = runBlocking {
        val command = if (value == null) {
            "settings delete secure $key"
        } else {
            "settings put secure $key '${value.replace("'", "'\\''")}'"
        }
        val result = RootShell.exec(command)
        assertEquals("settings failed: $command", 0, result.exitCode)
    }

    /** 系统绑定服务是异步的；给刚重启的进程一点时间。 */
    private fun waitUntilReady(checks: ConfirmationChecks): Boolean {
        repeat(50) {
            if (checks.isReady()) return true
            Thread.sleep(200)
        }
        return checks.isReady()
    }

    private data class OriginalSettings(val services: String?, val enabled: String?)
}
