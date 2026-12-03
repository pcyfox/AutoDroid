package com.autodroid.assistant.log

import com.autodroid.assistant.task.StopReason
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/** 一行日志的六个字段。arg 和 ms 为空时不写进 JSON。 */
internal data class LogRecord(
    /** 本地时间，格式 yyyy-MM-dd'T'HH:mm:ssXXX。 */
    val t: String,
    /** 任务序号。还没有任务时为 0。 */
    val task: Int,
    /** 工具名。停止和崩溃行用 -。 */
    val tool: String,
    /** 工具参数。观察和终态不写，点击只写 node:<编号>。 */
    val arg: String?,
    /** ok、stop:原因、fail:原因、fail:原因:底层原因，或 fail:Uncaught:类名。 */
    val result: String,
    /** 耗时毫秒。只有成功的观察和动作写。 */
    val ms: Long?,
)

/** 把一条日志事件编成一行 JSON。 */
internal object LogLine {
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    /** 事件转成记录。停止和崩溃的工具名固定为 -，不带参数和耗时。 */
    fun record(event: LogEvent, time: OffsetDateTime): LogRecord {
        val text = time.format(timeFormatter)
        return when (event) {
            is LogEvent.Tool -> LogRecord(
                t = text,
                task = event.task,
                tool = event.tool,
                arg = event.arg,
                result = "ok",
                ms = event.ms,
            )

            is LogEvent.Terminal -> LogRecord(
                t = text,
                task = event.task,
                tool = "-",
                arg = null,
                result = terminalResult(event.reason, event.cause),
                ms = null,
            )

            is LogEvent.Uncaught -> LogRecord(
                t = text,
                task = event.task,
                tool = "-",
                arg = null,
                result = "fail:Uncaught:${event.exceptionClass}",
                ms = null,
            )
        }
    }

    /** 编成一行 JSON，不含行尾换行。 */
    fun encode(record: LogRecord): String {
        // JSONObject.toString() 的键顺序在 Android 和测试用 org.json 上不一样。
        // 按固定顺序拼，行文本才能和方案示例一致。字符串仍用 JSONObject.quote。
        val fields = ArrayList<String>(6)
        fields += stringField("t", record.t)
        fields += numberField("task", record.task.toLong())
        fields += stringField("tool", record.tool)
        if (record.arg != null) {
            fields += stringField("arg", record.arg)
        }
        fields += stringField("result", record.result)
        if (record.ms != null) {
            fields += numberField("ms", record.ms)
        }
        return fields.joinToString(prefix = "{", postfix = "}", separator = ",")
    }

    private fun stringField(name: String, value: String): String {
        return "${JSONObject.quote(name)}:${JSONObject.quote(value)}"
    }

    private fun numberField(name: String, value: Long): String {
        return "${JSONObject.quote(name)}:$value"
    }

    /** 完成为 ok；失败原因写 fail:名字，其余写 stop:名字。底层原因接在末尾。 */
    private fun terminalResult(reason: StopReason?, cause: StopReason?): String {
        if (reason == null) return "ok"
        val prefix = if (reason.isFailure) "fail" else "stop"
        val base = "$prefix:${reason.name}"
        return if (cause == null) base else "$base:${cause.name}"
    }
}
