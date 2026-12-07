package com.anbsolutions.mobileqa

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.anbsolutions.mobileqa.core.Mode

/** The owner's control panel: setup, the per-app permissions, and the activity log. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var statusText: TextView
    private lateinit var connectSwitch: Switch
    private lateinit var appsContainer: LinearLayout
    private lateinit var logText: TextView
    private var apps: List<AppInfo> = emptyList()
    private var filter = ""
    private val handler = Handler(Looper.getMainLooper())
    private val connectListener = android.widget.CompoundButton.OnCheckedChangeListener { _, checked ->
        prefs.connectEnabled = checked
        prefs.log(if (checked) "Owner turned the relay connection on" else "Owner turned the relay connection off")
    }
    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            refreshLog()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        apps = AppCatalog.launchable(this)
        renderApps()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    // ---- UI ----

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 15f, bold: Boolean = false): TextView = TextView(this).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun heading(s: String): TextView = text(s, 18f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }

    private fun button(s: String, onClick: () -> Unit): Button = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun buildUi(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        column.addView(text("Mobile QA Agent", 24f, bold = true))
        column.addView(
            text(
                "Lets AI agents you connect use only the apps you allow on this phone. Every app is off until you " +
                    "turn it on, and the notification's Stop button cuts access instantly.",
            ),
        )
        statusText = text("", 15f).apply { setPadding(0, dp(12), 0, dp(12)) }
        column.addView(statusText)

        column.addView(heading("1. Accessibility access"))
        column.addView(
            text(
                "Turn on Mobile QA Agent in Accessibility settings. If Android says the setting is restricted, open " +
                    "Settings › Apps › Mobile QA Agent › ⋮ menu › Allow restricted settings, then try again.",
                13f,
            ),
        )
        column.addView(button("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })

        column.addView(heading("2. Relay"))
        val urlField = EditText(this).apply {
            hint = "https://your-relay.example.com"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.relayUrl)
        }
        val tokenField = EditText(this).apply {
            hint = "Device token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.deviceToken)
        }
        column.addView(urlField)
        column.addView(tokenField)
        column.addView(
            button("Save relay settings") {
                val url = urlField.text.toString().trim()
                if (RelayClient.phoneUrl(url) == null) {
                    toast("The relay URL must start with https://")
                    return@button
                }
                prefs.relayUrl = url
                prefs.deviceToken = tokenField.text.toString()
                toast("Saved")
            },
        )

        connectSwitch = Switch(this).apply {
            text = "3. Connect to relay"
            textSize = 17f
            setPadding(0, dp(16), 0, dp(8))
            isChecked = prefs.connectEnabled
            setOnCheckedChangeListener(connectListener)
        }
        column.addView(connectSwitch)

        column.addView(heading("App permissions"))
        column.addView(
            text(
                "Off: invisible to agents. View only: read and scroll. Navigate: also tap. Full: also type. " +
                    "Allowed apps are listed first.",
                13f,
            ),
        )
        column.addView(
            EditText(this).apply {
                hint = "Search apps"
                inputType = InputType.TYPE_CLASS_TEXT
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        filter = s?.toString()?.trim()?.lowercase() ?: ""
                        renderApps()
                    }
                })
            },
        )
        appsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(appsContainer)

        column.addView(heading("Activity log"))
        column.addView(
            button("Clear log") {
                prefs.clearLog()
                refreshLog()
            },
        )
        logText = text("", 12f).apply { typeface = Typeface.MONOSPACE }
        column.addView(logText)

        return ScrollView(this).apply {
            addView(column, MATCH_PARENT, WRAP_CONTENT)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    private fun renderApps() {
        appsContainer.removeAllViews()
        val policy = prefs.policy
        val shown = apps
            .filter { filter.isEmpty() || it.label.lowercase().contains(filter) || it.pkg.contains(filter) }
            .sortedWith(compareBy<AppInfo> { policy.modeFor(it.pkg) == Mode.OFF }.thenBy { it.label.lowercase() })
        for (app in shown) appsContainer.addView(appRow(app, policy.modeFor(app.pkg)))
    }

    private fun appRow(app: AppInfo, mode: Mode): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(app.label, 15f, bold = mode != Mode.OFF).apply { setPadding(0, 0, 0, 0) })
        names.addView(text(app.pkg, 11f).apply { setPadding(0, 0, 0, 0); alpha = 0.6f })
        row.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Mode.entries.map { it.label })
        spinner.setSelection(mode.ordinal, false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = Mode.entries[position]
                if (chosen == prefs.policy.modeFor(app.pkg)) return
                prefs.setMode(app.pkg, chosen)
                prefs.log("Owner set ${app.label} to ${chosen.label}")
                renderApps()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        row.addView(spinner, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return row
    }

    private fun refreshStatus() {
        val a11y = AgentAccessibilityService.instance != null
        val notificationsOn = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        val relay = when {
            !prefs.connectEnabled -> "Off"
            !a11y -> "Waiting for accessibility access"
            else -> when (AgentAccessibilityService.relayState) {
                RelayClient.State.CONNECTED -> "Connected"
                RelayClient.State.CONNECTING -> "Connecting…"
                RelayClient.State.DISCONNECTED -> "Not connected, retrying (check URL and token)"
                RelayClient.State.STOPPED -> "Off"
            }
        }
        val allowed = prefs.policy.allowedPackages.size
        statusText.text = buildString {
            append("Accessibility access: ").append(if (a11y) "On" else "Off").append('\n')
            append("Relay: ").append(relay).append('\n')
            append("Allowed apps: ").append(allowed).append('\n')
            append("Notifications: ").append(
                if (notificationsOn) "On" else "Off. Agent access is paused until you turn them on",
            )
        }
        if (connectSwitch.isChecked != prefs.connectEnabled) {
            // The Stop button changed it from the notification; update the switch without logging again.
            connectSwitch.setOnCheckedChangeListener(null)
            connectSwitch.isChecked = prefs.connectEnabled
            connectSwitch.setOnCheckedChangeListener(connectListener)
        }
    }

    private fun refreshLog() {
        val entries = prefs.logEntries()
        logText.text = if (entries.isEmpty()) "Nothing yet." else entries.take(100).joinToString("\n")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
