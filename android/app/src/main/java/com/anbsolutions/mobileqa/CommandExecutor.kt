package com.anbsolutions.mobileqa

import android.app.KeyguardManager
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.os.PowerManager
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.anbsolutions.mobileqa.core.Action
import com.anbsolutions.mobileqa.core.CoordinateSpace
import com.anbsolutions.mobileqa.core.Decision
import com.anbsolutions.mobileqa.core.Mode
import com.anbsolutions.mobileqa.core.Policy
import com.anbsolutions.mobileqa.core.ScopeGate
import com.anbsolutions.mobileqa.core.ScreenPoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Runs agent calls one at a time on the worker thread.
 * Every call goes through [ScopeGate] against the app actually in front before anything is read or touched,
 * and every action is followed by a check that the agent is still inside its allowed apps.
 */
class CommandExecutor(
    private val service: AgentAccessibilityService,
    private val prefs: Prefs,
) {
    private class Refused(message: String) : Exception(message)

    /** The last allowed app that was in front; used to return there if an action leaves the allowed apps. */
    @Volatile
    private var lastAllowed: String? = null

    /** Elements from the latest read_screen; ids refer to these. */
    private var snapshot: ScreenSnapshot? = null

    fun execute(call: JSONObject): JSONObject {
        val id = call.optString("id")
        val tool = call.optString("tool")
        val args = call.optJSONObject("args") ?: JSONObject()
        val caller = call.optString("caller", "agent").take(40)

        val reply = JSONObject().put("type", "result").put("id", id)
        val summary = "$caller  ${describe(tool, args)}"
        try {
            val result = run(tool, args)
            reply.put("ok", true).put("result", result)
            prefs.log("$summary → ok")
            val where = service.foregroundPackage()?.let { AppCatalog.label(service, it) }
            service.updateNotification("$caller: $tool${if (where != null) " in $where" else ""}")
        } catch (e: Refused) {
            reply.put("ok", false).put("error", e.message)
            prefs.log("$summary → refused: ${e.message}")
        } catch (e: Exception) {
            reply.put("ok", false).put("error", "Error on the phone: ${e.message ?: e.javaClass.simpleName}")
            prefs.log("$summary → error: ${e.message ?: e.javaClass.simpleName}")
        }
        return reply
    }

    /** A log line that never contains what the agent typed. */
    private fun describe(tool: String, args: JSONObject): String = when (tool) {
        "open_app" -> "open_app ${args.optString("package")}"
        "tap" -> if (args.has("element")) "tap element ${args.optInt("element")}" else "tap at ${args.optInt("x")},${args.optInt("y")}"
        "type_text" -> "type_text element ${args.optInt("element")} (${args.optString("text").length} chars)"
        "scroll" -> "scroll ${args.optString("direction")}"
        else -> tool
    }

    private fun run(tool: String, args: JSONObject): JSONObject {
        val action = Action.fromTool(tool) ?: throw Refused("Unknown tool '$tool'.")
        if (!prefs.connectEnabled) throw Refused("The phone's owner has stopped agent access.")
        val notifications = service.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) {
            throw Refused(
                "Agent access is paused: notifications for Mobile QA Agent are off on the phone, so its owner " +
                    "could not see agent activity. Ask the owner to turn them on.",
            )
        }

        // Agents never unlock the phone or act behind the lock screen; say so plainly instead of
        // a generic refusal, so the agent can ask the owner.
        if (action != Action.LIST_APPS) {
            val power = service.getSystemService(PowerManager::class.java)
            val keyguard = service.getSystemService(KeyguardManager::class.java)
            if (!power.isInteractive) {
                throw Refused("The phone's screen is off. Ask the owner to turn it on and unlock it, then retry.")
            }
            if (keyguard.isKeyguardLocked) {
                throw Refused("The phone is locked. Agents cannot unlock it; ask the owner to unlock it, then retry.")
            }
        }

        val policy = prefs.policy
        val gate = ScopeGate(policy)
        val foreground = service.foregroundPackage()
        val target = args.optString("package").ifEmpty { null }
        when (val decision = gate.decide(action, foreground, target, lastAllowed)) {
            is Decision.Deny -> throw Refused(decision.reason)
            Decision.Allow -> Unit
        }
        if (foreground != null && policy.modeFor(foreground) != Mode.OFF) lastAllowed = foreground

        return when (action) {
            Action.LIST_APPS -> listApps(policy)
            Action.OPEN_APP -> openApp(target!!, policy)
            Action.READ_SCREEN -> readScreen()
            Action.SCREENSHOT -> screenshot(foreground!!)
            Action.TAP -> afterAction(gate, tap(args, foreground!!))
            Action.TYPE_TEXT -> afterAction(gate, typeText(args, foreground!!))
            Action.SCROLL -> afterAction(gate, scroll(args, foreground!!))
            Action.BACK -> afterAction(gate, back())
        }
    }

    // ---- Tools ----

    private fun listApps(policy: Policy): JSONObject {
        val apps = JSONArray()
        for (pkg in policy.allowedPackages) {
            val label = AppCatalog.label(service, pkg) ?: continue // not installed
            apps.put(JSONObject().put("package", pkg).put("label", label).put("mode", policy.modeFor(pkg).key))
        }
        return JSONObject().put("apps", apps)
    }

    private fun openApp(pkg: String, policy: Policy): JSONObject {
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw Refused("That app is allowed but is not installed or cannot be opened.")
        snapshot = null
        service.launch(intent)
        var inFront = false
        for (i in 0 until 20) {
            Thread.sleep(200)
            if (service.foregroundPackage() == pkg) {
                inFront = true
                break
            }
        }
        lastAllowed = pkg
        return JSONObject()
            .put("opened", pkg)
            .put("label", AppCatalog.label(service, pkg) ?: pkg)
            .put("mode", policy.modeFor(pkg).key)
            .put("in_front", inFront)
    }

    private fun readScreen(): JSONObject {
        val root = service.rootInActiveWindow ?: throw Refused("The screen cannot be read right now. Try again.")
        val pkg = root.packageName?.toString()
        // Re-check against the window actually read, in case the app changed since the gate ran.
        if (!ScopeGate(prefs.policy).inScope(pkg)) throw Refused("The app in front changed. Try again.")
        val snap = ScreenReader.read(root, service.coordinateSpace(), pkg?.let { AppCatalog.label(service, it) })
        snapshot = snap
        return snap.json
    }

    private fun screenshot(foreground: String): JSONObject {
        val space = service.coordinateSpace()
        val full = service.captureScreen().getOrElse { throw Refused(it.message ?: "Screenshot failed.") }
        // Never return an image if the app in front changed while it was taken.
        if (service.foregroundPackage() != foreground) {
            full.recycle()
            throw Refused("The app in front changed during the screenshot. Try again.")
        }
        val image = cropAndScale(full, space)
        val jpeg = ByteArrayOutputStream().use { out ->
            image.compress(Bitmap.CompressFormat.JPEG, 70, out)
            out.toByteArray()
        }
        val result = JSONObject()
            .put("image_base64", Base64.encodeToString(jpeg, Base64.NO_WRAP))
            .put("mime", "image/jpeg")
            .put("width", image.width)
            .put("height", image.height)
            .put("app", AppCatalog.label(service, foreground) ?: foreground)
        if (image !== full) image.recycle()
        full.recycle()
        return result
    }

    /** Cuts off the status and navigation bars and scales to the agent coordinate space. */
    private fun cropAndScale(full: Bitmap, space: CoordinateSpace): Bitmap {
        val s = if (full.width == space.screenWidth && full.height == space.screenHeight) {
            space
        } else {
            CoordinateSpace(full.width, full.height, space.cropTop, space.cropBottom)
        }
        val cropped = Bitmap.createBitmap(full, 0, s.cropTop, full.width, s.visibleHeight)
        if (s.scale == 1.0) return cropped
        val scaled = Bitmap.createScaledBitmap(cropped, s.agentWidth, s.agentHeight, true)
        if (cropped !== full && cropped !== scaled) cropped.recycle()
        return scaled
    }

    private fun tap(args: JSONObject, foreground: String): JSONObject {
        if (args.has("element") && !args.isNull("element")) {
            val el = element(args.getInt("element"), foreground)
            var target: AccessibilityNodeInfo? = el.node
            while (target != null && !target.isClickable) target = target.parent
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return JSONObject().put("tapped", el.id).put("method", "click")
            }
            val space = service.coordinateSpace()
            val p = ScreenPoint(el.bounds.centerX(), el.bounds.centerY())
            if (!space.isInAppArea(p)) throw Refused("That element is not inside the app area.")
            if (!tapAt(p.x, p.y)) throw Refused("The tap could not be performed.")
            return JSONObject().put("tapped", el.id).put("method", "gesture")
        }
        if (!args.has("x") || !args.has("y")) throw Refused("Give an element id, or both x and y.")
        val space = service.coordinateSpace()
        val p = space.toScreen(args.getInt("x"), args.getInt("y"))
            ?: throw Refused("x,y is outside the app area (0..${space.agentWidth - 1}, 0..${space.agentHeight - 1}).")
        if (!tapAt(p.x, p.y)) throw Refused("The tap could not be performed.")
        return JSONObject().put("tapped_at", JSONArray().put(args.getInt("x")).put(args.getInt("y")))
    }

    private fun tapAt(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return service.gesture(path, 60)
    }

    private fun typeText(args: JSONObject, foreground: String): JSONObject {
        val el = element(args.getInt("element"), foreground)
        val node = el.node
        if (!node.isEditable) throw Refused("Element ${el.id} is not a text field.")
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val text = args.optString("text")
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)) {
            throw Refused("The app did not accept text in element ${el.id}.")
        }
        val result = JSONObject().put("typed_chars", text.length)
        if (args.optBoolean("submit", false)) {
            result.put("submitted", node.performAction(AccessibilityAction.ACTION_IME_ENTER.id))
        }
        return result
    }

    private fun scroll(args: JSONObject, foreground: String): JSONObject {
        val direction = args.optString("direction")
        if (direction !in setOf("up", "down", "left", "right")) throw Refused("direction must be up, down, left or right.")

        if (args.has("element") && !args.isNull("element")) {
            val node = element(args.getInt("element"), foreground).node
            val directional = when (direction) {
                "up" -> AccessibilityAction.ACTION_SCROLL_UP
                "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
                "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
                else -> AccessibilityAction.ACTION_SCROLL_RIGHT
            }
            val fallback = if (direction == "down" || direction == "right") {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            if (node.performAction(directional.id) || node.performAction(fallback)) {
                return JSONObject().put("scrolled", direction).put("method", "element")
            }
        }

        // Swipe in the middle of the app area, away from the screen edges that trigger system gestures.
        val s = service.coordinateSpace()
        val top = s.cropTop
        val h = s.visibleHeight
        val w = s.screenWidth
        val path = Path()
        when (direction) {
            // "down" means: show what is further down, so the finger moves up.
            "down" -> { path.moveTo(w * 0.5f, top + h * 0.7f); path.lineTo(w * 0.5f, top + h * 0.3f) }
            "up" -> { path.moveTo(w * 0.5f, top + h * 0.3f); path.lineTo(w * 0.5f, top + h * 0.7f) }
            "right" -> { path.moveTo(w * 0.8f, top + h * 0.5f); path.lineTo(w * 0.2f, top + h * 0.5f) }
            else -> { path.moveTo(w * 0.2f, top + h * 0.5f); path.lineTo(w * 0.8f, top + h * 0.5f) }
        }
        if (!service.gesture(path, 350)) throw Refused("The scroll could not be performed.")
        return JSONObject().put("scrolled", direction).put("method", "swipe")
    }

    private fun back(): JSONObject {
        if (!service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) {
            throw Refused("Back could not be performed.")
        }
        return JSONObject().put("pressed", "back")
    }

    // ---- Helpers ----

    /** Looks up an element from the latest read_screen, refusing stale or out-of-app elements. */
    private fun element(id: Int, foreground: String): Element {
        val snap = snapshot ?: throw Refused("Call read_screen first; element ids come from it.")
        val el = snap.elements.getOrNull(id) ?: throw Refused("No element $id on the last read_screen.")
        if (el.packageName != foreground || !el.node.refresh()) {
            throw Refused("The screen changed since read_screen. Call read_screen again.")
        }
        el.node.packageName?.toString()?.let {
            if (it != foreground) throw Refused("The screen changed since read_screen. Call read_screen again.")
        }
        return el
    }

    /**
     * After any action, make sure the agent is still in an allowed app. If it is not (a link opened a
     * browser, back left the app), return to the last allowed app without revealing what was opened.
     */
    private fun afterAction(gate: ScopeGate, result: JSONObject): JSONObject {
        Thread.sleep(700)
        var now = service.foregroundPackage()
        if (!gate.inScope(now)) {
            Thread.sleep(500) // allow transitions to settle
            now = service.foregroundPackage()
        }
        if (gate.inScope(now)) return result

        snapshot = null
        val home = lastAllowed
        val intent = home?.let { service.packageManager.getLaunchIntentForPackage(it) }
        if (intent != null) {
            service.launch(intent)
            Thread.sleep(800)
            result.put("left_scope", true)
                .put("note", "That action left your allowed apps, so the phone returned to $home.")
        } else {
            result.put("left_scope", true)
                .put("note", "That action left your allowed apps. Call open_app to continue.")
        }
        prefs.log("Agent left the allowed apps; returned to ${home ?: "nothing"}")
        return result
    }
}
