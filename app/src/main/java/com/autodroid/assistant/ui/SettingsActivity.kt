package com.autodroid.assistant.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.task.StopReason
import com.autodroid.assistant.task.TaskState
import com.autodroid.assistant.task.TaskTerminal
import com.autodroid.assistant.task.isTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 设置页：查看和清空日志、停止当前任务、删除本机数据、只读的已验证说法。
 * 停止走 TaskEngine，删除只在任务不运行时可用：终态保留在枚举里，不能按 Idle 判断。
 */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dialog: AlertDialog? = null

    private lateinit var phrasesText: TextView
    private lateinit var deleteHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val app = application as AutoDroidApp
        val clearStatus = findViewById<TextView>(R.id.clear_log_status)
        val stopButton = findViewById<Button>(R.id.stop_task)
        val stopStatus = findViewById<TextView>(R.id.stop_status)
        val deleteButton = findViewById<Button>(R.id.delete_data)
        val deleteStatus = findViewById<TextView>(R.id.delete_data_status)
        phrasesText = findViewById(R.id.verified_phrases)
        deleteHint = findViewById(R.id.delete_data_hint)

        findViewById<Button>(R.id.view_log).setOnClickListener {
            startActivity(Intent(this, LogActivity::class.java))
        }
        findViewById<Button>(R.id.clear_log).setOnClickListener {
            showConfirm(R.string.confirm_clear_log) {
                scope.launch {
                    val cleared = app.operationLog.clear()
                    clearStatus.setText(
                        if (cleared) R.string.status_log_cleared else R.string.status_log_clear_failed,
                    )
                }
            }
        }
        stopButton.setOnClickListener {
            app.taskEngine.stop(StopReason.UserStop)
        }
        deleteButton.setOnClickListener {
            showConfirm(R.string.confirm_delete_data) {
                scope.launch {
                    val removed = app.localDataEraser.eraseAll()
                    // 删掉文件后主界面的无障碍行要回到「未确认」。
                    app.a11yConfirmationStore.refresh()
                    deleteStatus.setText(
                        if (removed) R.string.status_data_deleted else R.string.status_data_delete_failed,
                    )
                }
            }
        }

        scope.launch {
            combine(app.taskEngine.state, app.taskEngine.lastTerminal) { state, terminal ->
                state to terminal
            }.collect { (state, terminal) ->
                bindTask(state, terminal, stopButton, stopStatus, deleteButton)
            }
        }
        loadPhrases()
    }

    override fun onResume() {
        super.onResume()
        loadPhrases()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        dialog = null
        scope.cancel()
        super.onDestroy()
    }

    /** 任务运行状态决定停止和删除两个按钮；终态不是运行中，删除照常可用。 */
    private fun bindTask(
        state: TaskState,
        terminal: TaskTerminal?,
        stopButton: Button,
        stopStatus: TextView,
        deleteButton: Button,
    ) {
        val busy = isTaskBusy(state)
        stopButton.isEnabled = busy && state != TaskState.Stopping
        deleteButton.isEnabled = !busy
        deleteHint.visibility = if (busy) View.VISIBLE else View.GONE

        when {
            busy -> stopStatus.setText(R.string.task_stop_running)
            terminal != null -> {
                val stateName = getString(taskStateText(terminal.state))
                val reason = terminal.reason
                    ?.let { getString(R.string.task_stop_reason_suffix, it.name) }
                    .orEmpty()
                stopStatus.text = getString(R.string.task_stop_last_terminal, stateName, reason)
            }

            else -> stopStatus.setText(R.string.status_stop_idle)
        }
        if (state.isTerminal) loadPhrases()
    }

    private fun loadPhrases() {
        scope.launch {
            val entries = (application as AutoDroidApp).taskEngine.runnablePhrases()
            phrasesText.text = if (entries.isEmpty()) {
                getString(R.string.settings_phrases_empty)
            } else {
                entries.joinToString("\n") { it.phrase }
            }
        }
    }

    /** 先关掉上一个确认框，再弹出新的。界面销毁时确认框一起关掉。 */
    private fun showConfirm(message: Int, onConfirm: () -> Unit) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(R.string.action_confirm) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
