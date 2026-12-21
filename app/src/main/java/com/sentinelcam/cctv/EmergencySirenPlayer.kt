package com.sentinelcam.cctv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.sin

class EmergencySirenPlayer(context: Context) {
    private var isPlaying = false
    private var sirenThread: Thread? = null
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val volumeLockRunnable = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) < maxVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
            }
            handler.postDelayed(this, 250)
        }
    }

    fun start() {
        if (isPlaying) return
        isPlaying = true

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
        handler.post(volumeLockRunnable)

        sirenThread = Thread {
            val sampleRate = 44100
            val bufferSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            track.play()
            val samples = ShortArray(1024)
            var phase = 0.0
            var freq = 700.0
            var goingUp = true

            while (isPlaying) {
                for (i in samples.indices) {
                    samples[i] = (sin(phase) * Short.MAX_VALUE).toInt().toShort()
                    phase += 2.0 * PI * freq / sampleRate
                    if (phase >= 2.0 * PI) phase -= 2.0 * PI
                    if (goingUp) {
                        freq += 0.04
                        if (freq >= 1400.0) goingUp = false
                    } else {
                        freq -= 0.04
                        if (freq <= 700.0) goingUp = true
                    }
                }
                track.write(samples, 0, samples.size)
            }

            try {
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }.apply { start() }
    }

    fun stop() {
        isPlaying = false
        handler.removeCallbacks(volumeLockRunnable)
        sirenThread = null
    }
}
