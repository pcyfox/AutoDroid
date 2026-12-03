package com.autodroid.assistant.safety

import com.autodroid.assistant.perception.Observation

/** 锁屏树的只读标记。安全闸和去文字共用这一个常量，避免改 id 时两处漂移。 */
internal const val LOCKSCREEN_ID_MARKER = "element:lockscreen"

/** 通知标题和正文的通用 id；只在锁屏观察上删除。 */
internal const val NOTIFICATION_TITLE_ID = "android:id/title"
internal const val NOTIFICATION_TEXT_ID = "android:id/text"

/**
 * 去掉锁屏观察里的通知标题和正文，非锁屏原样返回同一个对象。
 * 保留其余节点、原顺序和原编号：锁屏之后不会再有工具执行，重编号只会让编号和已记下的日志对不上。
 * 删过的观察只用于存储 / 防御，不再用于点击；指向被删节点的 parentId 保留，锁屏路径不使用它。
 */
fun Observation.withoutNotificationText(): Observation {
    // 只在有锁屏标记时删除，普通界面上同名的通用 id 不动。
    if (nodes.none { it.resourceId?.contains(LOCKSCREEN_ID_MARKER) == true }) return this
    return copy(
        nodes = nodes.filterNot { node ->
            node.resourceId == NOTIFICATION_TITLE_ID || node.resourceId == NOTIFICATION_TEXT_ID
        },
    )
}
