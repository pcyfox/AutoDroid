package com.autodroid.assistant.perception

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DumpParserTest {

    @Test
    fun mapsEveryField() {
        val nodes = parse(
            """
            <hierarchy rotation="0">
              <node index="0" text="打开" resource-id="com.example:id/open"
                    class="android.widget.Button" package="com.example" content-desc="打开按钮"
                    checkable="true" checked="true" clickable="true" enabled="false"
                    focused="true" password="true" selected="true" bounds="[10,20][110,220]" />
            </hierarchy>
            """
        )!!

        val node = nodes.single()
        assertEquals(1, node.id)
        assertEquals("打开", node.text)
        assertEquals("com.example:id/open", node.resourceId)
        assertEquals(Bounds(10, 20, 110, 220), node.bounds)
        assertTrue(node.clickable)
        assertTrue(node.checkable)
        assertTrue(node.checked)
        assertFalse(node.editable)
        assertTrue(node.focused)
        assertTrue(node.selected)
        assertFalse(node.enabled)
        assertTrue(node.password)
        assertEquals("com.example", node.packageName)
        assertEquals("打开按钮", node.contentDescription)
        assertNull(node.parentId)
    }

    @Test
    fun missingAndEmptyStringsBecomeNull() {
        val nodes = parse("""<hierarchy><node text="" resource-id="" package="" content-desc="" /></hierarchy>""")!!

        val node = nodes.single()
        assertNull(node.text)
        assertNull(node.resourceId)
        assertNull(node.packageName)
        assertNull(node.contentDescription)
    }

    @Test
    fun booleansOnlyAcceptTrue() {
        val nodes = parse(
            """
            <hierarchy>
              <node clickable="TRUE" checkable="true" checked="1" enabled="yes"
                    focused="" password="false" selected="True" />
            </hierarchy>
            """
        )!!

        val node = nodes.single()
        assertTrue(node.clickable)
        assertTrue(node.checkable)
        assertFalse(node.checked)
        assertFalse(node.enabled)
        assertFalse(node.focused)
        assertFalse(node.password)
        assertTrue(node.selected)
    }

    @Test
    fun boundsVariants() {
        val nodes = parse(
            """
            <hierarchy>
              <node bounds="[0,0][1080,2400]" />
              <node bounds="[-10,-20][30,40]" />
              <node bounds="[10,10][5,20]" />
              <node bounds="[10,20][110,10]" />
              <node bounds="[0,0]" />
              <node bounds="0 0 100 100" />
              <node bounds="" />
              <node bounds="[a,b][c,d]" />
            </hierarchy>
            """
        )!!

        assertEquals(Bounds(0, 0, 1080, 2400), nodes[0].bounds)
        assertEquals(Bounds(-10, -20, 30, 40), nodes[1].bounds)
        assertEquals(Bounds.EMPTY, nodes[2].bounds)
        assertEquals(Bounds.EMPTY, nodes[3].bounds)
        assertEquals(Bounds.EMPTY, nodes[4].bounds)
        assertEquals(Bounds.EMPTY, nodes[5].bounds)
        assertEquals(Bounds.EMPTY, nodes[6].bounds)
        assertEquals(Bounds.EMPTY, nodes[7].bounds)
        assertEquals(8, nodes.size)
    }

    @Test
    fun boundsDerivedValues() {
        val bounds = Bounds(10, 20, 110, 220)

        assertEquals(100, bounds.width)
        assertEquals(200, bounds.height)
        assertEquals(60, bounds.centerX)
        assertEquals(120, bounds.centerY)
        assertFalse(bounds.isEmpty)
        assertTrue(Bounds.EMPTY.isEmpty)
        assertTrue(Bounds(10, 20, 10, 30).isEmpty)
    }

    @Test
    fun nestedNodesGetPreorderIdsAndParents() {
        val nodes = parse(
            """
            <hierarchy>
              <node text="t1">
                <node text="a">
                  <node text="a1" />
                  <node text="a2" />
                </node>
                <node text="b" />
              </node>
              <node text="t2" />
            </hierarchy>
            """
        )!!

        assertEquals(listOf(1, 2, 3, 4, 5, 6), nodes.map { it.id })
        assertEquals(listOf(null, 1, 2, 2, 1, null), nodes.map { it.parentId })
        nodes.forEach { node ->
            node.parentId?.let { assertTrue(it < node.id) }
        }
    }

    @Test
    fun multipleTopLevelNodesHaveNullParent() {
        val nodes = parse("""<hierarchy><node text="a" /><node text="b" /></hierarchy>""")!!

        assertEquals(2, nodes.size)
        assertNull(nodes[0].parentId)
        assertNull(nodes[1].parentId)
    }

    @Test
    fun duplicateAndZeroIndexDoNotAffectIds() {
        val nodes = parse(
            """
            <hierarchy>
              <node index="0" text="a" />
              <node index="0" text="b" />
              <node text="c" />
            </hierarchy>
            """
        )!!

        assertEquals(listOf(1, 2, 3), nodes.map { it.id })
        assertEquals(listOf("a", "b", "c"), nodes.map { it.text })
    }

    @Test
    fun editableFollowsStandardClassNames() {
        val nodes = parse(
            """
            <hierarchy>
              <node class="android.widget.EditText" />
              <node class="android.widget.AutoCompleteTextView" />
              <node class="com.example.CustomEditText" />
              <node class="android.widget.Button" />
              <node />
            </hierarchy>
            """
        )!!

        assertEquals(listOf(true, true, true, false, false), nodes.map { it.editable })
    }

    @Test
    fun explicitEditableAttributeWins() {
        val nodes = parse(
            """
            <hierarchy>
              <node class="android.widget.EditText" editable="false" />
              <node class="android.widget.Button" editable="true" />
              <node class="android.widget.EditText" editable="maybe" />
            </hierarchy>
            """
        )!!

        assertEquals(listOf(false, true, true), nodes.map { it.editable })
    }

    @Test
    fun chineseAndEntitiesArePreserved() {
        val nodes = parse(
            """
            <hierarchy>
              <node text="中文 &amp; &lt;标签&gt; &quot;引号&quot;" content-desc="帮助 &amp; 说明" />
            </hierarchy>
            """
        )!!

        val node = nodes.single()
        assertEquals("中文 & <标签> \"引号\"", node.text)
        assertEquals("帮助 & 说明", node.contentDescription)
    }

    @Test
    fun malformedXmlReturnsNull() {
        assertNull(parse("""<hierarchy><node text="x"></hierarchy>"""))
        assertNull(parse("""<hierarchy><node text="x" """"))
    }

    @Test
    fun emptyHierarchyReturnsEmptyList() {
        val nodes = parse("""<hierarchy rotation="0" />""")

        assertNotNull(nodes)
        assertTrue(nodes!!.isEmpty())
    }

    @Test
    fun wrongRootElementReturnsNull() {
        assertNull(parse("""<root><node text="x" /></root>"""))
    }

    @Test
    fun missingFileReturnsNull() {
        val file = File.createTempFile("absent", ".xml")
        assertTrue(file.delete())

        assertNull(DumpParser.parse(file))
    }

    private fun parse(xml: String): List<ScreenNode>? {
        val file = File.createTempFile("ui-dump-test", ".xml")
        return try {
            file.writeText(xml.trimIndent(), Charsets.UTF_8)
            DumpParser.parse(file)
        } finally {
            file.delete()
        }
    }
}
