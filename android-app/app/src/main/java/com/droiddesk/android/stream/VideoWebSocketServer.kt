package com.droiddesk.android.stream

import android.util.Log
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WebSocket server on port 7110; broadcasts H.264 encoded chunks to all connected clients.
 * On new client connection, sends the cached SPS/PPS (codec config) immediately so the
 * client's decoder can initialize without waiting up to 1s for the next keyframe.
 *
 * Call [startAndWait] instead of [start] to block until the server is actually listening.
 */
class VideoWebSocketServer(port: Int) : WebSocketServer(InetSocketAddress("0.0.0.0", port)) {
    private val clients = CopyOnWriteArrayList<WebSocket>()
    private var codecConfigProvider: (() -> ByteArray?)? = null
    private val startLatch = CountDownLatch(1)
    @Volatile private var startError: Exception? = null

    init {
        // Must be set before start() so the underlying ServerSocketChannel gets SO_REUSEADDR
        isReuseAddr = true
        // Allow re-binding even if the socket is in TIME_WAIT state
        connectionLostTimeout = 0
    }

    fun setCodecConfigProvider(provider: () -> ByteArray?) {
        codecConfigProvider = provider
    }

    /**
     * Starts the server and blocks until it is actually bound and listening,
     * or throws if it doesn't start within 3 seconds.
     */
    fun startAndWait() {
        start()
        if (!startLatch.await(3, TimeUnit.SECONDS)) {
            // Check if we already have an error before timing out
            startError?.let { throw it }
            throw RuntimeException("VideoWebSocketServer failed to start within 3 seconds")
        }
        startError?.let { throw it }
    }

    override fun onStart() {
        Log.d(TAG, "Video WebSocket server started on port $port")
        startLatch.countDown()
    }

    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) {
        if (conn == null) return
        clients.add(conn)
        Log.d(TAG, "Client connected, total ${clients.size}")

        // Send cached SPS/PPS to new client immediately
        val config = codecConfigProvider?.invoke()
        if (config != null) {
            try {
                conn.send(config)
                Log.d(TAG, "Sent codec config (${config.size} bytes) to new client")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send codec config to new client", e)
            }
        }
    }

    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) {
        if (conn != null) clients.remove(conn)
        Log.d(TAG, "Client disconnected, total ${clients.size}")
    }

    override fun onMessage(conn: WebSocket?, message: String?) {}

    override fun onError(conn: WebSocket?, ex: Exception?) {
        Log.e(TAG, "WebSocket error conn=${conn}", ex)
        if (conn == null) {
            // Server-level error (e.g. bind failed) — record and unblock any waiters
            if (ex != null) startError = ex
            startLatch.countDown()
        }
    }

    fun broadcast(data: ByteBuffer, offset: Int, size: Int, isKeyFrame: Boolean = false) {
        if (clients.isEmpty()) return
        val payload: ByteArray = if (isKeyFrame) {
            // Prepend SPS/PPS to every IDR frame so the decoder gets a self-contained
            // access unit. WebCodecs requires SPS+PPS+IDR in the same chunk.
            val config = codecConfigProvider?.invoke()
            if (config != null) {
                val combined = ByteArray(config.size + size)
                config.copyInto(combined)
                data.position(offset)
                data.get(combined, config.size, size)
                data.position(offset)
                combined
            } else {
                val copy = ByteArray(size)
                data.position(offset)
                data.get(copy)
                data.position(offset)
                copy
            }
        } else {
            val copy = ByteArray(size)
            data.position(offset)
            data.get(copy)
            data.position(offset)
            copy
        }
        clients.forEach { conn ->
            try {
                if (conn.isOpen) conn.send(payload)
            } catch (e: Exception) {
                Log.e(TAG, "Send failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "VideoWsServer"
    }
}
