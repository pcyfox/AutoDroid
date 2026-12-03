package com.autodroid.assistant.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.data.ApiKeyState
import com.autodroid.assistant.exec.VerifiedApps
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
 * 设置页：查看和清空日志、停止当前任务、保存和清除 API 密钥、删除本机数据。
 * 停止走 TaskEngine；保存、清除和删除共用一个忙碌标志，避免同时改密钥文件。
 */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dialog: AlertDialog? = null
    private lateinit var app: AutoDroidApp

    private lateinit var phrasesText: TextView
    private lateinit var verifiedAppsText: TextView
    private lateinit var deleteHint: TextView
    private lateinit var keyInput: EditText
    private lateinit var keyStatus: TextView
    private lateinit var stopButton: Button
    private lateinit var deleteButton: Button
    private lateinit var saveKeyButton: Button
    private lateinit var clearKeyButton: Button

    private var taskBusy = false
    private var dataBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        app = application as AutoDroidApp
        val clearStatus = findViewById<TextView>(R.id.clear_log_status)
        val stopStatus = findViewById<TextView>(R.id.stop_status)
        val deleteStatus = findViewById<TextView>(R.id.delete_data_status)
        phrasesText = findViewById(R.id.verified_phrases)
        verifiedAppsText = findViewById(R.id.verified_apps)
        deleteHint = findViewById(R.id.delete_data_hint)
        keyInput = findViewById(R.id.api_key_input)
        keyStatus = findViewById(R.id.api_key_status)
        stopButton = findViewById(R.id.stop_task)
        deleteButton = findViewById(R.id.delete_data)
        saveKeyButton = findViewById(R.id.action_save_key)
        clearKeyButton = findViewById(R.id.action_clear_key)

        verifiedAppsText.text = getString(R.string.status_apps_count, VerifiedApps.packages.size)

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
        saveKeyButton.setOnClickListener {
            val key = keyInput.text?.toString().orEmpty()
            if (key.isBlank()) {
                keyStatus.setText(R.string.status_key_empty)
                return@setOnClickListener
            }
            runKeyOperation {
                val saved = app.apiKeyStore.save(key)
                keyStatus.setText(
                    if (saved) {
                        // 保存成功后立刻清空输入框，不把明文留在界面里。
                        keyInput.setText("")
                        R.string.status_key_saved
                    } else {
                        R.string.status_key_save_failed
                    },
                )
            }
        }
        clearKeyButton.setOnClickListener {
            showConfirm(R.string.confirm_clear_key) {
                runKeyOperation {
                    val cleared = app.apiKeyStore.clear()
                    keyStatus.setText(
                        if (cleared) {
                            keyInput.setText("")
                            R.string.status_key_cleared
                        } else {
                            R.string.status_key_clear_failed
                        },
                    )
                }
            }
        }
        deleteButton.setOnClickListener {
            showConfirm(R.string.confirm_delete_data) {
                runKeyOperation {
                    val removed = app.localDataEraser.eraseAll()
                    // 删掉文件后无障碍行和密钥行都要回到未配置状态。
                    app.a11yConfirmationStore.refresh()
                    app.apiKeyStore.refresh()
                    showKeyState()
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
                bindTask(state, terminal, stopStatus)
            }
        }
        loadPhrases()
    }

    override fun onResume() {
        super.onResume()
        loadPhrases()
        scope.launch {
            app.apiKeyStore.refresh()
            showKeyState()
            updateActionButtons()
        }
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
        stopStatus: TextView,
    ) {
        taskBusy = isTaskBusy(state)
        stopButton.isEnabled = taskBusy && state != TaskState.Stopping
        deleteHint.visibility = if (taskBusy) View.VISIBLE else View.GONE
        updateActionButtons()

        when {
            taskBusy -> stopStatus.setText(R.string.task_stop_running)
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

    /** 保存、清除、删除进行中时三个按钮都禁用；停止按钮只跟任务状态走。 */
    private fun updateActionButtons() {
        deleteButton.isEnabled = !taskBusy && !dataBusy
        saveKeyButton.isEnabled = !dataBusy
        clearKeyButton.isEnabled = !dataBusy && app.apiKeyStore.state.value == ApiKeyState.Saved
    }

    /** 页面重建和删除之后按文件状态显示已保存或未保存，不显示上一次的操作结果。 */
    private fun showKeyState() {
        keyStatus.setText(
            if (app.apiKeyStore.state.value == ApiKeyState.Saved) {
                R.string.status_saved
            } else {
                R.string.status_not_saved
            },
        )
    }

    /** 保存、清除和删除共用忙碌标志；协程结束后无论成功失败都恢复按钮。 */
    private fun runKeyOperation(block: suspend () -> Unit) {
        scope.launch {
            dataBusy = true
            updateActionButtons()
            try {
                block()
            } finally {
                dataBusy = false
                updateActionButtons()
            }
        }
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
