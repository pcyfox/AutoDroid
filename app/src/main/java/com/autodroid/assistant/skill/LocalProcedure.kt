package com.autodroid.assistant.skill

import com.autodroid.assistant.perception.Observation

/**
 * 一个命名过程。实例每次运行新建，步号在实例内部推进。
 * 过程不持有 shell，也不直接调用感知或执行；动作交给任务引擎。
 */
interface LocalProcedure {

    /** 进程内注册名，例如 OpenWlan。 */
    val name: String

    /** 成功跑完后写进说法文件的那句话。 */
    val phrase: String

    /**
     * 看当前观察，返回下一步。返回动作时推进自己的步号。
     * 观察已经过安全闸，编号属于这份观察。
     */
    fun nextStep(observation: Observation): ProcedureStep

    /** 真表示这一次读取失败时按收尾读失败处理。必须在读取之前调用。 */
    fun isConfirming(): Boolean
}

/** 本地过程的一步。 */
sealed interface ProcedureStep {

    /** 打开设置首页，走命令目录里的 open_settings。 */
    data object OpenSettings : ProcedureStep

    /** 点击当前观察里的编号。 */
    data class TapNode(val nodeId: Int) : ProcedureStep

    /** 过程没有下一步，这次观察已经写进日志。 */
    data object Complete : ProcedureStep

    /** 当前观察不是过程预期的界面。 */
    data object UnexpectedScreen : ProcedureStep
}
