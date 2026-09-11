package com.droiddesk.android.stream

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface

/**
 * Captures the screen via MediaProjection and renders into the given Surface
 * (typically the MediaCodec encoder input surface).
 *
 * The MediaProjection is created once and kept alive for the session.
 * On rotation, call resize() to swap the VirtualDisplay dimensions in-place
 * rather than stopping and recreating the projection (which would consume
 * the one-time permission token and break subsequent captures).
 *
 * @param onProjectionStopped Called when the OS revokes the projection (e.g. Android 14+).
 */
class ScreenCapture(
    private val context: Context,
    resultCode: Int,
    resultData: Intent,
    private val onProjectionStopped: () -> Unit,
) {
    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    val projection: MediaProjection =
        projectionManager.getMediaProjection(resultCode, resultData)

    private var virtualDisplay: VirtualDisplay? = null
    private var callbackThread: HandlerThread? = null
    private var projectionCallback: MediaProjection.Callback? = null

    // Use a standard density (240 dpi / tvdpi) instead of the device's physical DPI.
    // Using the physical DPI on a high-density phone causes apps inside the virtual display
    // to think they are on a tiny screen, breaking their layouts.
    private val density = DisplayMetrics.DENSITY_TV // 213 dpi — close to 240, widely supported

    fun start(surface: Surface, width: Int, height: Int) {
        // Register a callback so we know when Android (14+) revokes the projection
        val ht = HandlerThread("ScreenCapture-Callback").also { it.start() }
        callbackThread = ht
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                Log.w(TAG, "MediaProjection.onStop() called by system")
                onProjectionStopped()
            }
        }
        projectionCallback = cb
        projection.registerCallback(cb, Handler(ht.looper))

        virtualDisplay = projection.createVirtualDisplay(
            "DroidDesk",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface, null, null
        )
        Log.d(TAG, "VirtualDisplay created ${width}x${height} @ ${density}dpi")
    }

    /**
     * Detach the VirtualDisplay from its current surface without stopping the projection.
     * Call this before stopping the old encoder so no frames are sent to a dying surface.
     */
    fun detachSurface() {
        virtualDisplay?.surface = null
    }

    /**
     * Resize the VirtualDisplay and attach a new encoder surface.
     * Call this after the new encoder has been configured and started.
     * The MediaProjection stays alive — no permission re-request needed.
     */
    fun resize(surface: Surface, width: Int, height: Int) {
        val vd = virtualDisplay ?: return
        vd.resize(width, height, density)
        vd.surface = surface
        Log.d(TAG, "VirtualDisplay resized to ${width}x${height}")
    }

    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null
        projectionCallback?.let { projection.unregisterCallback(it) }
        projectionCallback = null
        try { projection.stop() } catch (_: Exception) {}
        callbackThread?.quitSafely()
        callbackThread = null
    }

    companion object {
        private const val TAG = "ScreenCapture"
    }
}
