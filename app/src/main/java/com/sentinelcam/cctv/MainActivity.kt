package com.sentinelcam.cctv

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var nodeText: TextView
    private lateinit var statusText: TextView

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startCctvService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")

        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        val savedId = prefs.getString("device_id", CctvForegroundService.DEFAULT_DEVICE_ID)
            ?: CctvForegroundService.DEFAULT_DEVICE_ID

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            setBackgroundColor(Color.parseColor("#070B12"))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(56, 64, 56, 64)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = 36f
                setStroke(2, Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val badge = TextView(this).apply {
            text = "F."
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B101B"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#E11D48"))
            }
            layoutParams = LinearLayout.LayoutParams(140, 140).apply {
                bottomMargin = 32
            }
        }

        val title = TextView(this).apply {
            text = "FABSTECH CAM"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "SECURITY OPERATIONS"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            letterSpacing = 0.2f
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 40)
        }

        nodeText = TextView(this).apply {
            text = "NODE: ${savedId.uppercase()}"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#22D3EE"))
            gravity = Gravity.CENTER
            setPadding(24, 16, 24, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0A0F1A"))
                cornerRadius = 18f
                setStroke(1, Color.parseColor("#1E293B"))
            }
        }

        statusText = TextView(this).apply {
            text = "● Managed remotely via Web Console"
            textSize = 13f
            setTextColor(Color.parseColor("#10B981"))
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 0)
        }

        card.addView(badge)
        card.addView(title)
        card.addView(subtitle)
        card.addView(nodeText)
        card.addView(statusText)
        root.addView(card)
        setContentView(root)

        requestNeededPermissionsAndStart()
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("sentinel_prefs_v2", Context.MODE_PRIVATE)
        val savedId = prefs.getString("device_id", CctvForegroundService.DEFAULT_DEVICE_ID)
            ?: CctvForegroundService.DEFAULT_DEVICE_ID
        nodeText.text = "NODE: ${savedId.uppercase()}"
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
        statusText.text = "● Service Active • Remote Control Enabled"
    }
}
