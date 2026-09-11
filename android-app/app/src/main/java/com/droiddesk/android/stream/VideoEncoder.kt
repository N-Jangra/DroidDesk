package com.droiddesk.android.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class VideoEncoder(
    private val width: Int = 1280,
    private val height: Int = 720,
) {
    private var codec: MediaCodec? = null
    private val running = AtomicBoolean(false)
    private var encodeThread: Thread? = null
    private var chunkListener: ((ByteBuffer, Int, Int, Long, Boolean) -> Unit)? = null
    // Cached SPS/PPS (codec config) to send to late-joining clients
    private var codecConfig: ByteArray? = null

    // Balanced bitrate for high quality but hardware compatibility.
    // 4K @ 50Mbps is standard for high-quality local streaming.
    private val bitRate: Int get() {
        val pixels = width * height
        return when {
            pixels >= 3840 * 2160 -> 50_000_000 // 4K
            pixels >= 2560 * 1440 -> 30_000_000 // 1440p
            pixels >= 1920 * 1080 -> 15_000_000 // 1080p
            else                  ->  6_000_000 // 720p and below
        }
    }
    private val frameRate = 30

    fun getInputSurface(): android.view.Surface {
        if (codec != null) throw IllegalStateException("Already configured")

        fun baseFormat() = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = c
        try {
            val pixels = width * height
            val level = when {
                pixels >= 3840 * 2160 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                pixels >= 2560 * 1440 -> MediaCodecInfo.CodecProfileLevel.AVCLevel5
                pixels >= 1920 * 1080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
                else                  -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
            }

            // Try Baseline profile with resolution-appropriate Level.
            // Baseline is most compatible with WebCodecs decoders.
            val formatWithProfile = baseFormat().also { fmt ->
                fmt.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                fmt.setInteger(MediaFormat.KEY_LEVEL, level)
            }

            try {
                c.configure(formatWithProfile, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                Log.d(TAG, "Encoder configured with Baseline profile, level $level for ${width}x${height}")
            } catch (e: Exception) {
                Log.w(TAG, "Profile/Level hint rejected (${e.message}), retrying with default format")
                c.reset()
                c.configure(baseFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                Log.d(TAG, "Encoder configured with system defaults")
            }
            return c.createInputSurface()
        } catch (e: Exception) {
            val errorMsg = "Failed to initialize ${width}x${height} encoder: ${e.message}"
            Log.e(TAG, errorMsg)
            c.release()
            codec = null
            throw Exception(errorMsg)
        }
    }

    fun setChunkListener(listener: (ByteBuffer, Int, Int, Long, Boolean) -> Unit) {
        chunkListener = listener
    }

    /** Returns the cached codec config (SPS+PPS) bytes, or null if not yet received. */
    fun getCodecConfig(): ByteArray? = codecConfig

    private fun drainEncoder(mediaCodec: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        while (running.get()) {
            // Use a short timeout (5000us = 5ms) so stop() isn't blocked
            val index = try {
                mediaCodec.dequeueOutputBuffer(bufferInfo, 5_000)
            } catch (e: Exception) {
                Log.e(TAG, "Error dequeuing output buffer", e)
                -1
            }
            
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                continue
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // Format change handled via CODEC_CONFIG flag
                continue
            } else if (index >= 0) {
                val buffer = mediaCodec.getOutputBuffer(index)
                if (buffer == null) {
                    mediaCodec.releaseOutputBuffer(index, false)
                    continue
                }
                
                val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (isCodecConfig) {
                    // Cache SPS/PPS for late-joining clients; do NOT pass to decoder as a data frame
                    val config = ByteArray(bufferInfo.size)
                    buffer.position(bufferInfo.offset)
                    buffer.get(config)
                    codecConfig = config
                    Log.d(TAG, "Cached codec config, ${config.size} bytes")
                    mediaCodec.releaseOutputBuffer(index, false)
                    continue
                }
                
                val keyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                chunkListener?.invoke(buffer, bufferInfo.offset, bufferInfo.size, bufferInfo.presentationTimeUs, keyFrame)
                mediaCodec.releaseOutputBuffer(index, false)
            }
        }
    }

    fun start() {
        if (running.getAndSet(true)) return
        val c = codec ?: run {
            running.set(false)
            return
        }
        c.start()
        encodeThread = thread(name = "VideoEncoder-Drain") { drainEncoder(c) }
    }

    fun stop() {
        running.set(false)
        // Join with enough time for the 5ms-timeout drain loop to exit
        encodeThread?.join(200)
        encodeThread = null
        // Safe to call stop/release now that drain thread has exited
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        codecConfig = null
    }

    companion object {
        private const val TAG = "VideoEncoder"
    }
}
