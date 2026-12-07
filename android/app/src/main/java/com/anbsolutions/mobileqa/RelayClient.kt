package com.anbsolutions.mobileqa

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Keeps an outbound WebSocket open to the relay, reconnecting with backoff.
 * The phone always dials out, so it works on any Wi-Fi or cellular network without opening ports.
 */
class RelayClient(
    private val relayUrl: String,
    private val deviceToken: String,
    private val hello: JSONObject,
    private val onCall: (JSONObject) -> Unit,
    private val onState: (State) -> Unit,
) {
    enum class State { CONNECTING, CONNECTED, DISCONNECTED, STOPPED }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val main = Handler(Looper.getMainLooper())
    private var socket: WebSocket? = null
    private var stopped = false
    private var backoffMs = 1_000L

    fun start() {
        stopped = false
        connect()
    }

    fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        socket?.close(1000, "stopped on phone")
        socket = null
        onState(State.STOPPED)
    }

    fun send(message: JSONObject): Boolean = socket?.send(message.toString()) ?: false

    private fun connect() {
        if (stopped) return
        val url = phoneUrl(relayUrl)
        if (url == null) {
            onState(State.DISCONNECTED)
            return
        }
        onState(State.CONNECTING)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $deviceToken")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 1_000L
                webSocket.send(hello.toString())
                onState(State.CONNECTED)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = try {
                    JSONObject(text)
                } catch (e: Exception) {
                    return
                }
                if (msg.optString("type") == "call") onCall(msg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry(webSocket)
        })
    }

    private fun retry(webSocket: WebSocket) {
        main.post {
            if (stopped || socket !== webSocket) return@post
            socket = null
            onState(State.DISCONNECTED)
            main.postDelayed({ connect() }, backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    companion object {
        /** https://host/... -> wss://host/phone. Plain http is refused: the device token must not travel in clear text. */
        fun phoneUrl(relayUrl: String): String? {
            val base = relayUrl.trim().trimEnd('/')
            if (!base.startsWith("https://")) return null
            return "wss://" + base.removePrefix("https://") + "/phone"
        }
    }
}
