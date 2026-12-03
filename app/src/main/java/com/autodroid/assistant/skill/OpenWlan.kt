package com.autodroid.assistant.skill

import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenNode

/**
 * 「设置 → 网络和互联网 → 互联网」三级导航，最后读到标题为 WLAN 的页面。
 * 完成标准是读到这个页面，不把「WLAN 已开」当条件；开关未开时点开关所在整行。
 * 每次运行一个新实例，步号从 0 开始，返回动作时加一。
 */
class OpenWlan : LocalProcedure {

    private var step = 0

    override val name: String = NAME

    override val phrase: String = PHRASE

    override fun nextStep(observation: Observation): ProcedureStep {
        return when (step) {
            // 起始预检：这一次观察只用来确认可以开始，不找节点。
            0 -> {
                step = 1
                ProcedureStep.OpenSettings
            }

            1 -> tap(findTextRow(observation, NETWORK_TEXT)) { step = 2 }

            2 -> tap(findTextRow(observation, INTERNET_TEXT)) { step = 3 }

            3 -> {
                val title = findWlanTitle(observation)
                val switch = findSwitch(observation)
                if (title == null || switch == null) {
                    ProcedureStep.UnexpectedScreen
                } else if (switch.checked) {
                    // 开关已经开着，这次读取就是收尾读取。
                    ProcedureStep.Complete
                } else {
                    val row = findSwitchRow(observation, switch)
                        ?: return ProcedureStep.UnexpectedScreen
                    step = 4
                    ProcedureStep.TapNode(row)
                }
            }

            4 -> {
                val title = findWlanTitle(observation)
                val switch = findSwitch(observation)
                if (title == null || switch == null) {
                    ProcedureStep.UnexpectedScreen
                } else {
                    ProcedureStep.Complete
                }
            }

            else -> ProcedureStep.UnexpectedScreen
        }
    }

    /** 步号 3 和 4 的读取失败都按收尾读失败处理，不按 WLAN 原来开没开报两个原因。 */
    override fun isConfirming(): Boolean = step == 3 || step == 4

    private inline fun tap(nodeId: Int?, onFound: () -> Unit): ProcedureStep {
        if (nodeId == null) return ProcedureStep.UnexpectedScreen
        onFound()
        return ProcedureStep.TapNode(nodeId)
    }

    companion object {
        const val NAME = "OpenWlan"
        const val PHRASE = "打开 WLAN"

        /** 设置包名。选择器不按包名过滤，点击前由执行器核对前台包。 */
        const val SETTINGS_PACKAGE = "com.android.settings"

        /** WLAN 开关的 resource-id。Switch 本身不可点，点击走它的可点击祖先。 */
        const val SWITCH_ID = "com.android.settings:id/switchWidget"

        /** 三段候选文字。逐字相等才命中，不做包含匹配。 */
        const val NETWORK_TEXT = "网络和互联网"
        const val INTERNET_TEXT = "互联网"
        const val TITLE_TEXT = "WLAN"

        /** 开关节点的可点击祖先不存在时，改用这一行的文字节点。 */
        const val SWITCH_TEXT = "启用 WLAN"
    }
}

/** 按文档顺序找文字或描述逐字相等、且自身或某个祖先可点击的节点，返回那个可点击节点。 */
internal fun findTextRow(observation: Observation, text: String): Int? {
    return firstClickableRow(observation) { node ->
        node.text == text || node.contentDescription == text
    }
}

/** WLAN 标题：只看 text，逐字相等。 */
internal fun findWlanTitle(observation: Observation): ScreenNode? =
    observation.nodes.firstOrNull { it.text == OpenWlan.TITLE_TEXT }

/**
 * WLAN 开关。dump 模型没有 class 字段，按 resource-id 认节点，checked 直接读。
 * 节点本身 clickable=false，点击时再找最近可点击祖先。
 */
internal fun findSwitch(observation: Observation): ScreenNode? =
    observation.nodes.firstOrNull { it.resourceId == OpenWlan.SWITCH_ID }

/** 开关行：开关的可点击祖先；没有时退回「启用 WLAN」文字节点的可点击祖先。 */
internal fun findSwitchRow(observation: Observation, switch: ScreenNode): Int? {
    clickableAncestor(observation, switch.id)?.let { return it }
    return findTextRow(observation, OpenWlan.SWITCH_TEXT)
}

/** 从节点自己开始沿父编号向上找第一个 clickable 节点；父链断裂或成环返回 null。 */
internal fun clickableAncestor(observation: Observation, nodeId: Int): Int? {
    val byId = observation.nodes.associateBy { it.id }
    var current = byId[nodeId]
    val visited = HashSet<Int>()
    while (current != null && visited.add(current.id)) {
        if (current.clickable) return current.id
        current = current.parentId?.let(byId::get)
    }
    return null
}

/** 文档顺序里第一个自身或祖先可点击的匹配节点。 */
internal fun firstClickableRow(
    observation: Observation,
    predicate: (ScreenNode) -> Boolean,
): Int? {
    for (node in observation.nodes) {
        if (!predicate(node)) continue
        clickableAncestor(observation, node.id)?.let { return it }
    }
    return null
}
