package com.autodroid.assistant.perception

/**
 * 一次 dump 的感知层结果。
 * [Failed] 到 PR7 才映射成 DumpFailed；[Cancelled] 不一定是停止，由编排器看停止原因决定。
 */
sealed interface DumpResult {

    /** 命令正常结束，文件已解析成观察。 */
    data class Success(val observation: Observation) : DumpResult

    /** 超时、退出码非 0、文件缺失或为空、XML 不能解析。 */
    data object Failed : DumpResult

    /** shell 在等待期间退出，或被停止路径关掉。不解析文件。 */
    data object Cancelled : DumpResult
}
