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
 * WebSocket server that broadcasts raw PCM audio (16-bit LE, 44100 Hz, stereo) to all clients.
 * PC decodes it via WebAudio ScriptProcessor / AudioWorklet.
 */
class AudioWebSocketServer(port: Int) : WebSocketServer(InetSocketAddress("0.0.0.0", port)) {

    private val clients = CopyOnWriteArrayList<WebSocket>()
    private val startLatch = CountDownLatch(1)
    @Volatile private var startError: Exception? = null

    init {
        isReuseAddr = true
        connectionLostTimeout = 5
    }

    fun startAndWait() {
        start()
        if (!startLatch.await(3, TimeUnit.SECONDS)) {
            startError?.let { throw it }
            throw RuntimeException("AudioWebSocketServer failed to start within 3 seconds")
        }
        startError?.let { throw it }
    }

    override fun onStart() {
        Log.d(TAG, "Audio WebSocket server started on port $port")
        startLatch.countDown()
    }

    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) {
        if (conn != null) clients.add(conn)
        Log.d(TAG, "Audio client connected, total ${clients.size}")
    }

    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) {
        if (conn != null) clients.remove(conn)
    }

    override fun onMessage(conn: WebSocket?, message: String?) {}

    override fun onError(conn: WebSocket?, ex: Exception?) {
        Log.e(TAG, "Audio WebSocket error", ex)
        if (conn == null) {
            if (ex != null) startError = ex
            startLatch.countDown()
        }
    }

    fun broadcast(pcm: ByteArray, offset: Int, length: Int) {
        if (clients.isEmpty()) return
        val buf = ByteBuffer.wrap(pcm, offset, length)
        clients.forEach { conn ->
            try {
                if (conn.isOpen) conn.send(buf.slice())
            } catch (e: Exception) {
                Log.e(TAG, "Audio send failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "AudioWsServer"
    }
}
