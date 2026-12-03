package com.autodroid.assistant.perception

/**
 * 一次观察的结构指纹。只拼结构字段，不含 text 和 contentDescription，
 * 所以桌面时钟、计时器、电量百分比不会让没变化的界面看起来变了。
 * 节点顺序和编号参与拼接，同一个界面重编号也会被认为变化。
 */
fun Observation.structureFingerprint(): String = nodes.joinToString("\n") { node ->
    val bounds = node.bounds
    "${node.packageName.orEmpty()}|${node.resourceId.orEmpty()}|" +
        "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}|" +
        "${node.clickable}|${node.checked}|${node.selected}|${node.enabled}"
}
