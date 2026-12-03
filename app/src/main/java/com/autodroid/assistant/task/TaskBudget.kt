package com.autodroid.assistant.task

/**
 * 观察和动作的纯计数，每个任务从零开始。
 * 上限默认 27 / 24；测试夹具可以缩小上限来走到两个边界。
 */
class TaskBudget(
    val observationLimit: Int = OBSERVATION_LIMIT,
    val actionLimit: Int = ACTION_LIMIT,
) {

    var observations: Int = 0
        private set

    var actions: Int = 0
        private set

    /** 还能再观察一次。本档不保留收尾读取的位置。 */
    fun canObserve(): Boolean = observations < observationLimit

    /** 还能再执行一个动作。 */
    fun canAct(): Boolean = actions < actionLimit

    fun recordObservation() {
        observations += 1
    }

    fun recordAction() {
        actions += 1
    }

    companion object {
        /** 27 = 首轮 1 + 最多 24 个动作复查 + done 1 + 余量 1。 */
        const val OBSERVATION_LIMIT = 27

        /** 25 次请求里最后一轮留给 done，所以正常完成最多 24 个动作。 */
        const val ACTION_LIMIT = 24
    }
}
