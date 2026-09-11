package com.droiddesk.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.media.AudioManager
import android.os.Build.VERSION_CODES
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.droiddesk.android.MainActivity
import com.droiddesk.android.stream.AudioCapture
import com.droiddesk.android.stream.AudioRoute
import com.droiddesk.android.stream.AudioWebSocketServer
import com.droiddesk.android.stream.InputWebSocketServer
import com.droiddesk.android.stream.RoutingPrefs
import com.droiddesk.android.stream.ScreenCapture
import com.droiddesk.android.stream.ScreenRoute
import com.droiddesk.android.stream.VideoEncoder
import com.droiddesk.android.stream.VideoWebSocketServer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class DeXService : Service() {
    private var screenCapture: ScreenCapture? = null
    private var videoEncoder: VideoEncoder? = null
    private var wsServer: VideoWebSocketServer? = null
    private var inputServer: InputWebSocketServer? = null
    private var audioServer: AudioWebSocketServer? = null
    private var audioCapture: AudioCapture? = null
    private val running = AtomicBoolean(false)

    private var videoPort = 7110
    private var inputPort = 7111
    private var audioPort = 7112
    private var streamWidth = 1280
    private var streamHeight = 720
    private var routingPrefs = RoutingPrefs()
    private val audioManager: AudioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var preservedMediaVolume: Int? = null
    private var mobileAudioMuted = false
    private val routingLock = Any()

    // Saved so we can restart encoder on orientation change
    private var lastResultCode = 0
    private var lastResultData: Intent? = null
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED

    // Receives orientation changes so we can restart the encoder with correct dims
    private val orientationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val newOrientation = resources.configuration.orientation
            if (newOrientation != lastOrientation && lastOrientation != Configuration.ORIENTATION_UNDEFINED) {
                Log.d(TAG, "Orientation changed to $newOrientation — restarting encoder")
                restartEncoder()
            }
            lastOrientation = newOrientation
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "DeXService created")
        val filter = IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED)
        registerReceiver(orientationReceiver, filter)
        lastOrientation = resources.configuration.orientation
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.d(TAG, "onStartCommand action=$action")

        if (action == ACTION_STOP) {
            Log.d(TAG, "Stopping service via ACTION_STOP")
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_CLEAR_ERROR) {
            startError = null
            sendBroadcast(Intent(ACTION_STATE_CHANGED))
            return START_NOT_STICKY
        }

        videoPort = intent?.getIntExtra(EXTRA_VIDEO_PORT, 7110) ?: 7110
        inputPort = intent?.getIntExtra(EXTRA_INPUT_PORT, 7111) ?: 7111
        audioPort = intent?.getIntExtra(EXTRA_AUDIO_PORT, 7112) ?: 7112
        val screenRouteExtra = ScreenRoute.from(intent?.getStringExtra(EXTRA_SCREEN_ROUTE))
        val audioRouteExtra = AudioRoute.from(intent?.getStringExtra(EXTRA_AUDIO_ROUTE))
        routingPrefs = RoutingPrefs(screenRouteExtra, audioRouteExtra)
        Companion.screenRoute = screenRouteExtra
        Companion.audioRoute = audioRouteExtra
        streamWidth = intent?.getIntExtra(EXTRA_STREAM_WIDTH, 1280) ?: 1280
        streamHeight = intent?.getIntExtra(EXTRA_STREAM_HEIGHT, 720) ?: 720

        attemptedVideoPort = videoPort
        attemptedInputPort = inputPort

        try {
            val notification = createNotification()
            if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val resultData = if (Build.VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultData != null) {
            lastResultCode = resultCode
            lastResultData = resultData
            startStreaming(resultCode, resultData)
        } else {
            Log.w(TAG, "No projection data provided")
            if (!running.get()) stopSelf()
        }

        return START_STICKY
    }

    private fun startStreaming(resultCode: Int, resultData: Intent) {
        if (running.getAndSet(true)) {
            Log.d(TAG, "Streaming already in progress, ignoring start request")
            return
        }

        thread(name = "DroidDesk-Start") {
            try {
                Log.d(TAG, "Cleaning up old sockets before binding...")
                stopExistingServers()
                Thread.sleep(300) // let the OS fully release ports before rebinding

                Log.d(TAG, "Initializing streaming pipeline on ports $videoPort / $inputPort...")

                val vServer = VideoWebSocketServer(videoPort)
                wsServer = vServer
                try {
                    vServer.startAndWait()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start VideoServer on $videoPort", e)
                    throw Exception("Video port $videoPort is already in use by another process.")
                }
                val activeVServer = wsServer!!

                val iServer = InputWebSocketServer(inputPort, this) { prefs -> applyRouting(prefs) }
                inputServer = iServer
                try {
                    iServer.startAndWait()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start InputServer on $inputPort", e)
                    vServer.stop()
                    throw Exception("Input port $inputPort is already in use by another process.")
                }

                // Detect real screen size and scale to fit within the user-selected target
                val (encW, encH) = resolveEncoderDims(streamWidth, streamHeight)
                Log.d(TAG, "Encoder dims: ${encW}x${encH} (target ${streamWidth}x${streamHeight})")

                val encoder = VideoEncoder(width = encW, height = encH)
                videoEncoder = encoder
                encoder.setChunkListener { buffer, offset, size, _, keyFrame ->
                    activeVServer.broadcast(buffer, offset, size, keyFrame)
                }
                activeVServer.setCodecConfigProvider { encoder.getCodecConfig() }

                val surface = encoder.getInputSurface()
                val capture = ScreenCapture(this, resultCode, resultData) {
                    Log.w(TAG, "System stopped MediaProjection")
                    stopSelf()
                }
                screenCapture = capture

                encoder.start()
                capture.start(surface, encW, encH)

                // Start audio capture and streaming (Android 10+ only)
                if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
                    try {
                        val aServer = AudioWebSocketServer(audioPort)
                        audioServer = aServer
                        aServer.startAndWait()
                        Log.d(TAG, "Audio websocket listening on port $audioPort")
                    } catch (e: Exception) {
                        Log.w(TAG, "Audio capture failed to start (non-fatal): ${e.message}")
                        // Audio failure is non-fatal — video streaming still works
                    }
                }

                applyRouting(routingPrefs)

                startError = null
                active = true
                activeVideoPort = videoPort
                activeInputPort = inputPort
                sendBroadcast(Intent(ACTION_STATE_CHANGED))
                Log.d(TAG, "Streaming initialized on $videoPort/$inputPort")
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline start failure", e)
                running.set(false)
                val msg = e.message
                startError = if (msg != null && msg.isNotEmpty()) msg else "Streaming failed (likely resolution not supported)"
                active = false
                sendBroadcast(Intent(ACTION_STATE_CHANGED))
                stopSelf()
            }
        }
    }

    private fun applyRouting(prefs: RoutingPrefs) {
        synchronized(routingLock) {
            routingPrefs = prefs
            Companion.screenRoute = prefs.screenRoute
            Companion.audioRoute = prefs.audioRoute
        }
        Log.d(TAG, "Routing updated: screen=${prefs.screenRoute} audio=${prefs.audioRoute}")
        setMobileAudioMuted(prefs.audioRoute == AudioRoute.PC_ONLY)
        updateAudioStreaming()
        sendBroadcast(Intent(ACTION_ROUTING_CHANGED))
    }

    private fun updateAudioStreaming() {
        if (Build.VERSION.SDK_INT < VERSION_CODES.Q) return
        val capture = screenCapture ?: return
        val server = audioServer ?: return
        if (routingPrefs.audioRoute == AudioRoute.MOBILE_ONLY) {
            stopAudioCapture()
            return
        }
        if (audioCapture != null) return
        try {
            val aCap = AudioCapture(capture.projection) { pcm, off, len ->
                if (routingPrefs.audioRoute != AudioRoute.MOBILE_ONLY) {
                    server.broadcast(pcm, off, len)
                }
            }
            audioCapture = aCap
            aCap.start()
            Log.d(TAG, "Audio capture started for ${routingPrefs.audioRoute}")
        } catch (e: Exception) {
            Log.w(TAG, "Audio capture restart failed: ${e.message}")
        }
    }

    private fun setMobileAudioMuted(muted: Boolean) {
        val stream = AudioManager.STREAM_MUSIC
        if (muted) {
            if (!mobileAudioMuted) {
                preservedMediaVolume = audioManager.getStreamVolume(stream)
                try {
                    audioManager.setStreamVolume(stream, 0, 0)
                } catch (_: Exception) {}
                mobileAudioMuted = true
            }
        } else if (mobileAudioMuted) {
            val target = preservedMediaVolume
                ?.coerceAtMost(audioManager.getStreamMaxVolume(stream))
                ?: audioManager.getStreamVolume(stream)
            try {
                audioManager.setStreamVolume(stream, target, 0)
            } catch (_: Exception) {}
            preservedMediaVolume = null
            mobileAudioMuted = false
        }
    }

    private fun stopAudioCapture() {
        try { audioCapture?.stop() } catch (_: Exception) {}
        audioCapture = null
    }

    /**
     * Restart only the video encoder with new orientation dims, reusing the existing
     * ScreenCapture (and its MediaProjection) via resize().
     *
     * MediaProjection tokens are one-time-use: calling projection.stop() and then
     * getMediaProjection() again on the same resultData fails silently, producing a
     * dead capture. We avoid that by never stopping the projection on rotation —
     * only the encoder and VirtualDisplay surface are swapped.
     *
     * WebSocket servers and input server stay running so clients remain connected.
     */
    private fun restartEncoder() {
        if (!running.get()) return
        val existingCapture = screenCapture ?: return

        thread(name = "DroidDesk-EncoderRestart") {
            try {
                // 1. Detach VirtualDisplay from the old surface first — stops frames flowing
                //    into the old encoder immediately, preventing garbled transition frames.
                existingCapture.detachSurface()

                // 2. Now safely stop the old encoder and audio (no more frames coming in)
                try { audioCapture?.stop() } catch (_: Exception) {}
                try { videoEncoder?.stop() } catch (_: Exception) {}
                audioCapture = null
                videoEncoder = null

                val activeVServer = wsServer ?: return@thread
                val (encW, encH) = resolveEncoderDims(streamWidth, streamHeight)
                Log.d(TAG, "Restarting encoder after rotation: ${encW}x${encH}")

                // 3. Configure and start new encoder, then attach its surface to VirtualDisplay
                val encoder = VideoEncoder(width = encW, height = encH)
                videoEncoder = encoder
                encoder.setChunkListener { buffer, offset, size, _, keyFrame ->
                    activeVServer.broadcast(buffer, offset, size, keyFrame)
                }
                activeVServer.setCodecConfigProvider { encoder.getCodecConfig() }

                val surface = encoder.getInputSurface()
                encoder.start()
                // 4. Resize VirtualDisplay and attach new surface — projection stays alive
                existingCapture.resize(surface, encW, encH)

                if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
                    try {
                        val aServer = audioServer
                        if (aServer != null) {
                            val aCap = AudioCapture(existingCapture.projection) { pcm, off, len ->
                                aServer.broadcast(pcm, off, len)
                            }
                            audioCapture = aCap
                            aCap.start()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Audio restart failed: ${e.message}")
                    }
                }
                Log.d(TAG, "Encoder restarted after rotation")
            } catch (e: Exception) {
                Log.e(TAG, "Encoder restart failed", e)
            }
        }
    }

    /**
     * Always produce landscape encoder dimensions regardless of the phone's current orientation.
     * The user selects e.g. "720p" meaning 1280×720 landscape — we honour that by treating the
     * longer phone edge as the width and fitting within the landscape target resolution.
     */
    private fun resolveEncoderDims(targetW: Int, targetH: Int): Pair<Int, Int> {
        // Ensure target is landscape (wider than tall)
        val lTargetW = maxOf(targetW, targetH)
        val lTargetH = minOf(targetW, targetH)
        return try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager

            val physW: Int
            val physH: Int

            if (Build.VERSION.SDK_INT >= VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                val a = bounds.width(); val b = bounds.height()
                // Treat longer edge as width → always landscape source
                physW = maxOf(a, b)
                physH = minOf(a, b)
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(metrics)
                physW = maxOf(metrics.widthPixels, metrics.heightPixels)
                physH = minOf(metrics.widthPixels, metrics.heightPixels)
            }

            Log.d(TAG, "resolveEncoderDims: phys=${physW}x${physH} target=${lTargetW}x${lTargetH}")
            scaleDims(physW, physH, lTargetW, lTargetH)
        } catch (e: Exception) {
            Log.w(TAG, "Could not detect screen size, using target directly", e)
            Pair(lTargetW, lTargetH)
        }
    }

    /** Scale [srcW]x[srcH] to fit within [maxW]x[maxH], preserving aspect ratio, aligned to 16. */
    private fun scaleDims(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return Pair(maxW, maxH)
        // Only scale DOWN, never UP beyond the physical screen resolution.
        // Most encoders fail when asked to upscale.
        val scale = minOf(1.0f, minOf(maxW.toFloat() / srcW, maxH.toFloat() / srcH))
        // Align to 16 (H.264 macroblock size) for encoder compatibility
        val w = ((srcW * scale).toInt() / 16) * 16
        val h = ((srcH * scale).toInt() / 16) * 16
        return Pair(w.coerceAtLeast(16), h.coerceAtLeast(16))
    }

    private fun stopExistingServers() {
        stopAudioCapture()
        try { wsServer?.stop(2000) } catch (_: Exception) {}
        try { inputServer?.stop(2000) } catch (_: Exception) {}
        try { audioServer?.stop(2000) } catch (_: Exception) {}
        wsServer = null
        inputServer = null
        audioServer = null
    }

    override fun onDestroy() {
        Log.d(TAG, "DeXService destroying")
        active = false
        running.set(false)
        try { unregisterReceiver(orientationReceiver) } catch (_: Exception) {}

        try { audioCapture?.stop() } catch (_: Exception) {}
        try { screenCapture?.stop() } catch (_: Exception) {}
        try { videoEncoder?.stop() } catch (_: Exception) {}
        stopExistingServers()
        audioCapture = null

        screenCapture = null
        videoEncoder = null
        setMobileAudioMuted(false)

        sendBroadcast(Intent(ACTION_STATE_CHANGED))
        super.onDestroy()
    }

    private fun createNotification(): Notification {
        if (Build.VERSION.SDK_INT >= VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "DroidDesk Stream", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val pending = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DroidDesk Active")
            .setContentText("Streaming service is running")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setContentIntent(pending)
            .build()
    }

    companion object {
        private const val TAG = "DeXService"
        private const val CHANNEL_ID = "dex_stream_v4"
        private const val NOTIFICATION_ID = 101

        const val ACTION_STOP = "com.droiddesk.android.STOP"
        const val ACTION_CLEAR_ERROR = "com.droiddesk.android.CLEAR_ERROR"
        const val ACTION_STATE_CHANGED = "com.droiddesk.android.STATE_CHANGED"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_VIDEO_PORT = "video_port"
        const val EXTRA_INPUT_PORT = "input_port"
        const val EXTRA_AUDIO_PORT = "audio_port"
        const val EXTRA_STREAM_WIDTH = "stream_width"
        const val EXTRA_STREAM_HEIGHT = "stream_height"
        const val EXTRA_SCREEN_ROUTE = "screen_route"
        const val EXTRA_AUDIO_ROUTE = "audio_route"
        const val ACTION_ROUTING_CHANGED = "com.droiddesk.android.ROUTING_CHANGED"

        @Volatile var active = false
            private set
        @Volatile var activeVideoPort = 7110
            private set
        @Volatile var activeInputPort = 7111
            private set
        @Volatile var attemptedVideoPort = 7110
            private set
        @Volatile var attemptedInputPort = 7111
            private set
        @Volatile var startError: String? = null
            private set
        @Volatile var screenRoute = ScreenRoute.DUPLICATE
        @Volatile var audioRoute = AudioRoute.BOTH

        fun start(
            context: android.content.Context,
            resultCode: Int,
            data: Intent,
            videoPort: Int = 7110,
            inputPort: Int = 7111,
            audioPort: Int = 7112,
            streamWidth: Int = 1280,
            streamHeight: Int = 720,
            screenRoute: ScreenRoute = ScreenRoute.DUPLICATE,
            audioRoute: AudioRoute = AudioRoute.BOTH,
        ) {
            val i = Intent(context, DeXService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_VIDEO_PORT, videoPort)
                putExtra(EXTRA_INPUT_PORT, inputPort)
                putExtra(EXTRA_AUDIO_PORT, audioPort)
                putExtra(EXTRA_STREAM_WIDTH, streamWidth)
                putExtra(EXTRA_STREAM_HEIGHT, streamHeight)
                putExtra(EXTRA_SCREEN_ROUTE, screenRoute.value)
                putExtra(EXTRA_AUDIO_ROUTE, audioRoute.value)
            }
            if (Build.VERSION.SDK_INT >= VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }
    }
}
