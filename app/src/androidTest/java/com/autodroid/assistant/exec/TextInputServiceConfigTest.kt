package com.autodroid.assistant.exec

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TextInputServiceConfigTest {

    private val context: Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun serviceIsDeclaredWithTheMinimalConfiguration() {
        val info = installedService()

        assertEquals(
            TextInputService::class.java.name,
            info.resolveInfo.serviceInfo.name,
        )
        assertTrue(
            "canRetrieveWindowContent",
            info.capabilities and
                AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0,
        )
        assertEquals(
            "canPerformGestures",
            0,
            info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES,
        )
        assertTrue(
            "flagReportViewIds",
            info.flags and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS != 0,
        )
        assertEquals(
            "flagIncludeNotImportantViews",
            0,
            info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS,
        )
        assertEquals(
            "flagRetrieveInteractiveWindows",
            0,
            info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS,
        )
        assertEquals(
            "flagRequestFilterKeyEvents",
            0,
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS,
        )
        assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, info.eventTypes)
    }

    @Test
    fun descriptionMentionsReadingAndWritingButNotClicking() {
        val info = installedService()

        val description = info.loadDescription(context.packageManager).orEmpty()
        assertTrue(description, description.contains("读取"))
        assertTrue(description, description.contains("写入"))
        assertFalse(description, description.contains("点击"))

        val label = info.resolveInfo.serviceInfo
            .loadLabel(context.packageManager)
            .toString()
        assertTrue(label, label.contains("AutoDroid"))
    }

    private fun installedService(): AccessibilityServiceInfo {
        val manager = context.getSystemService(AccessibilityManager::class.java)
            ?: throw AssertionError("AccessibilityManager unavailable")
        return manager.getInstalledAccessibilityServiceList()
            .firstOrNull {
                it.resolveInfo?.serviceInfo?.packageName == context.packageName
            }
            ?: throw AssertionError("AutoDroid accessibility service is not installed")
    }
}
