package com.sentinelcam.cctv

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var deviceIdInput: EditText

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startCctvService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        val savedId = prefs.getString("device_id", CctvForegroundService.DEFAULT_DEVICE_ID)
            ?: CctvForegroundService.DEFAULT_DEVICE_ID

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(64, 96, 64, 64)
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val title = TextView(this).apply {
            text = "FABSTECH CAM V2"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val label = TextView(this).apply {
            text = "Device ID"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 48, 0, 12)
        }

        deviceIdInput = EditText(this).apply {
            setText(savedId)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(32, 24, 32, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val startBtn = Button(this).apply {
            text = "Save & Start Service"
            setBackgroundColor(Color.parseColor("#06B6D4"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 40 }
            setOnClickListener {
                val clean = deviceIdInput.text.toString()
                    .trim()
                    .lowercase(Locale.ROOT)
                    .replace(Regex("[^a-z0-9_-]"), "_")
                    .ifEmpty { CctvForegroundService.DEFAULT_DEVICE_ID }
                prefs.edit().putString("device_id", clean).apply()
                deviceIdInput.setText(clean)
                requestNeededPermissionsAndStart()
            }
        }

        val stopBtn = Button(this).apply {
            text = "Stop Service"
            setBackgroundColor(Color.parseColor("#334155"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20 }
            setOnClickListener {
                stopService(Intent(this@MainActivity, CctvForegroundService::class.java))
                statusText.text = "Status: Stopped"
            }
        }

        statusText = TextView(this).apply {
            text = "Status: Ready • Node: $savedId"
            textSize = 14f
            setTextColor(Color.parseColor("#38BDF8"))
            gravity = Gravity.CENTER
            setPadding(0, 40, 0, 0)
        }

        root.addView(title)
        root.addView(label)
        root.addView(deviceIdInput)
        root.addView(startBtn)
        root.addView(stopBtn)
        root.addView(statusText)
        setContentView(root)
    }

    private fun requestNeededPermissionsAndStart() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startCctvService()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startCctvService() {
        val intent = Intent(this, CctvForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        val id = deviceIdInput.text.toString().ifBlank { CctvForegroundService.DEFAULT_DEVICE_ID }
        statusText.text = "Status: Running • Node: $id"
    }
}
