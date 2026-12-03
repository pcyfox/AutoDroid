package com.autodroid.assistant.ui

import android.app.Activity
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autodroid.assistant.AutoDroidApp
import com.autodroid.assistant.R
import com.autodroid.assistant.data.ApiKeyState
import com.autodroid.assistant.data.LocalData
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 设置页保存和清除走真实页面与生产别名。设备上已有真实密钥时跳过，
 * Assume 放在 try/finally 之前，跳过路径不会执行 clear()。
 */
@RunWith(AndroidJUnit4::class)
class SettingsKeyUiTest {

    @Test
    fun saveShowsStatusAndMainActivitySeesSaved() {
        val app = ApplicationProvider.getApplicationContext<AutoDroidApp>()
        runBlocking { app.apiKeyStore.refresh() }
        Assume.assumeTrue(app.apiKeyStore.state.value == ApiKeyState.NotSaved)

        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val input = activity.findViewById<EditText>(R.id.api_key_input)
                    input.setText("")
                    activity.findViewById<Button>(R.id.action_save_key).performClick()
                    assertEquals(
                        activity.getString(R.string.status_key_empty),
                        activity.findViewById<TextView>(R.id.api_key_status).text.toString(),
                    )
                }
                scenario.onActivity { activity ->
                    activity.findViewById<EditText>(R.id.api_key_input).setText(TEST_KEY)
                    activity.findViewById<Button>(R.id.action_save_key).performClick()
                }
                awaitText(scenario, R.id.api_key_status, app.getString(R.string.status_key_saved))
                scenario.onActivity { activity ->
                    assertEquals(
                        "",
                        activity.findViewById<EditText>(R.id.api_key_input).text.toString(),
                    )
                }
                assertTrue(keyFile(app).isFile)
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitText(scenario, R.id.status_api_key_value, app.getString(R.string.status_saved))
            }
        } finally {
            runBlocking { app.apiKeyStore.clear() }
        }

        assertFalse(keyFile(app).exists())
        assertEquals(ApiKeyState.NotSaved, app.apiKeyStore.state.value)
    }

    private fun <T : Activity> awaitText(
        scenario: ActivityScenario<T>,
        viewId: Int,
        expected: String,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = System.currentTimeMillis() + 10_000
        var actual = ""
        while (System.currentTimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                actual = activity.findViewById<TextView>(viewId).text.toString()
            }
            if (actual == expected) return
            Thread.sleep(50)
        }
        fail("expected $expected but was $actual")
    }

    private fun keyFile(app: AutoDroidApp): File =
        File(File(app.filesDir, LocalData.SECRETS_DIR), LocalData.API_KEY_FILE)

    private companion object {
        const val TEST_KEY = "sk-test-not-a-real-key"
    }
}
