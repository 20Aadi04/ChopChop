package com.example.chopchop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.IBinder
import android.os.SystemClock
import kotlin.math.sqrt

class ChopService : Service(), SensorEventListener {

    companion object {
        @Volatile var running = false

        // Tune these if chops are missed or trigger too easily.
        private const val CHOP_THRESHOLD = 14f      // m/s^2, higher = harder chop needed
        private const val MIN_GAP_MS = 120L         // ignore bounce right after a chop
        private const val MAX_GAP_MS = 700L         // second chop must come within this
        private const val COOLDOWN_MS = 1000L       // pause after toggling
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var cameraManager: CameraManager
    private var torchId: String? = null
    private var torchOn = false

    private val gravity = FloatArray(3)
    private var lastChopAt = 0L
    private var chopCount = 0
    private var cooldownUntil = 0L

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) torchOn = enabled
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true

        val channel = NotificationChannel("chop", "Chop Chop", NotificationManager.IMPORTANCE_MIN)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notification = Notification.Builder(this, "chop")
            .setContentTitle("Chop Chop is active")
            .setContentText("Chop twice to toggle the flashlight")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        cameraManager = getSystemService(CameraManager::class.java)
        torchId = cameraManager.cameraIdList.firstOrNull {
            val c = cameraManager.getCameraCharacteristics(it)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
        cameraManager.registerTorchCallback(torchCallback, null)

        sensorManager = getSystemService(SensorManager::class.java)
        // Wake-up accelerometer keeps delivering events with the screen off.
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME)
    }

    override fun onSensorChanged(e: SensorEvent) {
        // Remove gravity with a simple low-pass filter, leaving only sudden motion.
        val a = 0.9f
        var sum = 0f
        for (i in 0..2) {
            gravity[i] = a * gravity[i] + (1 - a) * e.values[i]
            val lin = e.values[i] - gravity[i]
            sum += lin * lin
        }
        if (sqrt(sum) < CHOP_THRESHOLD) return

        val now = SystemClock.elapsedRealtime()
        if (now < cooldownUntil) return
        val gap = now - lastChopAt
        if (gap < MIN_GAP_MS) return

        chopCount = if (gap <= MAX_GAP_MS) chopCount + 1 else 1
        lastChopAt = now

        if (chopCount >= 2) {
            chopCount = 0
            cooldownUntil = now + COOLDOWN_MS
            torchId?.let { cameraManager.setTorchMode(it, !torchOn) }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        sensorManager.unregisterListener(this)
        cameraManager.unregisterTorchCallback(torchCallback)
        running = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
