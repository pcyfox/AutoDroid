package com.autodroid.assistant.perception

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/**
 * 把 dump XML 解析成节点列表。
 * 用 DOM 而不是 Android 的 XmlPullParser，JVM 和 Android 上跑同一套代码；坏输入返回 null。
 */
object DumpParser {

    private const val HIERARCHY_TAG = "hierarchy"
    private const val NODE_TAG = "node"

    /** `[left,top][right,bottom]` 的整串匹配，允许负坐标。 */
    private val BOUNDS = Regex("""\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")

    /**
     * 根元素必须是 hierarchy。XML 损坏、读文件失败、根元素不对返回 null；
     * 合法的空 hierarchy 返回空列表，随后由 isHollow 判成空壳。
     */
    fun parse(file: File): List<ScreenNode>? {
        val document = try {
            newDocumentBuilder().parse(file)
        } catch (e: Exception) {
            return null
        }
        val root = document.documentElement ?: return null
        if (root.tagName != HIERARCHY_TAG) return null

        val nodes = mutableListOf<ScreenNode>()
        collect(root, null, nodes)
        return nodes
    }

    private fun newDocumentBuilder() =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().apply {
            // 坏 XML 仍然抛异常，只是不让默认处理器往 stderr 打印。
            setErrorHandler(object : DefaultHandler() {
                override fun error(e: SAXParseException) = throw e
                override fun fatalError(e: SAXParseException) = throw e
            })
        }

    /**
     * 前序遍历：先给 node 分配编号再递归子元素，所以编号正好是 1..N 且父节点先于子节点。
     * hierarchy 和其他非 node 元素不算节点，其子元素沿用当前父编号。
     */
    private fun collect(element: Element, parentId: Int?, nodes: MutableList<ScreenNode>) {
        var childParentId = parentId
        if (element.tagName == NODE_TAG) {
            val node = readNode(element, nodes.size + 1, parentId)
            nodes += node
            childParentId = node.id
        }
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                collect(child, childParentId, nodes)
            }
            child = child.nextSibling
        }
    }

    private fun readNode(element: Element, id: Int, parentId: Int?): ScreenNode = ScreenNode(
        id = id,
        text = stringOrNull(element, "text"),
        resourceId = stringOrNull(element, "resource-id"),
        bounds = parseBounds(element.getAttribute("bounds")),
        clickable = boolean(element, "clickable"),
        checkable = boolean(element, "checkable"),
        checked = boolean(element, "checked"),
        editable = editable(element),
        focused = boolean(element, "focused"),
        selected = boolean(element, "selected"),
        enabled = boolean(element, "enabled"),
        password = boolean(element, "password"),
        packageName = stringOrNull(element, "package"),
        contentDescription = stringOrNull(element, "content-desc"),
        parentId = parentId,
    )

    /** 空字符串统一当缺失，text 里的空白保留，不 trim。 */
    private fun stringOrNull(element: Element, name: String): String? {
        val value = element.getAttribute(name)
        return if (value.isEmpty()) null else value
    }

    /** 只认字符串 true（忽略大小写）；缺失、1、yes 和空字符串都是 false。 */
    private fun boolean(element: Element, name: String): Boolean =
        element.getAttribute(name).equals("true", ignoreCase = true)

    /**
     * dump 目前没有 editable 属性：有明确 true / false 时以它为准，
     * 否则按标准输入控件类名推导。WebView 和自定义编辑器不承诺。
     */
    private fun editable(element: Element): Boolean {
        if (element.hasAttribute("editable")) {
            val value = element.getAttribute("editable")
            if (value.equals("true", ignoreCase = true)) return true
            if (value.equals("false", ignoreCase = true)) return false
        }
        val className = element.getAttribute("class")
        return className == "android.widget.EditText" ||
            className == "android.widget.AutoCompleteTextView" ||
            className.endsWith("EditText")
    }

    private fun parseBounds(raw: String): Bounds {
        val match = BOUNDS.matchEntire(raw) ?: return Bounds.EMPTY
        val values = match.groupValues
        val left = values[1].toIntOrNull() ?: return Bounds.EMPTY
        val top = values[2].toIntOrNull() ?: return Bounds.EMPTY
        val right = values[3].toIntOrNull() ?: return Bounds.EMPTY
        val bottom = values[4].toIntOrNull() ?: return Bounds.EMPTY
        if (right < left || bottom < top) return Bounds.EMPTY
        return Bounds(left, top, right, bottom)
    }
}
