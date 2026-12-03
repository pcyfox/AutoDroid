package com.autodroid.assistant.perception

/**
 * 当前观察的唯一持有者。只保留最新一份，不保留历史。
 * 替换后旧编号查不到，这就是节点编号有效期的全部实现。
 */
class ObservationStore {

    private var current: Observation? = null

    /** 直接换成新观察，不合并节点、不校验。由 task 调度器单线程调用。 */
    fun replace(next: Observation) {
        current = next
    }

    /** 只在当前观察里按 id 线性查找，找不到返回 null。不计算中心点，不抛异常。 */
    fun node(id: Int): ScreenNode? = current?.nodes?.firstOrNull { it.id == id }

    /** 当前观察的编号；没有当前观察时返回 null。执行器用它挡住过期编号。 */
    fun currentObservationId(): Long? = current?.observationId
}
