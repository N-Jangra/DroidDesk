package com.droiddesk.android.stream

import android.content.Context
import android.util.Log
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WebSocket server on port 7111.
 * Receives JSON input events from the PC client and dispatches them via
 * `adb shell input` through a persistent subprocess.
 */
class InputWebSocketServer(
    port: Int,
    private val context: Context,
    private val routingListener: ((RoutingPrefs) -> Unit)? = null,
) : WebSocketServer(InetSocketAddress(port)) {

    private val startLatch = CountDownLatch(1)
    @Volatile private var startError: Exception? = null

    init {
        isReuseAddr = true
        connectionLostTimeout = 5
    }

    /**
     * Starts the server and blocks until it is actually bound and listening,
     * or throws if it doesn't start within 3 seconds.
     */
    fun startAndWait() {
        start()
        if (!startLatch.await(3, TimeUnit.SECONDS)) {
            startError?.let { throw it }
            throw RuntimeException("InputWebSocketServer failed to start within 3 seconds")
        }
        startError?.let { throw it }
    }

    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) {
        Log.d(TAG, "Input client connected")
    }

    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) {
        Log.d(TAG, "Input client disconnected")
    }

    override fun onMessage(conn: WebSocket?, message: String?) {
        if (message == null) return
        try {
            val json = JSONObject(message)
            when (json.optString("type")) {
                "tap" -> {
                    val x = json.getInt("x")
                    val y = json.getInt("y")
                    runInput("tap", x.toString(), y.toString())
                }
                "swipe" -> {
                    val x1 = json.getInt("x1")
                    val y1 = json.getInt("y1")
                    val x2 = json.getInt("x2")
                    val y2 = json.getInt("y2")
                    val dur = json.optInt("dur", 50)
                    runInput("swipe",
                        x1.toString(), y1.toString(),
                        x2.toString(), y2.toString(),
                        dur.toString())
                }
                "key" -> {
                    val keycode = json.getInt("keycode")
                    val down = json.optBoolean("down", true)
                    if (down) runInput("keyevent", keycode.toString())
                }
                "text" -> {
                    val text = json.optString("text", "")
                    if (text.isNotEmpty()) runInput("text", text)
                }
                "ping" -> {
                    val timestamp = json.optLong("timestamp", System.currentTimeMillis())
                    val pong = "{\"type\":\"pong\",\"timestamp\":$timestamp}"
                    try { conn?.send(pong) } catch (_: Exception) {}
                }
                "routing" -> {
                    val screen = json.optString("screen")
                    val audio = json.optString("audio")
                    val prefs = RoutingPrefs(
                        screenRoute = ScreenRoute.from(screen),
                        audioRoute = AudioRoute.from(audio),
                    )
                    routingListener?.invoke(prefs)
                }
                else -> Log.w(TAG, "Unknown input type: ${json.optString("type")}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling input message: $message", e)
        }
    }

    override fun onError(conn: WebSocket?, ex: Exception?) {
        Log.e(TAG, "Input WebSocket error", ex)
        if (conn == null) {
            if (ex != null) startError = ex
            startLatch.countDown()
        }
    }

    override fun onStart() {
        Log.d(TAG, "Input WebSocket server started on port $port")
        startLatch.countDown()
    }

    private fun runInput(vararg args: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("/system/bin/input", *args))
        } catch (e: Exception) {
            Log.e(TAG, "input exec failed: ${args.joinToString(" ")}", e)
        }
    }

    companion object {
        private const val TAG = "InputWsServer"
    }
}
