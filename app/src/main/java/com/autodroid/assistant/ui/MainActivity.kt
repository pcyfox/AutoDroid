package com.autodroid.assistant.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.probe.DeviceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 主界面。订阅进程里那一个设备探针，把状态显示成检查清单。 */
class MainActivity : Activity() {

    /** 跟着这个界面走。界面销毁时取消，不影响进程里正在进行的检查。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var rootValue: TextView
    private lateinit var selinuxValue: TextView
    private lateinit var description: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootValue = findViewById(R.id.status_root_value)
        selinuxValue = findViewById(R.id.status_selinux_value)
        description = findViewById(R.id.status_description)
        findViewById<Button>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.open_task).setOnClickListener {
            startActivity(Intent(this, TaskActivity::class.java))
        }

        // StateFlow 会重放当前值，所以旋转屏幕不会重新建 shell。
        scope.launch {
            (application as AutoDroidApp).deviceProbe.status.collect { status ->
                bind(status)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 把状态填进 root、SELinux 和说明三行。没有说明时清空说明文字。 */
    private fun bind(status: DeviceStatus) {
        val texts = statusTexts(status, packageName)
        rootValue.setText(texts.root)
        selinuxValue.setText(texts.selinux)
        val descriptionRes = texts.description
        if (descriptionRes == null) {
            description.text = ""
        } else {
            description.text = texts.descriptionArg
                ?.let { getString(descriptionRes, it) }
                ?: getString(descriptionRes)
        }
    }
}
