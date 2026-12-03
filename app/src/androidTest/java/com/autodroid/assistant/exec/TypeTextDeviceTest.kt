package com.autodroid.assistant.exec

import android.content.ComponentName
import android.content.Context
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.R
import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenNode
import com.autodroid.assistant.ui.A11yConfirmationActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `type_text` 的真机检查：标准 EditText、非焦点写入、中文、空串清空、系统设置搜索框和过期编号。
 *
 * `am instrument` 启动时会 force-stop 目标进程，系统把已启用的无障碍服务记为 crashed 并拒绝重绑；
 * 夹具用 root 重写一次 secure 设置触发重绑，结束后写回原值，产品代码不调用 shell 或 settings。
 * 「服务未连接」是独立手工 harness：先在系统设置停用服务，再单独跑 [serviceDownIsInputChannelUnavailable]。
 */
@RunWith(AndroidJUnit4::class)
class TypeTextDeviceTest {

    private val context: Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    private val executor =
        TypeTextExecutor(AccessibilityTextInputSession(ServiceAccessibilityTextInput()))

    @Test
    fun standardEditTextWritesChineseWithoutFocus(): Unit = runBlocking {
        val original = ensureServiceBound()
        try {
            ActivityScenario.launch(A11yConfirmationActivity::class.java).use { scenario ->
                var observed: ScreenNode? = null
                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    edit.setText("")
                    edit.clearFocus()
                    assertFalse("test field is still focused", edit.hasFocus())
                    observed = nodeFromInput(edit)
                }
                val node = observed!!
                assertTrue("test field is not editable", node.editable)
                val store = ObservationStore().apply { replace(Observation(OBSERVATION_ID, listOf(node))) }

                assertTrue("target not visible in the active window", waitForTarget(node))
                assertEquals(
                    ExecResult.Success(Unit),
                    executor.typeText(store, node.id, TEXT, OBSERVATION_ID),
                )

                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    assertEquals(TEXT, edit.text.toString())
                    assertFalse("type_text must not focus the field", edit.hasFocus())
                }
            }
        } finally {
            restoreSettings(original)
        }
    }

    @Test
    fun emptyStringClearsExistingText(): Unit = runBlocking {
        val original = ensureServiceBound()
        try {
            ActivityScenario.launch(A11yConfirmationActivity::class.java).use { scenario ->
                var observed: ScreenNode? = null
                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    edit.setText(TEXT)
                    edit.clearFocus()
                    observed = nodeFromInput(edit)
                }
                val node = observed!!
                assertEquals(TEXT, node.text)
                val store = ObservationStore().apply { replace(Observation(OBSERVATION_ID, listOf(node))) }

                assertTrue("target not visible in the active window", waitForTarget(node))
                assertEquals(
                    ExecResult.Success(Unit),
                    executor.typeText(store, node.id, "", OBSERVATION_ID),
                )

                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    assertEquals("", edit.text.toString())
                }
            }
        } finally {
            restoreSettings(original)
        }
    }

    @Test
    fun emptyStringOnEmptyFieldSucceeds(): Unit = runBlocking {
        val original = ensureServiceBound()
        try {
            ActivityScenario.launch(A11yConfirmationActivity::class.java).use { scenario ->
                var observed: ScreenNode? = null
                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    edit.setText("")
                    edit.clearFocus()
                    observed = nodeFromInput(edit)
                }
                val node = observed!!
                assertEquals(null, node.text)
                val store = ObservationStore().apply { replace(Observation(OBSERVATION_ID, listOf(node))) }

                assertTrue("target not visible in the active window", waitForTarget(node))
                assertEquals(
                    ExecResult.Success(Unit),
                    executor.typeText(store, node.id, "", OBSERVATION_ID),
                )

                scenario.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                    assertEquals("", edit.text.toString())
                }
            }
        } finally {
            restoreSettings(original)
        }
    }

    /**
     * 系统设置的搜索入口不在设置首页：首页只有一个可点击的空搜索条，点开后才是可编辑输入框。
     * 按可点击节点和 `editable` 找控件，不写死控件文字或 resource-id。
     *
     * 这个输入框在空文本时 `getText()` 返回 hint，所以空串写入的读回永远不等于空串，
     * 执行器按读回不一致上报；真正的清空由标准 EditText 用例覆盖。
     */
    @Test
    fun settingsSearchBoxWritesChineseThenClearReportsMismatch(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val original = ensureServiceBound()
        val commands = ExecDeviceSupport.executor()
        try {
            assertEquals(ExecResult.Success(Unit), commands.openSettings())
            Thread.sleep(600)
            val dumper = ExecDeviceSupport.newDumper()
            val opening = ExecDeviceSupport.read(dumper)
            assertEquals(ExecDeviceSupport.SETTINGS, ExecDeviceSupport.foregroundPackage())
            val searchBar = opening.nodes.firstOrNull {
                it.clickable && it.packageName == ExecDeviceSupport.SETTINGS
            }
            assertNotNull("no clickable node to open settings search", searchBar)
            val openingStore = ObservationStore().apply { replace(opening) }
            assertEquals(
                ExecResult.Success(Unit),
                commands.tapNode(openingStore, searchBar!!.id, opening.observationId),
            )
            Thread.sleep(900)

            val searchPackage = ExecDeviceSupport.foregroundPackage()
            val search = ExecDeviceSupport.read(dumper)
            val field = editableField(search, searchPackage)
            assertNotNull(
                "no editable node among ${search.nodes.size} nodes of $searchPackage",
                field,
            )
            val searchStore = ObservationStore().apply { replace(search) }

            assertTrue("search field not visible in the active window", waitForTarget(field!!))
            assertEquals(
                ExecResult.Success(Unit),
                executor.typeText(searchStore, field.id, TEXT, search.observationId),
            )

            // 写入后控件可能重排，用新的 dump 重新取编号确认落地，不沿用旧编号。
            Thread.sleep(600)
            val written = ExecDeviceSupport.read(dumper)
            val writtenField = editableField(written, searchPackage)
            assertNotNull("search field gone after writing; nodes=${written.nodes.size}", writtenField)
            assertEquals(TEXT, writtenField!!.text)

            val clearStore = ObservationStore().apply { replace(written) }
            assertTrue("written search field not visible", waitForTarget(writtenField))
            assertEquals(
                ExecResult.Failure(ExecError.TextWriteMismatch),
                executor.typeText(clearStore, writtenField.id, "", written.observationId),
            )

            Thread.sleep(600)
            val cleared = ExecDeviceSupport.read(dumper)
            val clearedField = editableField(cleared, searchPackage)
            assertNotNull("search field gone after clearing; nodes=${cleared.nodes.size}", clearedField)
            assertEquals(field!!.text, clearedField!!.text)
        } finally {
            restoreSettings(original)
            commands.pressKey(PressKey.Home)
        }
    }

    @Test
    fun staleObservationIdDoesNotWrite(): Unit = runBlocking {
        ActivityScenario.launch(A11yConfirmationActivity::class.java).use { scenario ->
            var observed: ScreenNode? = null
            scenario.onActivity { activity ->
                val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                edit.setText(KEEP)
                edit.clearFocus()
                observed = nodeFromInput(edit)
            }
            val node = observed!!
            // 当前观察是 2，调用方仍拿 1；新观察里同号节点也必须拒绝。
            val store = ObservationStore().apply { replace(Observation(2L, listOf(node))) }

            assertEquals(
                ExecResult.Failure(ExecError.NodeIdExpired),
                executor.typeText(store, node.id, TEXT, expectedObservationId = 1L),
            )
            scenario.onActivity { activity ->
                val edit = activity.findViewById<EditText>(R.id.a11y_test_input)
                assertEquals(KEEP, edit.text.toString())
            }
        }
    }

    /** 手工 harness：先停用 AutoDroid 无障碍服务，再单独跑这一条。 */
    @Test
    fun serviceDownIsInputChannelUnavailable(): Unit = runBlocking {
        assumeFalse(
            "AutoDroid text input service is connected",
            ServiceAccessibilityTextInput().isConnected(),
        )
        val node = ScreenNode(
            id = 1,
            text = null,
            resourceId = context.resources.getResourceName(R.id.a11y_test_input),
            bounds = Bounds(10, 20, 300, 80),
            clickable = false,
            checkable = false,
            checked = false,
            editable = true,
            focused = false,
            selected = false,
            enabled = true,
            password = false,
            packageName = context.packageName,
            contentDescription = null,
            parentId = null,
        )
        val store = ObservationStore().apply { replace(Observation(OBSERVATION_ID, listOf(node))) }

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor.typeText(store, node.id, TEXT, OBSERVATION_ID),
        )
    }

    /** 从视图取与 dump 同源的三个匹配字段；id 固定在本次观察内即可。 */
    private fun nodeFromInput(edit: EditText): ScreenNode {
        val location = IntArray(2)
        edit.getLocationOnScreen(location)
        return ScreenNode(
            id = 1,
            text = edit.text?.toString()?.takeUnless { it.isEmpty() },
            resourceId = context.resources.getResourceName(edit.id),
            bounds = Bounds(
                location[0],
                location[1],
                location[0] + edit.width,
                location[1] + edit.height,
            ),
            clickable = false,
            checkable = false,
            checked = false,
            editable = true,
            focused = edit.hasFocus(),
            selected = false,
            enabled = edit.isEnabled,
            password = false,
            packageName = context.packageName,
            contentDescription = null,
            parentId = null,
        )
    }

    private fun editableField(observation: Observation, packageName: String): ScreenNode? =
        observation.nodes.firstOrNull {
            it.editable && it.packageName == packageName && !it.bounds.isEmpty
        }

    /**
     * 新窗口要等无障碍服务交出当前树；执行器不重试，所以由夹具等到目标能在活动窗口里唯一找到。
     * 只等包名不够：上一个 Activity 的窗口可能还是活动窗口，包名相同但树里的 bounds 已经不同。
     */
    private fun waitForTarget(observed: ScreenNode): Boolean {
        val session = AccessibilityTextInputSession(ServiceAccessibilityTextInput())
        repeat(40) {
            var found = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val root = session.root()
                if (root != null) {
                    val nodes = ArrayList<TextInputNode>()
                    collect(root, nodes)
                    found = resolveTextTarget(observed, nodes) is TextTargetResolution.Found
                }
            }
            if (found) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun collect(node: TextInputNode, into: MutableList<TextInputNode>) {
        into += node
        for (child in node.children) collect(child, into)
    }

    /**
     * 服务被 instrumentation 杀掉后要用一次设置变更才会重新绑定。
     * 先记下原值，去掉本服务再写回；测试结束由 [restoreSettings] 还原。
     */
    private suspend fun ensureServiceBound(): OriginalSettings {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val original = OriginalSettings(
            services = settingsGet("enabled_accessibility_services"),
            enabled = settingsGet("accessibility_enabled"),
        )
        val input = ServiceAccessibilityTextInput()
        if (!input.isConnected()) {
            val component = ComponentName(context, TextInputService::class.java).flattenToString()
            val others = original.services
                ?.split(':')
                ?.filter { it.isNotBlank() && it != component }
                .orEmpty()

            settingsPut("enabled_accessibility_services", others.joinToString(":").ifEmpty { null })
            Thread.sleep(300)
            settingsPut("enabled_accessibility_services", (others + component).joinToString(":"))
            settingsPut("accessibility_enabled", "1")
        }

        assertTrue(
            "AutoDroid text input did not connect; enable it in system accessibility settings",
            waitUntilConnected(input),
        )
        return original
    }

    private suspend fun restoreSettings(original: OriginalSettings) {
        settingsPut("enabled_accessibility_services", original.services)
        settingsPut("accessibility_enabled", original.enabled)
    }

    private suspend fun settingsGet(key: String): String? {
        val result = RootShell.exec("settings get secure $key")
        if (result.exitCode != 0) return null
        return result.stdout.trim().takeUnless { it.isEmpty() || it == "null" }
    }

    private suspend fun settingsPut(key: String, value: String?) {
        val command = if (value == null) {
            "settings delete secure $key"
        } else {
            "settings put secure $key '${value.replace("'", "'\\''")}'"
        }
        val result = RootShell.exec(command)
        assertEquals("settings failed: $command", 0, result.exitCode)
    }

    /** 系统绑定服务是异步的；给刚重启的进程一点时间。 */
    private fun waitUntilConnected(input: AccessibilityTextInput): Boolean {
        repeat(50) {
            if (input.isConnected()) return true
            Thread.sleep(200)
        }
        return input.isConnected()
    }

    private data class OriginalSettings(val services: String?, val enabled: String?)

    private companion object {
        const val OBSERVATION_ID = 1L
        const val TEXT = "中文输入确认"
        const val KEEP = "原样保留"
    }
}
