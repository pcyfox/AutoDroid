package com.autodroid.assistant.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.data.ApiKeyState
import com.autodroid.assistant.exec.VerifiedApps
import com.autodroid.assistant.probe.A11yConfirmationState
import com.autodroid.assistant.probe.DeviceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 主界面。订阅设备探针和无障碍确认状态，把状态显示成检查清单。 */
class MainActivity : Activity() {

    /** 跟着这个界面走。界面销毁时取消，不影响进程里正在进行的检查。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var rootValue: TextView
    private lateinit var selinuxValue: TextView
    private lateinit var a11yValue: TextView
    private lateinit var description: TextView
    private lateinit var a11yDescription: TextView
    private lateinit var apiKeyValue: TextView
    private lateinit var apiKeyDescription: TextView
    private lateinit var verifiedAppsValue: TextView
    private lateinit var verifiedAppsDescription: TextView
    private lateinit var a11yButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val app = application as AutoDroidApp

        rootValue = findViewById(R.id.status_root_value)
        selinuxValue = findViewById(R.id.status_selinux_value)
        a11yValue = findViewById(R.id.status_a11y_value)
        description = findViewById(R.id.status_description)
        a11yDescription = findViewById(R.id.status_a11y_description)
        apiKeyValue = findViewById(R.id.status_api_key_value)
        apiKeyDescription = findViewById(R.id.status_api_key_description)
        verifiedAppsValue = findViewById(R.id.status_verified_apps_value)
        verifiedAppsDescription = findViewById(R.id.status_verified_apps_description)
        a11yButton = findViewById(R.id.open_a11y)
        findViewById<Button>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.open_task).setOnClickListener {
            startActivity(Intent(this, TaskActivity::class.java))
        }
        a11yButton.setOnClickListener {
            startActivity(Intent(this, A11yConfirmationActivity::class.java))
        }

        // StateFlow 会重放当前值，所以旋转屏幕不会重新建 shell。
        scope.launch {
            combine(
                app.deviceProbe.status,
                app.a11yConfirmationStore.state,
                app.apiKeyStore.state,
            ) { status, a11y, key ->
                Triple(status, a11y, key)
            }.collect { (status, a11y, key) ->
                bind(status, a11y, key)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 把状态填进五行和四段说明。没有说明时清空；已验证应用只显示数量。 */
    private fun bind(status: DeviceStatus, a11y: A11yConfirmationState, key: ApiKeyState) {
        val texts = statusTexts(status, a11y, key, VerifiedApps.packages.size, packageName)
        rootValue.setText(texts.root)
        selinuxValue.setText(texts.selinux)
        a11yValue.setText(texts.a11y)
        apiKeyValue.setText(texts.apiKey)
        verifiedAppsValue.text = getString(texts.verifiedApps, texts.verifiedAppsArg)
        val descriptionRes = texts.description
        description.text = if (descriptionRes == null) {
            ""
        } else {
            texts.descriptionArg
                ?.let { getString(descriptionRes, it) }
                ?: getString(descriptionRes)
        }
        a11yDescription.text = texts.a11yDescription?.let { getString(it) } ?: ""
        apiKeyDescription.text = texts.apiKeyDescription?.let { getString(it) } ?: ""
        verifiedAppsDescription.text = texts.verifiedAppsDescription?.let { getString(it) } ?: ""
        a11yButton.setText(
            if (a11y == A11yConfirmationState.Confirmed) {
                R.string.action_reconfirm_a11y
            } else {
                R.string.action_confirm_a11y
            },
        )
    }
}
