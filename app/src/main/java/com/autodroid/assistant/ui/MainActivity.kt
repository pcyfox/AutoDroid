package com.autodroid.assistant.ui

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.probe.DeviceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {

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
