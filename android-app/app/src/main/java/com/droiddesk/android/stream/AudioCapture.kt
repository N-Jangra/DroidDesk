package com.droiddesk.android.stream

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Captures device audio playback via AudioPlaybackCapture (Android 10+) and
 * streams raw PCM (16-bit signed LE, 44100 Hz, stereo) to the provided callback.
 *
 * Requires RECORD_AUDIO permission and a MediaProjection with audio capture enabled.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class AudioCapture(
    private val projection: MediaProjection,
    private val onPcm: (ByteArray, Int, Int) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var audioRecord: AudioRecord? = null

    companion object {
        private const val TAG = "AudioCapture"
        const val SAMPLE_RATE = 44100
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_STEREO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        // Channels × bytes per sample
        const val BYTES_PER_FRAME = 2 * 2
    }

    fun start() {
        if (running.getAndSet(true)) return

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, ENCODING)
        val bufSize = maxOf(minBuf * 4, 8192)

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(CHANNEL_CONFIG)
            .setEncoding(ENCODING)
            .build()

        val record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufSize)
            .setAudioPlaybackCaptureConfig(captureConfig)
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            running.set(false)
            record.release()
            return
        }

        audioRecord = record
        record.startRecording()
        Log.d(TAG, "Audio capture started, bufSize=$bufSize")

        captureThread = thread(name = "AudioCapture-Read") {
            val buf = ByteArray(bufSize)
            while (running.get()) {
                val read = record.read(buf, 0, buf.size)
                if (read > 0) {
                    onPcm(buf, 0, read)
                } else if (read < 0) {
                    Log.e(TAG, "AudioRecord.read error: $read")
                    break
                }
            }
            Log.d(TAG, "Audio capture thread exiting")
        }
    }

    fun stop() {
        running.set(false)
        captureThread?.join(500)
        captureThread = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }
}
