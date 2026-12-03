package com.autodroid.assistant.exec

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * 只给执行通道写文字的无障碍服务。
 * 不读事件、不保存节点、不点击；[onAccessibilityEvent] 保持为空。
 * 确认用的节点读取由 [com.autodroid.assistant.probe.AndroidConfirmationChecks] 主动调用。
 */
class TextInputService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // PR8 不消费事件，观察来源仍然只有 dump。
    }

    override fun onInterrupt() {
        // 没有需要中断的操作。
    }

    companion object {
        /** 系统绑定后放进这里，只用来给进程内的写入接口取当前服务。 */
        @Volatile
        private var instance: TextInputService? = null

        internal fun current(): TextInputService? = instance
    }
}
