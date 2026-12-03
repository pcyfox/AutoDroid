package com.autodroid.assistant.exec

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.autodroid.assistant.perception.Bounds

/** 执行器读活动窗口的最小接口。只在主线程使用，节点不跨调用保存。 */
interface TextInputSession {
    /** 服务当前是否已被系统绑定。 */
    fun isConnected(): Boolean

    /** 当前活动窗口的根节点。取不到时返回 null。 */
    fun root(): TextInputNode?
}

/**
 * 映射用的节点视图。`text` 必须是 getter：ACTION_SET_TEXT 之后要读刷新后的文本，
 * 构造时缓存会让读回永远停在旧值。
 */
interface TextInputNode {
    val resourceId: String?
    val bounds: Bounds
    val text: String?
    val editable: Boolean
    val children: List<TextInputNode>

    /** 只做 ACTION_SET_TEXT，返回动作是否被接受。 */
    fun setText(text: String): Boolean

    /** 动作后刷新底层节点；返回 false 表示节点已不在树里。 */
    fun refresh(): Boolean
}

/** 把 PR8 的写入接口包成执行器能遍历的节点树。 */
class AccessibilityTextInputSession(
    private val input: AccessibilityTextInput,
) : TextInputSession {

    override fun isConnected(): Boolean = input.isConnected()

    override fun root(): TextInputNode? =
        input.rootInActiveWindow()?.let { AccessibilityTextInputNode(input, it) }
}

/** 节点不缓存、不回收；一次调用结束后整个包装随之丢弃。 */
private class AccessibilityTextInputNode(
    private val input: AccessibilityTextInput,
    private val node: AccessibilityNodeInfo,
) : TextInputNode {

    override val resourceId: String? get() = node.viewIdResourceName

    override val bounds: Bounds
        get() {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            return Bounds(rect.left, rect.top, rect.right, rect.bottom)
        }

    override val text: String? get() = node.text?.toString()

    override val editable: Boolean get() = node.isEditable

    /** getChild 可能返回 null，直接跳过；childCount 与树不同步时按同一规则处理。 */
    override val children: List<TextInputNode>
        get() = (0 until node.childCount).mapNotNull { index ->
            node.getChild(index)?.let { AccessibilityTextInputNode(input, it) }
        }

    override fun setText(text: String): Boolean = input.setText(node, text)

    override fun refresh(): Boolean = node.refresh()
}
