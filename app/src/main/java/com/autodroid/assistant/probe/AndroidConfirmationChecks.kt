package com.autodroid.assistant.probe

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.autodroid.assistant.R
import com.autodroid.assistant.exec.AccessibilityTextInput
import com.autodroid.assistant.exec.TextInputService
import java.util.ArrayDeque
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 三项确认在设备上的实际操作。只读已启用服务列表和当前活动窗口的节点，
 * 不点开、不配置、不读取 Scene 的节点，也不调用 shell。
 * 接口约定在主线程调用；第 2 项的轮询用 delay，不阻塞主线程。
 */
class AndroidConfirmationChecks(
    private val context: Context,
    private val textInput: AccessibilityTextInput,
) : ConfirmationChecks {

    override fun isReady(): Boolean = textInput.isConnected()

    /**
     * 已启用服务列表里同时有 Scene 和本服务，并且本服务已连接。
     * 读不到 Scene 是否仍绑定，这是产品侧能达到的近似判据。
     */
    override suspend fun coexistsWithScene(): Boolean = try {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        if (manager == null) {
            false
        } else {
            val enabled = manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
            )
            val self = ComponentName(context, TextInputService::class.java)
            val hasScene = enabled.any { info ->
                val service = info.resolveInfo?.serviceInfo ?: return@any false
                service.packageName == SCENE_PACKAGE
            }
            val hasSelf = enabled.any { info ->
                val service = info.resolveInfo?.serviceInfo ?: return@any false
                ComponentName(service.packageName, service.name) == self
            }
            hasScene && hasSelf && textInput.isConnected()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /**
     * 启动 HOME，最多等 5 秒，把非本应用、非 SystemUI 的活动窗口当作桌面。
     * 桌面包不预取；读到符合条件之前一直轮询，过了窗口就记假。
     */
    override suspend fun readsLauncherNodes(): LauncherReadResult = try {
        launchHome()
        var packageName: String? = null
        var visible = 0
        var readable = false
        withTimeoutOrNull(LAUNCHER_WAIT_MS) {
            while (true) {
                val root = textInput.rootInActiveWindow()
                val currentPackage = root?.packageName?.toString()
                if (root != null && isLauncherPackage(currentPackage)) {
                    packageName = currentPackage
                    val tree = inspect(root)
                    visible = tree.visibleNodes
                    readable = tree.hasReadableNode
                    if (visible >= MIN_VISIBLE_NODES && readable) break
                }
                delay(POLL_INTERVAL_MS)
            }
        }
        LauncherReadResult(
            passed = packageName != null && visible >= MIN_VISIBLE_NODES && readable,
            packageName = packageName,
            visibleNodeCount = visible,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LauncherReadResult(passed = false, packageName = null, visibleNodeCount = 0)
    }

    /**
     * 目标按 view id 找回，要求标准 EditText、可编辑、可见。
     * 只调用 ACTION_SET_TEXT，写入后重新取根节点按同一 id 读回，逐字相等才算通过。
     */
    override suspend fun writesChineseText(): Boolean = try {
        val root = textInput.rootInActiveWindow()
        if (root == null || root.packageName?.toString() != context.packageName) {
            false
        } else {
            val viewId = testInputViewId()
            val node = root.findAccessibilityNodeInfosByViewId(viewId).firstOrNull()
            if (node == null ||
                node.className?.toString() != EDIT_TEXT_CLASS ||
                !node.isEditable ||
                !node.isVisibleToUser
            ) {
                false
            } else {
                textInput.setText(node, CONFIRMATION_TEXT) &&
                    readBack(viewId) == CONFIRMATION_TEXT
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private fun launchHome() {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun isLauncherPackage(packageName: String?): Boolean =
        !packageName.isNullOrEmpty() &&
            packageName != context.packageName &&
            packageName != SYSTEM_UI_PACKAGE

    /** 只统计可见节点；可读只看非根节点的 text 或 contentDescription。 */
    private fun inspect(root: AccessibilityNodeInfo): TreeRead {
        var visible = 0
        var hasReadable = false
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (!node.isVisibleToUser) continue
            visible += 1
            val text = node.text?.toString().orEmpty()
            val description = node.contentDescription?.toString().orEmpty()
            if (node !== root && (text.isNotEmpty() || description.isNotEmpty())) {
                hasReadable = true
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { stack.addLast(it) }
            }
        }
        return TreeRead(visible, hasReadable)
    }

    /** 写入后重新取活动窗口的根节点，再按同一个 view id 读回文字。 */
    private fun readBack(viewId: String): String? {
        val root = textInput.rootInActiveWindow() ?: return null
        val node = root.findAccessibilityNodeInfosByViewId(viewId).firstOrNull() ?: return null
        return node.text?.toString()
    }

    private fun testInputViewId(): String = context.resources.getResourceName(R.id.a11y_test_input)

    private data class TreeRead(val visibleNodes: Int, val hasReadableNode: Boolean)

    private companion object {
        /** Scene 的无障碍包名。 */
        const val SCENE_PACKAGE = "com.omarea.vtools"

        /** 锁屏和状态栏所在包；它不是桌面。 */
        const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        const val EDIT_TEXT_CLASS = "android.widget.EditText"

        /** 第 3 项写入的固定串。 */
        const val CONFIRMATION_TEXT = "中文输入确认"

        const val MIN_VISIBLE_NODES = 2

        const val LAUNCHER_WAIT_MS = 5_000L

        const val POLL_INTERVAL_MS = 200L
    }
}
