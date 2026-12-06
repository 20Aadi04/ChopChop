package com.example.chopchop

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var button: Button
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        status = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        button = Button(this).apply { setOnClickListener { toggle() } }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(status)
            addView(button)
        })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun toggle() {
        val intent = Intent(this, ChopService::class.java)
        if (ChopService.running) {
            stopService(intent)
            ChopService.running = false
            refresh()
        } else {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
            startForegroundService(intent)
            ChopService.running = true
            refresh()
        }
    }

    private fun refresh() {
        if (ChopService.running) {
            status.text = "Chop Chop is ON\nChop your phone twice to toggle the flashlight."
            button.text = "Turn off"
        } else {
            status.text = "Chop Chop is OFF"
            button.text = "Turn on"
        }
    }
}
