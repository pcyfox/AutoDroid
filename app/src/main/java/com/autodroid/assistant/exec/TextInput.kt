package com.autodroid.assistant.exec

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 执行通道里最小的一段文字写入。只在主线程调用。
 * 节点只在这次调用里使用，不缓存、不跨调用保存；不按焦点猜目标。
 */
interface AccessibilityTextInput {
    /** 服务当前是否已被系统绑定。 */
    fun isConnected(): Boolean

    /** 当前活动窗口的根节点。取不到时返回 null。 */
    fun rootInActiveWindow(): AccessibilityNodeInfo?

    /** 只做 ACTION_SET_TEXT，不点击、不聚焦、不粘贴。 */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean
}

/** 从进程内的服务引用取节点并写入；服务没连接时一律按失败处理。 */
class ServiceAccessibilityTextInput : AccessibilityTextInput {

    override fun isConnected(): Boolean = TextInputService.current() != null

    override fun rootInActiveWindow(): AccessibilityNodeInfo? =
        TextInputService.current()?.rootInActiveWindow

    override fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (TextInputService.current() == null) return false
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text,
            )
        }
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (e: IllegalStateException) {
            // 服务在调用中途断开时 performAction 会抛这个异常。
            false
        }
    }
}
