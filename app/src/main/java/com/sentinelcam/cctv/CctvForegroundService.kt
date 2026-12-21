package com.sentinelcam.cctv

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CctvForegroundService : LifecycleService() {

    companion object {
        const val DEFAULT_SB_URL = "https://lbypuhycjshnqknytyik.supabase.co"
        const val DEFAULT_SB_KEY = "sb_publishable_v3ex5JiAhjJC14TgYC-b6g_j7Qo65fV"
        const val DEFAULT_DEVICE_ID = "front_gate"
        const val ACTION_STOP_ALARM = "com.sentinelcam.cctv.ACTION_STOP_ALARM"
    }

    private val CHANNEL_ID = "sentinelcam_cctv_v2_channel"
    private val ALERT_CHANNEL_ID = "sentinelcam_alert_v2_channel"
    private val NOTIF_ID = 2001
    private val ALERT_NOTIF_ID = 2002

    private val mainHandler = Handler(Looper.getMainLooper())
    private val chunkStopHandler = Handler(Looper.getMainLooper())
    private val uploadExecutor = Executors.newSingleThreadExecutor()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val commandExecutor = Executors.newSingleThreadExecutor()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var intercomManager: WebRtcIntercomManager? = null

    private var alarmPlayer: MediaPlayer? = null
    private var sirenTrack: AudioTrack? = null
    @Volatile private var sirenThreadRunning = false
    private var prevAlarmVol: Int? = null

    @Volatile private var isServiceRunning = false
    private var isCameraReady = false
    private var isSwitchingLens = false
    private var remoteRecording = true
    private var currentLens = "back"
    private var currentFlash = false
    private var currentZoom = 1.0f
    private var currentHideIcon = false
    private var isAlarmPlaying = false
    private var prevLuma: ByteArray? = null
    @Volatile private var motionDetectedInChunk = false

    private val chunkStopRunnable = Runnable {
        if (isServiceRunning && activeRecording != null) {
            try { activeRecording?.stop() } catch (_: Exception) {}
        }
    }

    private val sirenVolumeLockRunnable = object : Runnable {
        override fun run() {
            if (!isAlarmPlaying) return
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                if (am.getStreamVolume(AudioManager.STREAM_ALARM) < maxVol) {
                    am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                }
            } catch (_: Exception) {}
            mainHandler.postDelayed(this, 250L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        startForeground(NOTIF_ID, buildNotification("FabsTech V2 • ${getCamDeviceId()}"))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FabsTechCamV2::WakeLock")
        wakeLock?.acquire(12 * 60 * 60 * 1000L)

        isServiceRunning = true
        initCameraProvider()
        startRemoteCommandPoller()
        restartIntercomForDevice(getCamDeviceId())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP_ALARM) {
            stopAlarm()
            commandExecutor.execute {
                patchSupabase(JSONObject().apply { put("alarm_active", false) })
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isServiceRunning = false
        stopAlarm()
        intercomManager?.stop()
        intercomManager = null
        releaseCamera()
        mainHandler.removeCallbacksAndMessages(null)
        chunkStopHandler.removeCallbacksAndMessages(null)
        wakeLock?.let { if (it.isHeld) it.release() }
        uploadExecutor.shutdown()
        analysisExecutor.shutdown()
        commandExecutor.shutdown()
        super.onDestroy()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "FabsTech Cam Service", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL_ID, "FabsTech Alerts", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, CctvForegroundService::class.java).apply {
            action = ACTION_STOP_ALARM
        }
        val stopPi = PendingIntent.getService(
            this, 209, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("FABSTECH CAM")
            .setContentText(text)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_lock_silent_mode_off, "Stop Alarm", stopPi)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun getSbConfig(): Pair<String, String> {
        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        val url = prefs.getString("sb_url", DEFAULT_SB_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_SB_URL
        val key = prefs.getString("sb_key", DEFAULT_SB_KEY)?.takeIf { it.isNotBlank() } ?: DEFAULT_SB_KEY
        return Pair(url.removeSuffix("/"), key)
    }

    private fun getCamDeviceId(): String {
        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        return prefs.getString("device_id", DEFAULT_DEVICE_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_DEVICE_ID
    }

    private fun setCamDeviceId(newId: String) {
        val clean = newId.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_-]"), "_")
        if (clean.isEmpty()) return
        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        prefs.edit().putString("device_id", clean).apply()
        updateNotification("Node switched → $clean")
        restartIntercomForDevice(clean)
    }

    private fun restartIntercomForDevice(deviceId: String) {
        val (sbUrl, sbKey) = getSbConfig()
        intercomManager?.stop()
        intercomManager = WebRtcIntercomManager(
            context = this,
            supabaseUrl = sbUrl,
            supabaseKey = sbKey,
            channelName = "intercom_v2_$deviceId"
        ) { statusText -> Log.i("FabsTechCamV2", statusText) }
        intercomManager?.start()
    }

    private fun setLauncherIconVisible(visible: Boolean) {
        try {
            val alias = ComponentName(this, "$packageName.LauncherAlias")
            val state = if (visible) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            packageManager.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP)
        } catch (e: Exception) {
            Log.e("FabsTechCamV2", "Icon toggle error: ${e.message}")
        }
    }

    private fun showAlertScreenOrNotif(isAlarm: Boolean, title: String, message: String) {
        val alertIntent = Intent(this, AlertActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("is_alarm", isAlarm)
            putExtra("title", title)
            putExtra("message", message)
        }
        val pi = PendingIntent.getActivity(
            this, if (isAlarm) 201 else 202, alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(if (isAlarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(!isAlarm)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
        getSystemService(NotificationManager::class.java).notify(ALERT_NOTIF_ID, builder.build())
        try { startActivity(alertIntent) } catch (_: Exception) {}
    }

    private fun startAlarm(message: String) {
        if (!isAlarmPlaying) {
            isAlarmPlaying = true
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                prevAlarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                mainHandler.post(sirenVolumeLockRunnable)

                sirenThreadRunning = true
                Thread {
                    val sampleRate = 44100
                    val minBuf = AudioTrack.getMinBufferSize(
                        sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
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
                        .setBufferSizeInBytes(minBuf)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    sirenTrack = track
                    track.play()
                    val buf = ShortArray(1024)
                    var phase = 0.0
                    var freq = 700.0
                    var goingUp = true
                    while (sirenThreadRunning && isServiceRunning) {
                        for (i in buf.indices) {
                            buf[i] = (sin(phase) * Short.MAX_VALUE).toInt().toShort()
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
                        track.write(buf, 0, buf.size)
                    }
                    try { track.stop(); track.release() } catch (_: Exception) {}
                    sirenTrack = null
                }.start()
            } catch (e: Exception) {
                Log.e("FabsTechCamV2", "Siren start error: ${e.message}")
                try {
                    val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    alarmPlayer = MediaPlayer().apply {
                        setDataSource(this@CctvForegroundService, uri)
                        isLooping = true
                        prepare()
                        start()
                    }
                } catch (_: Exception) {}
            }
        }
        showAlertScreenOrNotif(
            isAlarm = true,
            title = "SECURITY ALARM",
            message = message.ifBlank { "Security alert triggered from console." }
        )
    }

    private fun stopAlarm() {
        sirenThreadRunning = false
        isAlarmPlaying = false
        mainHandler.removeCallbacks(sirenVolumeLockRunnable)
        try { sirenTrack?.stop(); sirenTrack?.release() } catch (_: Exception) {}
        sirenTrack = null
        try { alarmPlayer?.stop(); alarmPlayer?.release() } catch (_: Exception) {}
        alarmPlayer = null
        prevAlarmVol?.let { vol ->
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, vol, 0)
            } catch (_: Exception) {}
        }
        prevAlarmVol = null
        try { getSystemService(NotificationManager::class.java).cancel(ALERT_NOTIF_ID) } catch (_: Exception) {}
    }

    private fun patchSupabase(payload: JSONObject, targetId: String = getCamDeviceId()) {
        try {
            val (sbUrl, sbKey) = getSbConfig()
            val req = Request.Builder()
                .url("$sbUrl/rest/v1/device_commands_v2?id=eq.$targetId")
                .addHeader("Authorization", "Bearer $sbKey")
                .addHeader("apikey", sbKey)
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .patch(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().close()
        } catch (e: Exception) {
            Log.w("FabsTechCamV2", "Patch error: ${e.message}")
        }
    }

    private fun initCameraProvider() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                if (remoteRecording) {
                    bindCamera()
                } else {
                    releaseCamera()
                    updateNotification("Standby • ${getCamDeviceId()}")
                }
            } catch (e: Exception) {
                Log.e("FabsTechCamV2", "Camera provider failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun releaseCamera() {
        try {
            chunkStopHandler.removeCallbacks(chunkStopRunnable)
            activeRecording?.stop()
            activeRecording = null
            cameraProvider?.unbindAll()
            boundCamera = null
            videoCapture = null
            isCameraReady = false
        } catch (_: Exception) {}
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        if (!remoteRecording) {
            releaseCamera()
            updateNotification("Standby • ${getCamDeviceId()}")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        isCameraReady = false
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.SD))
            .build()
        videoCapture = VideoCapture.withOutput(recorder)
        val imageAnalyzer = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(analysisExecutor) { frame -> analyzeMotion(frame) } }
        val selector = if (currentLens.equals("front", ignoreCase = true)) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        try {
            provider.unbindAll()
            boundCamera = provider.bindToLifecycle(this, selector, videoCapture, imageAnalyzer)
            isCameraReady = true
            isSwitchingLens = false
            applyCameraControls()
            startRecordingIfNeeded()
        } catch (e: Exception) {
            isSwitchingLens = false
            Log.e("FabsTechCamV2", "Camera bind failed", e)
        }
    }

    private fun applyCameraControls() {
        val cam = boundCamera ?: return
        try {
            val useTorch = currentLens.equals("back", ignoreCase = true) && currentFlash
            if (cam.cameraInfo.hasFlashUnit()) cam.cameraControl.enableTorch(useTorch)
            val maxZ = cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 5.0f
            cam.cameraControl.setZoomRatio(currentZoom.coerceIn(1.0f, maxZ))
        } catch (_: Exception) {}
    }

    private fun startRecordingIfNeeded() {
        // Keep your existing MediaStore/File OutputOptions + chunkStopHandler.postDelayed(chunkStopRunnable, 60_000L)
    }

    private fun analyzeMotion(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buf = plane.buffer
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            val prev = prevLuma
            if (prev != null && prev.size == bytes.size) {
                var diff = 0L
                var step = 0
                for (i in bytes.indices step 16) {
                    diff += abs((bytes[i].toInt() and 0xFF) - (prev[i].toInt() and 0xFF))
                    step++
                }
                if (step > 0 && (diff.toDouble() / step) > 14.0) {
                    motionDetectedInChunk = true
                }
            }
            prevLuma = bytes
        } finally {
            image.close()
        }
    }

    private fun startRemoteCommandPoller() {
        commandExecutor.execute {
            while (isServiceRunning) {
                try {
                    val deviceId = getCamDeviceId()
                    val (sbUrl, sbKey) = getSbConfig()
                    val req = Request.Builder()
                        .url("$sbUrl/rest/v1/device_commands_v2?id=eq.$deviceId&select=*")
                        .addHeader("Authorization", "Bearer $sbKey")
                        .addHeader("apikey", sbKey)
                        .get()
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val arr = JSONArray(resp.body?.string() ?: "[]")
                            if (arr.length() > 0) {
                                val obj = arr.getJSONObject(0)
                                val wantRec = obj.optBoolean("is_recording", true)
                                val wantLens = obj.optString("camera_lens", "back").lowercase(Locale.ROOT)
                                val wantFlash = obj.optBoolean("flashlight", false)
                                val wantZoom = obj.optDouble("zoom_ratio", 1.0).toFloat()
                                val wantHide = obj.optBoolean("hide_icon", false)
                                val wantAlarm = obj.optBoolean("alarm_active", false)
                                val alarmMsg = obj.optString("alarm_message", "")
                                val renameTo = obj.optString("new_device_id", "")

                                mainHandler.post {
                                    val lensChanged = wantLens != currentLens
                                    val recChanged = wantRec != remoteRecording
                                    currentLens = wantLens
                                    currentFlash = wantFlash
                                    currentZoom = wantZoom
                                    remoteRecording = wantRec

                                    if (wantHide != currentHideIcon) {
                                        currentHideIcon = wantHide
                                        setLauncherIconVisible(!wantHide)
                                    }
                                    if (wantAlarm) startAlarm(alarmMsg) else stopAlarm()

                                    if (!wantRec) {
                                        releaseCamera()
                                        updateNotification("Standby • $deviceId")
                                    } else if (recChanged || lensChanged || !isCameraReady) {
                                        isSwitchingLens = lensChanged
                                        bindCamera()
                                    } else {
                                        applyCameraControls()
                                    }
                                }

                                if (renameTo.isNotBlank() && renameTo != deviceId) {
                                    setCamDeviceId(renameTo)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("FabsTechCamV2", "Poll error: ${e.message}")
                }
                try { Thread.sleep(4000L) } catch (_: InterruptedException) { break }
            }
        }
    }
}
