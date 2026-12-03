package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.ScreenNode

/** 解出来的点击目标：最近可点击节点和它的整数中心点。 */
data class TapTarget(val node: ScreenNode, val x: Int, val y: Int)

/** 编号解析的四种结果，错误文案由上层映射，这里不带停止原因。 */
sealed interface TapResolution {
    data class Target(val target: TapTarget) : TapResolution

    /** 编号不在当前观察里。 */
    data object NodeIdExpired : TapResolution

    /** 沿父编号找不到可点击节点，或父链断裂、成环。 */
    data object NotClickable : TapResolution

    /** 目标可点击但 bounds 宽或高不大于 0。 */
    data object EmptyBounds : TapResolution
}

/**
 * 从编号找可点击目标：自己可点击就用自己，否则沿父编号向上找最近的可点击祖先。
 * 找不到、父编号缺失或成环都返回 [TapResolution.NotClickable]，不计算中心点以外的坐标。
 */
fun resolveTapTarget(nodeId: Int, lookup: (Int) -> ScreenNode?): TapResolution {
    var current = lookup(nodeId) ?: return TapResolution.NodeIdExpired
    val visited = mutableSetOf<Int>()
    while (true) {
        // 已访问集合挡住坏数据造成的环，不依赖解析器一定没有环。
        if (!visited.add(current.id)) return TapResolution.NotClickable
        if (current.clickable) {
            val bounds = current.bounds
            return if (bounds.isEmpty) {
                TapResolution.EmptyBounds
            } else {
                TapResolution.Target(TapTarget(current, bounds.centerX, bounds.centerY))
            }
        }
        current = current.parentId?.let(lookup) ?: return TapResolution.NotClickable
    }
}
