package com.autodroid.assistant.safety

import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LockscreenRedactionTest {

    @Test
    fun lockscreenRemovesNotificationTitleAndTextOnly() {
        val observation = Observation(
            7L,
            listOf(
                node(1, resourceId = "element:lockscreen", packageName = "com.android.systemui"),
                node(2, text = "synthetic-title", resourceId = "android:id/title"),
                node(3, contentDescription = "synthetic-text", resourceId = "android:id/text"),
                node(4, resourceId = "com.android.systemui:id/expandableNotificationRow"),
                node(5, text = "synthetic-keep", resourceId = "com.android.systemui:id/keep"),
            ),
        )

        val redacted = observation.withoutNotificationText()

        assertEquals(7L, redacted.observationId)
        assertEquals(listOf(1, 4, 5), redacted.nodes.map { it.id })
        assertEquals(
            listOf("element:lockscreen", "com.android.systemui:id/expandableNotificationRow", "com.android.systemui:id/keep"),
            redacted.nodes.map { it.resourceId },
        )
        // 输入观察不变，函数不就地修改。
        assertEquals(5, observation.nodes.size)
    }

    @Test
    fun nonLockscreenReturnsSameObservation() {
        val observation = Observation(
            8L,
            listOf(
                node(1, text = "synthetic", resourceId = "android:id/title"),
                node(2, text = "synthetic", resourceId = "android:id/text"),
            ),
        )

        assertSame(observation, observation.withoutNotificationText())
    }

    private fun node(
        id: Int,
        text: String? = null,
        contentDescription: String? = null,
        resourceId: String? = null,
        packageName: String? = "com.android.settings",
    ): ScreenNode = ScreenNode(
        id = id,
        text = text,
        resourceId = resourceId,
        bounds = Bounds(0, 0, 100, 100),
        clickable = false,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = packageName,
        contentDescription = contentDescription,
        parentId = null,
    )
}
