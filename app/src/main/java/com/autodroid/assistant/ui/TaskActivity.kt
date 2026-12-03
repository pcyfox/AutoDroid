package com.autodroid.assistant.ui

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.skill.OpenWlan
import com.autodroid.assistant.task.StopReason
import com.autodroid.assistant.task.TaskProgress
import com.autodroid.assistant.task.TaskRequest
import com.autodroid.assistant.task.TaskState
import com.autodroid.assistant.task.TaskTerminal
import com.autodroid.assistant.task.isTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 任务页。只订阅引擎的状态，不持有任务；页面销毁只取消订阅，任务继续跑。
 * 状态、原因、计数都来自进程里的那一个 TaskEngine，旋转后靠 StateFlow 重放恢复。
 */
class TaskActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var stateText: TextView
    private lateinit var reasonText: TextView
    private lateinit var progressText: TextView
    private lateinit var messageText: TextView
    private lateinit var runButton: Button
    private lateinit var stopButton: Button
    private lateinit var phrasesEmpty: TextView
    private lateinit var phraseList: LinearLayout

    private val phraseButtons = mutableListOf<Button>()
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_task)

        val app = application as AutoDroidApp
        stateText = findViewById(R.id.task_state)
        reasonText = findViewById(R.id.task_reason)
        progressText = findViewById(R.id.task_progress)
        messageText = findViewById(R.id.task_message)
        runButton = findViewById(R.id.run_wlan)
        stopButton = findViewById(R.id.stop_task)
        phrasesEmpty = findViewById(R.id.phrases_empty)
        phraseList = findViewById(R.id.phrase_list)

        runButton.setOnClickListener { startProcedure(OpenWlan.NAME) }
        stopButton.setOnClickListener { app.taskEngine.stop(StopReason.UserStop) }

        scope.launch {
            app.taskEngine.state.collect { state -> bindState(state) }
        }
        scope.launch {
            app.taskEngine.lastTerminal.collect { terminal -> bindTerminal(terminal) }
        }
        scope.launch {
            app.taskEngine.progress.collect { progress -> bindProgress(progress) }
        }
        reloadPhrases()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun bindState(state: TaskState) {
        stateText.text = getString(R.string.task_state_value, getString(taskStateText(state)))
        busy = isTaskBusy(state)
        // 运行中禁用开始入口，停止中两个都禁用；终态后反过来。
        runButton.isEnabled = !busy
        phraseButtons.forEach { it.isEnabled = !busy }
        stopButton.isEnabled = busy && state != TaskState.Stopping
        if (state.isTerminal) reloadPhrases()
    }

    private fun bindTerminal(terminal: TaskTerminal?) {
        val reason = terminal?.reason
        reasonText.text = if (reason == null) {
            ""
        } else {
            getString(R.string.task_reason_value, reason.name)
        }
    }

    private fun bindProgress(progress: TaskProgress) {
        val dump = progress.lastDumpMs
        progressText.text = if (dump == null) {
            getString(
                R.string.task_progress_value_no_dump,
                progress.observations,
                progress.actions,
            )
        } else {
            getString(
                R.string.task_progress_value,
                progress.observations,
                progress.actions,
                dump,
            )
        }
    }

    private fun startProcedure(name: String) {
        scope.launch {
            messageText.text = ""
            val terminal = (application as AutoDroidApp).taskEngine.startProcedure(name)
            if (terminal == null) messageText.setText(R.string.task_running_hint)
        }
    }

    private fun startTask(request: TaskRequest) {
        scope.launch {
            messageText.text = ""
            val terminal = (application as AutoDroidApp).taskEngine.start(request)
            if (terminal == null) messageText.setText(R.string.task_running_hint)
        }
    }

    /** 每次开始和每次终态都重新读文件，删除或外部改动之后不拿旧列表。 */
    private fun reloadPhrases() {
        scope.launch {
            val entries = (application as AutoDroidApp).taskEngine.runnablePhrases()
            phraseList.removeAllViews()
            phraseButtons.clear()
            phrasesEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
            for (entry in entries) {
                val button = Button(this@TaskActivity).apply {
                    text = entry.phrase
                    isEnabled = !busy
                    setOnClickListener { startTask(TaskRequest(entry.phrase)) }
                }
                phraseList.addView(button)
                phraseButtons += button
            }
        }
    }
}
