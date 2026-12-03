package com.autodroid.assistant.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.probe.A11yConfirmationState
import com.autodroid.assistant.probe.A11yRunResult
import com.autodroid.assistant.probe.StartResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 无障碍确认页。只触发和订阅进程里的 runner，不自动开始、不自动重试。
 * 页面关闭只取消订阅，正在跑的确认继续，结果仍会保存。
 */
class A11yConfirmationActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var app: AutoDroidApp
    private lateinit var testInput: EditText
    private lateinit var coexistValue: TextView
    private lateinit var launcherValue: TextView
    private lateinit var writeValue: TextView
    private lateinit var lastRunText: TextView
    private lateinit var startButton: Button
    private lateinit var statusText: TextView

    /** 这次页面里 start() 返回过服务未连接；下一次成功开始后清掉。 */
    private var serviceNotConnected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_a11y_confirmation)
        app = application as AutoDroidApp

        testInput = findViewById(R.id.a11y_test_input)
        coexistValue = findViewById(R.id.a11y_coexist_value)
        launcherValue = findViewById(R.id.a11y_launcher_value)
        writeValue = findViewById(R.id.a11y_write_value)
        lastRunText = findViewById(R.id.a11y_last_run)
        startButton = findViewById(R.id.start_a11y_confirmation)
        statusText = findViewById(R.id.a11y_status)

        // 上一次确认留下的测试串不能变成这一次的通过证据。
        testInput.setText("")
        startButton.setOnClickListener { startConfirmation() }
        findViewById<Button>(R.id.open_a11y_settings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        scope.launch { app.a11yConfirmationRunner.running.collect { render() } }
        scope.launch { app.a11yConfirmationRunner.lastRun.collect { render() } }
        scope.launch {
            combine(
                app.a11yConfirmationStore.state,
                app.a11yConfirmationStore.confirmation,
            ) { _, _ -> Unit }.collect { render() }
        }
        render()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startConfirmation() {
        startButton.isEnabled = false
        testInput.setText("")
        serviceNotConnected = false
        val result = app.a11yConfirmationRunner.start()
        serviceNotConnected = result == StartResult.ServiceNotConnected
        render()
    }

    /**
     * 结果同时看 store（文件）和 runner（本次运行）。
     * 一次运行结束后以 lastRun 为准并显示包名和节点数，即使保存失败；
     * 否则只有当前构建的 Confirmed / Failed 才展示记录，旧构建或坏文件显示「未检查」。
     */
    private fun render() {
        val last = app.a11yConfirmationRunner.lastRun.value
        val storedState = app.a11yConfirmationStore.state.value
        val record = last?.confirmation ?: app.a11yConfirmationStore.confirmation.value
        val showRecord = last != null || storedState != A11yConfirmationState.Unconfirmed
        if (showRecord && record != null) {
            bindResult(coexistValue, record.coexistsWithScene)
            bindResult(launcherValue, record.readsLauncherNodes)
            bindResult(writeValue, record.writesChineseText)
        } else {
            bindResult(coexistValue, null)
            bindResult(launcherValue, null)
            bindResult(writeValue, null)
        }
        bindLastRun(last)

        val running = app.a11yConfirmationRunner.running.value
        startButton.isEnabled = !running
        startButton.setText(if (running) R.string.a11y_running else R.string.action_start_a11y)
        statusText.text = when {
            running -> ""
            serviceNotConnected -> getString(R.string.a11y_service_not_connected)
            last != null -> getString(
                if (last.saved) R.string.a11y_saved else R.string.a11y_save_failed,
            )
            else -> ""
        }
    }

    /** null 表示未检查；只有 true / false 显示通过 / 没通过。 */
    private fun bindResult(view: TextView, passed: Boolean?) {
        view.setText(
            when (passed) {
                null -> R.string.a11y_result_unchecked
                true -> R.string.a11y_result_passed
                false -> R.string.a11y_result_failed
            },
        )
    }

    /** 桌面包名和可见节点数只在这里显示，不落盘。 */
    private fun bindLastRun(last: A11yRunResult?) {
        val packageName = last?.launcherPackage
        if (last == null) {
            lastRunText.visibility = View.GONE
            return
        }
        lastRunText.visibility = View.VISIBLE
        lastRunText.text = if (packageName == null) {
            getString(R.string.a11y_last_run_unknown, last.visibleNodeCount)
        } else {
            getString(R.string.a11y_last_run, packageName, last.visibleNodeCount)
        }
    }
}
