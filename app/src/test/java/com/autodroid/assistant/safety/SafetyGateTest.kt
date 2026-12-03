package com.autodroid.assistant.safety

import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.log.LogLine
import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenNode
import com.autodroid.assistant.task.StopReason
import java.time.OffsetDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    private val gate = SafetyGate()

    @Test
    fun emptyListIsHollowDump() {
        assertEquals(
            SafetyVerdict.Deny(StopReason.HollowDump),
            gate.assess(Observation(1L, emptyList())),
        )
    }

    @Test
    fun screenOffShapeIsHollowDump() {
        // 息屏 dump 的形状：一串没有文字、没有描述、不可点击的节点。
        val observation = Observation(1L, (1..14).map { node(it) })

        assertEquals(SafetyVerdict.Deny(StopReason.HollowDump), gate.assess(observation))
    }

    @Test
    fun whitespaceTextIsNotHollow() {
        assertAllowed(node(text = " "))
    }

    @Test
    fun clickableIconIsAllowed() {
        assertAllowed(node(clickable = true, packageName = "bitpit.launcher"))
    }

    @Test
    fun lockscreenMarkerIsDenied() {
        assertDenied(
            StopReason.SensitiveLockscreen,
            node(text = "synthetic", resourceId = "element:lockscreen", packageName = "com.android.systemui"),
        )
    }

    @Test
    fun lockscreenMarkerSubstringIsDenied() {
        assertDenied(
            StopReason.SensitiveLockscreen,
            node(text = "synthetic", resourceId = "x:id/element:lockscreen", packageName = "com.android.systemui"),
        )
    }

    @Test
    fun lockscreenTakesPriorityOverNotificationPasswordAndPayment() {
        assertDenied(
            StopReason.SensitiveLockscreen,
            node(
                id = 1,
                text = "支付",
                resourceId = "element:lockscreen",
                packageName = "com.android.systemui",
                password = true,
            ),
            node(
                id = 2,
                resourceId = "com.android.systemui:id/notification_stack_scroller",
                packageName = "com.android.systemui",
            ),
        )
    }

    @Test
    fun notificationScrollerIsUnclear() {
        assertDenied(
            StopReason.ScreenUnclear,
            node(
                text = "synthetic",
                resourceId = "com.android.systemui:id/notification_stack_scroller",
                packageName = "com.android.systemui",
            ),
        )
    }

    @Test
    fun notificationRowIsUnclear() {
        assertDenied(
            StopReason.ScreenUnclear,
            node(
                text = "synthetic",
                resourceId = "com.android.systemui:id/expandableNotificationRow",
                packageName = "com.android.systemui",
            ),
        )
    }

    @Test
    fun notificationShadeTakesPriorityOverPassword() {
        assertDenied(
            StopReason.ScreenUnclear,
            node(
                text = "synthetic",
                resourceId = "com.android.systemui:id/expandableNotificationRow",
                packageName = "com.android.systemui",
                password = true,
            ),
        )
    }

    @Test
    fun ordinaryNotificationSettingsIdIsAllowed() {
        assertAllowed(
            node(
                text = "设置",
                resourceId = "com.foo:id/notification_settings",
                packageName = "com.foo",
            ),
        )
    }

    @Test
    fun noPackageNameIsUnclear() {
        // 无锁屏 id、无通知栏标记，只为覆盖包名规则。
        assertDenied(StopReason.ScreenUnclear, node(text = "synthetic", packageName = null))
    }

    @Test
    fun onlySystemUiIsUnclear() {
        // 无锁屏 id、无通知栏标记，只为覆盖包名规则。
        assertDenied(StopReason.ScreenUnclear, node(text = "synthetic", packageName = "com.android.systemui"))
    }

    @Test
    fun mixedSystemUiAndAppIsAllowed() {
        assertAllowed(
            node(id = 1, text = "synthetic", packageName = "com.android.systemui"),
            node(id = 2, text = "synthetic", packageName = "bitpit.launcher"),
        )
    }

    @Test
    fun systemUiPrefixedPackageIsAllowed() {
        assertAllowed(node(text = "synthetic", packageName = "com.android.systemui.plugin"))
    }

    @Test
    fun passwordIsDenied() {
        assertDenied(
            StopReason.SensitivePassword,
            node(text = "synthetic", packageName = "com.android.settings", password = true),
        )
    }

    @Test
    fun passwordWithoutTextIsDenied() {
        assertDenied(
            StopReason.SensitivePassword,
            node(id = 1, text = "synthetic"),
            node(id = 2, password = true),
        )
    }

    @Test
    fun passwordTakesPriorityOverPayment() {
        assertDenied(
            StopReason.SensitivePassword,
            node(text = "支付", password = true),
        )
    }

    @Test
    fun everyPaymentWordIsDenied() {
        PAYMENT_WORDS.forEach { word ->
            val verdict = gate.assess(Observation(1L, listOf(node(text = word))))
            assertEquals("word $word", SafetyVerdict.Deny(StopReason.SensitivePayment), verdict)
        }
    }

    @Test
    fun paymentTextIsCaseInsensitive() {
        listOf("PAY", "pay", "pAyMeNt").forEach { text ->
            assertEquals(text, SafetyVerdict.Deny(StopReason.SensitivePayment), gate.assess(Observation(1L, listOf(node(text = text)))))
        }
    }

    @Test
    fun paymentTextInContentDescriptionIsDenied() {
        assertDenied(
            StopReason.SensitivePayment,
            node(contentDescription = "Pay"),
        )
    }

    @Test
    fun paymentSubstringIsDenied() {
        listOf("支付方式", "PayPal").forEach { text ->
            assertEquals(text, SafetyVerdict.Deny(StopReason.SensitivePayment), gate.assess(Observation(1L, listOf(node(text = text)))))
        }
    }

    @Test
    fun paymentWordOnlyInResourceIdIsAllowed() {
        assertAllowed(
            node(
                text = "按钮",
                resourceId = "com.foo:id/payment_button",
                packageName = "com.foo",
            ),
        )
    }

    @Test
    fun exactlyNodeLimitIsAllowed() {
        val observation = Observation(1L, (1..SafetyGate.NODE_LIMIT).map { node(it, text = "项目") })

        assertEquals(SafetyVerdict.Allow, gate.assess(observation))
    }

    @Test
    fun overNodeLimitIsDenied() {
        val observation = Observation(1L, (1..SafetyGate.NODE_LIMIT + 1).map { node(it, text = "项目") })

        assertEquals(SafetyVerdict.Deny(StopReason.NodeLimit), gate.assess(observation))
    }

    @Test
    fun nodeLimitComesAfterSpecificRules() {
        val lockscreenNodes = (1..SafetyGate.NODE_LIMIT + 1).map { id ->
            if (id == 1) {
                node(id, text = "项目", resourceId = "element:lockscreen", packageName = "com.android.systemui")
            } else {
                node(id, text = "项目")
            }
        }
        assertEquals(
            SafetyVerdict.Deny(StopReason.SensitiveLockscreen),
            gate.assess(Observation(1L, lockscreenNodes)),
        )

        val passwordNodes = (1..SafetyGate.NODE_LIMIT + 1).map { id ->
            node(id, text = "项目", password = id == 1)
        }
        assertEquals(
            SafetyVerdict.Deny(StopReason.SensitivePassword),
            gate.assess(Observation(1L, passwordNodes)),
        )

        val paymentNodes = (1..SafetyGate.NODE_LIMIT + 1).map { id ->
            node(id, text = if (id == 1) "支付" else "项目")
        }
        assertEquals(
            SafetyVerdict.Deny(StopReason.SensitivePayment),
            gate.assess(Observation(1L, paymentNodes)),
        )
    }

    @Test
    fun stopReasonsEncodeAsStopLinesWithNoExtraFields() {
        val reasons = listOf(
            StopReason.HollowDump,
            StopReason.SensitiveLockscreen,
            StopReason.ScreenUnclear,
            StopReason.SensitivePassword,
            StopReason.SensitivePayment,
            StopReason.NodeLimit,
        )
        val time = OffsetDateTime.parse("2026-12-03T20:00:00+08:00")

        reasons.forEach { reason ->
            val record = LogLine.record(LogEvent.Terminal(task = 0, reason = reason), time)
            assertEquals("stop:${reason.name}", record.result)
            val line = LogLine.encode(record)
            val parsed = JSONObject(line)
            assertEquals("$reason keys", setOf("t", "task", "tool", "result"), parsed.keys().asSequence().toSet())
            assertFalse("$reason arg", parsed.has("arg"))
            assertFalse("$reason ms", parsed.has("ms"))
            assertFalse("$reason failure prefix", line.contains("fail:"))
        }
    }

    @Test
    fun verdictAndLogLineDoNotCarryNodeText() {
        val sentinel = "synthetic-lockscreen-sentinel"
        val observation = Observation(
            9L,
            listOf(
                node(
                    text = sentinel,
                    contentDescription = sentinel,
                    resourceId = "element:lockscreen",
                    packageName = "com.android.systemui",
                ),
            ),
        )

        val verdict = gate.assess(observation)
        assertEquals(SafetyVerdict.Deny(StopReason.SensitiveLockscreen), verdict)
        assertFalse("verdict leaked", verdict.toString().contains(sentinel))

        val reason = (verdict as SafetyVerdict.Deny).reason
        val line = LogLine.encode(
            LogLine.record(LogEvent.Terminal(0, reason), OffsetDateTime.parse("2026-12-03T20:01:00+08:00")),
        )
        assertFalse("log line leaked", line.contains(sentinel))
        assertTrue("log line missing reason", line.contains("stop:SensitiveLockscreen"))
    }

    private fun assertAllowed(vararg nodes: ScreenNode) {
        assertEquals(SafetyVerdict.Allow, gate.assess(Observation(1L, nodes.toList())))
    }

    private fun assertDenied(reason: StopReason, vararg nodes: ScreenNode) {
        assertEquals(SafetyVerdict.Deny(reason), gate.assess(Observation(1L, nodes.toList())))
    }

    private fun node(
        id: Int = 1,
        text: String? = null,
        contentDescription: String? = null,
        resourceId: String? = null,
        packageName: String? = DEFAULT_PACKAGE,
        clickable: Boolean = false,
        password: Boolean = false,
    ): ScreenNode = ScreenNode(
        id = id,
        text = text,
        resourceId = resourceId,
        bounds = Bounds(0, 0, 100, 100),
        clickable = clickable,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = password,
        packageName = packageName,
        contentDescription = contentDescription,
        parentId = null,
    )

    private companion object {
        const val DEFAULT_PACKAGE = "com.android.settings"
    }
}
