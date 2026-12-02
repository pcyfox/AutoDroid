package com.autodroid.assistant.ui

import android.app.Activity
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 本机日志页，只读。每次回到前台重新读文件，最新一行在上面。 */
class LogActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        val lines = findViewById<ListView>(R.id.log_lines)
        val empty = findViewById<TextView>(R.id.log_empty)
        lines.emptyView = empty
    }

    override fun onResume() {
        super.onResume()
        val lines = findViewById<ListView>(R.id.log_lines)
        // 重新进入时取消上一次还没完成的读取，避免清空后还显示旧行。
        loadJob?.cancel()
        loadJob = scope.launch {
            val oldestFirst = (application as AutoDroidApp).operationLog.snapshot()
            // 文件里从旧到新。界面反过来，原样显示 JSON 行。
            lines.adapter = ArrayAdapter(
                this@LogActivity,
                R.layout.item_log_line,
                oldestFirst.reversed(),
            )
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
