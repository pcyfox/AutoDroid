package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.ScreenNode

/** 一次映射的结果：命中候选列表里的下标，或没有命中 / 命中不唯一。 */
sealed interface TextTargetResolution {
    data class Found(val index: Int) : TextTargetResolution

    data object NotFound : TextTargetResolution

    data object Ambiguous : TextTargetResolution
}

/**
 * 按 resource-id、bounds、text 从活动窗口的节点里找回观察里的那个可编辑节点。
 *
 * 三项都要求逐字、逐像素相等：dump 和无障碍树读的是同一套 `AccessibilityNodeInfo` 数据，
 * 同一节点在没有布局变化时应当完全一致，不一致就说明界面已经变了，写入不安全。
 * 观察没有 resource-id 时只靠 bounds + text，不按 id 再筛。
 * 结果不唯一时返回 [TextTargetResolution.Ambiguous]，不按焦点或遍历顺序挑，避免写到另一个框。
 */
fun resolveTextTarget(
    observed: ScreenNode,
    candidates: List<TextInputNode>,
): TextTargetResolution {
    // 空串和 null 一样视为没有 resource-id。
    val resourceId = observed.resourceId?.takeIf { it.isNotEmpty() }
    // null 和空串是同一个空文本。
    val observedText = observed.text.orEmpty()
    val matches = candidates.withIndex().filter { (_, candidate) ->
        candidate.editable &&
            (resourceId == null || candidate.resourceId == resourceId) &&
            candidate.bounds == observed.bounds &&
            candidate.text.orEmpty() == observedText
    }
    return when (matches.size) {
        1 -> TextTargetResolution.Found(matches.single().index)
        0 -> TextTargetResolution.NotFound
        else -> TextTargetResolution.Ambiguous
    }
}
