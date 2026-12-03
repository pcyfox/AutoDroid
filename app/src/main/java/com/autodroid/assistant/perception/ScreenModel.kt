package com.autodroid.assistant.perception

/**
 * 屏幕坐标矩形。纯 Kotlin 值类型，JVM 单元测试不需要 Android 框架的 Rect。
 * 坐标是 dump 里的屏幕坐标，不按屏幕尺寸裁剪。
 */
data class Bounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left

    val height: Int get() = bottom - top

    /** 整数除法取中心，供以后按坐标点击使用。 */
    val centerX: Int get() = (left + right) / 2

    val centerY: Int get() = (top + bottom) / 2

    /** 宽或高不大于 0。空 bounds 的节点仍留在观察里，点击阶段再拒绝。 */
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        /** 属性缺失、格式不对或右小于左、下小于上时落成这个值。 */
        val EMPTY = Bounds(0, 0, 0, 0)
    }
}

/**
 * 一次观察里的一个节点。id 是本次观察内从 1 起的前序编号，不是 resource-id，也不跨观察稳定。
 * parentId 只留在本地，供找最近可点击祖先，不进入模型载荷。
 */
data class ScreenNode(
    val id: Int,
    val text: String?,
    val resourceId: String?,
    val bounds: Bounds,
    val clickable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val selected: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val packageName: String?,
    val contentDescription: String?,
    val parentId: Int?,
)

/**
 * 一次成功的 dump 解析结果。observationId 只用于区分内存里的观察，不持久化。
 * 空壳不存字段，只能由 [isHollow] 从节点集合算出。
 */
data class Observation(
    val observationId: Long,
    val nodes: List<ScreenNode>,
)

/**
 * 没有任何非空 text、没有任何非空 contentDescription，并且没有 clickable 节点时为 true。
 * 空白字符算有文字；PR5 的安全闸复用这一份判定，不另写。
 */
fun Observation.isHollow(): Boolean = nodes.none { node ->
    !node.text.isNullOrEmpty() ||
        !node.contentDescription.isNullOrEmpty() ||
        node.clickable
}
