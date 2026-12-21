package com.sentinelcam.cctv

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class AlertActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        renderContent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderContent(intent)
    }

    private fun renderContent(intent: Intent) {
        val isAlarm = intent.getBooleanExtra("is_alarm", false)
        val title = intent.getStringExtra("title") ?: if (isAlarm) "SECURITY ALARM" else "MESSAGE"
        val message = intent.getStringExtra("message") ?: ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            setBackgroundColor(if (isAlarm) Color.parseColor("#7F1D1D") else Color.parseColor("#0F172A"))
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val msgView = TextView(this).apply {
            text = message
            textSize = 20f
            setTextColor(Color.parseColor("#F1F5F9"))
            gravity = Gravity.CENTER
            setPadding(0, 36, 0, 64)
        }

        val dismissBtn = Button(this).apply {
            text = if (isAlarm) "SILENCE ALARM" else "DISMISS"
            setBackgroundColor(if (isAlarm) Color.parseColor("#EF4444") else Color.parseColor("#06B6D4"))
            setTextColor(Color.WHITE)
            setPadding(48, 28, 48, 28)
            setOnClickListener {
                if (isAlarm) {
                    val stopIntent = Intent(this@AlertActivity, CctvForegroundService::class.java).apply {
                        action = CctvForegroundService.ACTION_STOP_ALARM
                    }
                    startService(stopIntent)
                }
                finish()
            }
        }

        root.addView(titleView)
        root.addView(msgView)
        root.addView(dismissBtn)
        setContentView(root)
    }
}
