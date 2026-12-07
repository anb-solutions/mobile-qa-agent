package com.anbsolutions.mobileqa

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.anbsolutions.mobileqa.core.CoordinateSpace
import org.json.JSONArray
import org.json.JSONObject

/** One element an agent can see and refer to by [id]. */
class Element(
    val id: Int,
    val node: AccessibilityNodeInfo,
    val bounds: Rect,
    val packageName: String,
)

/** The result of one read_screen: the elements, valid until the next read. */
class ScreenSnapshot(
    val packageName: String,
    val elements: List<Element>,
    val json: JSONObject,
)

/**
 * Reads the accessibility tree of the app in front and turns it into a compact element list.
 * Password fields are always redacted.
 */
object ScreenReader {
    private const val MAX_ELEMENTS = 400
    private const val MAX_TEXT = 500

    fun read(root: AccessibilityNodeInfo, space: CoordinateSpace, appLabel: String?): ScreenSnapshot {
        val pkg = root.packageName?.toString() ?: ""
        val elements = mutableListOf<Element>()
        val out = JSONArray()
        var truncated = false

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60) return
            if (elements.size >= MAX_ELEMENTS) {
                truncated = true
                return
            }
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val interesting = text.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable ||
                node.isScrollable || node.isCheckable

            if (interesting) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (!bounds.isEmpty) {
                    val id = elements.size
                    elements += Element(id, node, bounds, pkg)
                    out.put(describe(id, node, bounds, text, desc, space))
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }
        visit(root, 0)

        val json = JSONObject()
            .put("app", pkg)
            .put("app_label", appLabel ?: pkg)
            .put("screen", JSONObject().put("width", space.agentWidth).put("height", space.agentHeight))
            .put("elements", out)
        if (truncated) json.put("truncated", true)
        return ScreenSnapshot(pkg, elements, json)
    }

    private fun describe(
        id: Int,
        node: AccessibilityNodeInfo,
        b: Rect,
        text: String,
        desc: String,
        space: CoordinateSpace,
    ): JSONObject {
        val o = JSONObject().put("id", id)
        o.put("type", node.className?.toString()?.substringAfterLast('.') ?: "View")
        if (node.isPassword) {
            if (text.isNotEmpty()) o.put("text", "[redacted password]")
        } else if (text.isNotEmpty()) {
            o.put("text", text.take(MAX_TEXT))
        }
        if (desc.isNotEmpty()) o.put("desc", desc.take(MAX_TEXT))
        if (node.isEditable) {
            node.hintText?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("hint", it.take(MAX_TEXT)) }
        }
        node.viewIdResourceName?.substringAfter(":id/")?.let { o.put("view_id", it) }
        o.put(
            "bounds",
            JSONArray()
                .put(space.toAgentX(b.left)).put(space.toAgentY(b.top))
                .put(space.toAgentX(b.right)).put(space.toAgentY(b.bottom)),
        )
        if (node.isClickable) o.put("clickable", true)
        if (node.isEditable) o.put("editable", true)
        if (node.isScrollable) o.put("scrollable", true)
        if (node.isCheckable) o.put("checked", node.isChecked)
        if (node.isSelected) o.put("selected", true)
        if (!node.isEnabled) o.put("enabled", false)
        return o
    }
}
