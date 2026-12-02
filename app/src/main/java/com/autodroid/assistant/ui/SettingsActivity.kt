package com.autodroid.assistant.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.task.StopReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 设置页：查看和清空日志、停止当前任务、删除本机数据。三项结果各写在自己的文字上。 */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val app = application as AutoDroidApp
        val clearStatus = findViewById<TextView>(R.id.clear_log_status)
        val stopButton = findViewById<Button>(R.id.stop_task)
        val stopStatus = findViewById<TextView>(R.id.stop_status)
        val deleteStatus = findViewById<TextView>(R.id.delete_data_status)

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
            app.stopController.request(StopReason.UserStop)
        }
        findViewById<Button>(R.id.delete_data).setOnClickListener {
            showConfirm(R.string.confirm_delete_data) {
                scope.launch {
                    val removed = app.localDataEraser.eraseAll()
                    deleteStatus.setText(
                        if (removed) R.string.status_data_deleted else R.string.status_data_delete_failed,
                    )
                }
            }
        }
        scope.launch {
            // 停止按钮只跟着原因变。有原因就禁用。
            app.stopController.reason.collect { reason ->
                if (reason == null) {
                    stopStatus.setText(R.string.status_stop_idle)
                    stopButton.isEnabled = true
                } else {
                    stopStatus.text = getString(R.string.status_stop_requested, reason.name)
                    stopButton.isEnabled = false
                }
            }
        }
    }

    override fun onDestroy() {
        dialog?.dismiss()
        dialog = null
        scope.cancel()
        super.onDestroy()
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
