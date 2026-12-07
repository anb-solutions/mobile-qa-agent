package com.anbsolutions.mobileqa

import android.content.Context
import android.content.SharedPreferences
import com.anbsolutions.mobileqa.core.Mode
import com.anbsolutions.mobileqa.core.Policy
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings, grants and the activity log, stored privately on the phone. */
class Prefs(context: Context) {
    val raw: SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var relayUrl: String
        get() = raw.getString(KEY_RELAY_URL, "") ?: ""
        set(v) = raw.edit().putString(KEY_RELAY_URL, v.trim()).apply()

    var deviceToken: String
        get() = raw.getString(KEY_DEVICE_TOKEN, "") ?: ""
        set(v) = raw.edit().putString(KEY_DEVICE_TOKEN, v.trim()).apply()

    /** The owner's switch for the relay connection. Off by default; the Stop button turns it off. */
    var connectEnabled: Boolean
        get() = raw.getBoolean(KEY_CONNECT, false)
        set(v) = raw.edit().putBoolean(KEY_CONNECT, v).apply()

    var policy: Policy
        get() = Policy.decode(raw.getString(KEY_POLICY, ""))
        set(v) = raw.edit().putString(KEY_POLICY, v.encode()).apply()

    fun setMode(pkg: String, mode: Mode) {
        policy = policy.with(pkg, mode)
    }

    /** Adds a line to the activity log, keeping the newest [LOG_LIMIT] entries. */
    @Synchronized
    fun log(line: String) {
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        val old = logEntries()
        val next = JSONArray()
        next.put("$stamp  $line")
        for (i in 0 until minOf(old.size, LOG_LIMIT - 1)) next.put(old[i])
        raw.edit().putString(KEY_LOG, next.toString()).apply()
    }

    /** Newest first. */
    fun logEntries(): List<String> {
        val text = raw.getString(KEY_LOG, null) ?: return emptyList()
        return try {
            val arr = JSONArray(text)
            List(arr.length()) { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun clearLog() {
        raw.edit().remove(KEY_LOG).apply()
    }

    companion object {
        private const val FILE = "agent"
        const val KEY_RELAY_URL = "relay_url"
        const val KEY_DEVICE_TOKEN = "device_token"
        const val KEY_CONNECT = "connect_enabled"
        const val KEY_POLICY = "policy"
        const val KEY_LOG = "log"
        private const val LOG_LIMIT = 300
    }
}
