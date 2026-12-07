package com.anbsolutions.mobileqa

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.anbsolutions.mobileqa.core.CoordinateSpace
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The phone side of the agent. Android binds this service once the owner turns on accessibility
 * access; it then keeps the relay connection and runs agent calls through [CommandExecutor].
 */
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set

        @Volatile
        var relayState: RelayClient.State = RelayClient.State.STOPPED
            private set
    }

    private lateinit var prefs: Prefs
    private lateinit var worker: HandlerThread
    private lateinit var workerHandler: Handler
    private lateinit var executor: CommandExecutor
    private val main = Handler(Looper.getMainLooper())
    private var relay: RelayClient? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_CONNECT, Prefs.KEY_RELAY_URL, Prefs.KEY_DEVICE_TOKEN -> main.post { syncConnection() }
            Prefs.KEY_POLICY -> updateNotification(null)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        worker = HandlerThread("agent-commands").also { it.start() }
        workerHandler = Handler(worker.looper)
        executor = CommandExecutor(this, prefs)
        Notifier.ensureChannel(this)
        prefs.raw.registerOnSharedPreferenceChangeListener(prefListener)
        instance = this
        prefs.log("Accessibility access turned on")
        syncConnection()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Nothing to do: every agent call reads the current screen itself.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        if (instance == null) return
        instance = null
        prefs.raw.unregisterOnSharedPreferenceChangeListener(prefListener)
        relay?.stop()
        relay = null
        relayState = RelayClient.State.STOPPED
        Notifier.cancel(this)
        worker.quitSafely()
        prefs.log("Accessibility access turned off")
    }

    /** Starts, restarts or stops the relay connection to match the owner's settings. Main thread only. */
    private fun syncConnection() {
        relay?.stop()
        relay = null
        val want = prefs.connectEnabled && prefs.relayUrl.isNotBlank() && prefs.deviceToken.isNotBlank()
        if (!want) {
            relayState = RelayClient.State.STOPPED
            Notifier.cancel(this)
            return
        }
        val hello = JSONObject()
            .put("type", "hello")
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("appVersion", appVersion())
        var client: RelayClient? = null
        client = RelayClient(
            relayUrl = prefs.relayUrl,
            deviceToken = prefs.deviceToken,
            hello = hello,
            onCall = { call ->
                workerHandler.post {
                    val result = executor.execute(call)
                    client?.send(result)
                }
            },
            onState = { state ->
                relayState = state
                if (state != RelayClient.State.STOPPED) updateNotification(null)
            },
        )
        relay = client
        client?.start()
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    /** Shows who is doing what, with a Stop button, whenever the relay connection is on. */
    fun updateNotification(activity: String?) {
        if (relay == null) return // nothing shows once the owner has stopped the connection
        val apps = prefs.policy.allowedPackages.size
        val state = when (relayState) {
            RelayClient.State.CONNECTED -> "Connected"
            RelayClient.State.CONNECTING -> "Connecting…"
            else -> "Reconnecting…"
        }
        Notifier.show(this, "Agent access on · $apps app${if (apps == 1) "" else "s"} allowed", activity ?: state)
    }

    // ---- Device helpers used by CommandExecutor (called on the worker thread). ----

    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString()

    fun coordinateSpace(): CoordinateSpace {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        val portrait = size.y >= size.x
        val top = systemDimen("status_bar_height")
        val bottom = if (portrait) systemDimen("navigation_bar_height") else 0
        return CoordinateSpace(size.x, size.y, top, bottom)
    }

    private fun systemDimen(name: String): Int {
        val res = Resources.getSystem()
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    /** Runs a one-stroke gesture and waits for it to finish. */
    fun gesture(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val dispatched = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            null,
        )
        if (!dispatched) return false
        latch.await(durationMs + 3_000, TimeUnit.MILLISECONDS)
        return ok
    }

    /** Takes a full-screen screenshot. Android limits this to about one per second. */
    fun captureScreen(): Result<Bitmap> {
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var error: Int? = null
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                    } finally {
                        screenshot.hardwareBuffer.close()
                    }
                    latch.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    error = errorCode
                    latch.countDown()
                }
            },
        )
        if (!latch.await(5, TimeUnit.SECONDS)) return Result.failure(IllegalStateException("Screenshot timed out."))
        val bmp = bitmap
        if (bmp != null) return Result.success(bmp)
        val reason = when (error) {
            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Screenshots are limited to about one per second. Wait and retry."
            ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "This screen is marked secure by the app, so it cannot be captured."
            else -> "Screenshot failed (code $error)."
        }
        return Result.failure(IllegalStateException(reason))
    }

    fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(intent)
    }
}
