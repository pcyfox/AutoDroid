package com.autodroid.assistant.safety

import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenNode
import com.autodroid.assistant.perception.isHollow
import com.autodroid.assistant.task.StopReason

/**
 * 观察和工具执行之间的唯一门。纯本地判定，不写日志、不改观察、不停任务。
 * 判定顺序按架构「屏幕模型」：先判先返回，节点上限放在所有拒绝规则之后。
 */
class SafetyGate {

    /** 对整份节点列表逐条判定，不按 clickable、enabled、bounds 过滤或截断。 */
    fun assess(observation: Observation): SafetyVerdict {
        // 空壳复用 perception 的规则，不另写一份。
        if (observation.isHollow()) return deny(StopReason.HollowDump)
        // 锁屏先于通知栏：锁屏树本身带通知节点，先判锁屏才能报出更具体的原因。
        if (observation.containsResourceId(LOCKSCREEN_ID_MARKER)) {
            return deny(StopReason.SensitiveLockscreen)
        }
        if (observation.hasNotificationShadeNode()) return deny(StopReason.ScreenUnclear)
        // 没有包名或只剩 SystemUI 都无法肯定是已解锁界面。
        if (!observation.hasNonSystemUiPackage()) return deny(StopReason.ScreenUnclear)
        if (observation.hasPasswordNode()) return deny(StopReason.SensitivePassword)
        if (observation.hasPaymentText()) return deny(StopReason.SensitivePayment)
        // 放在最后：已因更具体的规则拒绝的观察不再报节点数。
        if (observation.nodes.size > NODE_LIMIT) return deny(StopReason.NodeLimit)
        return SafetyVerdict.Allow
    }

    private fun Observation.containsResourceId(marker: String): Boolean =
        nodes.any { it.resourceId?.contains(marker) == true }

    private fun Observation.hasNotificationShadeNode(): Boolean =
        nodes.any { node ->
            val resourceId = node.resourceId ?: return@any false
            resourceId.contains(NOTIFICATION_SCROLLER_ID) ||
                resourceId.contains(NOTIFICATION_ROW_ID)
        }

    /** 非空包名里至少有一个不是 SystemUI；包名按字符串相等比较，不按前缀。 */
    private fun Observation.hasNonSystemUiPackage(): Boolean =
        nodes.any { node ->
            val packageName: String? = node.packageName
            !packageName.isNullOrEmpty() && packageName != SYSTEM_UI_PACKAGE
        }

    private fun Observation.hasPasswordNode(): Boolean = nodes.any(ScreenNode::password)

    private fun Observation.hasPaymentText(): Boolean =
        nodes.any { isPaymentText(it.text) || isPaymentText(it.contentDescription) }

    private fun deny(reason: StopReason) = SafetyVerdict.Deny(reason)

    companion object {
        /** 节点数严格大于这个值才拒绝；正好 200 放行。 */
        const val NODE_LIMIT = 200

        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val NOTIFICATION_SCROLLER_ID = "notification_stack_scroller"
        private const val NOTIFICATION_ROW_ID = "expandableNotificationRow"
    }
}
