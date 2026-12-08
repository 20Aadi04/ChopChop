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
import kotlin.math.abs

/**
 * Detects a "chop chop": a quick burst of strong to-and-fro strokes along one axis
 * (out, back, out, back), followed by stillness. Anything else is ignored:
 *  - single jerks or lifting the phone (not enough alternating strokes)
 *  - walking / running / long shaking (too many strokes, or never goes quiet)
 *  - motion spread over several axes (not a straight chop)
 */
class ChopService : Service(), SensorEventListener {

    companion object {
        @Volatile var running = false

        // Tune these if chops are missed or trigger too easily.
        private const val PEAK_THRESHOLD = 10f     // m/s^2 per stroke. Higher = harder chop needed
        private const val MIN_PEAK_GAP_MS = 70L    // ignore sensor ringing right after a stroke
        private const val END_QUIET_MS = 400L      // stillness that ends a gesture
        private const val MAX_GESTURE_MS = 1800L   // longer than this = shaking, not a chop chop
        private const val MIN_STROKES = 4          // out, back, out, back
        private const val MAX_STROKES = 6          // more than this = shaking / running
        private const val AXIS_SHARE = 0.7f        // share of strokes that must be on one axis
        private const val COOLDOWN_MS = 800L       // pause after toggling
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var cameraManager: CameraManager
    private var torchId: String? = null
    private var torchOn = false

    private val gravity = FloatArray(3)

    // Current gesture state
    private var active = false
    private var needQuiet = false                   // set after a rejected gesture
    private val strokes = IntArray(3)               // alternating strokes counted per axis
    private val lastSign = IntArray(3)
    private val lastStrokeAt = LongArray(3)
    private var gestureStart = 0L
    private var lastAnyStroke = 0L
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
        val now = SystemClock.elapsedRealtime()

        // Remove gravity with a low-pass filter, leaving only sudden motion.
        val a = 0.9f
        for (i in 0..2) {
            gravity[i] = a * gravity[i] + (1 - a) * e.values[i]
            val lin = e.values[i] - gravity[i]
            if (abs(lin) < PEAK_THRESHOLD) continue

            if (needQuiet) {            // still shaking after a rejected gesture: keep waiting
                lastAnyStroke = now
                continue
            }
            if (!active) startGesture(now)

            val sign = if (lin > 0) 1 else -1
            // Count a stroke only when the direction flips (to and fro), not repeated samples.
            if (sign != lastSign[i] && (lastSign[i] == 0 || now - lastStrokeAt[i] >= MIN_PEAK_GAP_MS)) {
                strokes[i]++
                lastSign[i] = sign
                lastStrokeAt[i] = now
                lastAnyStroke = now
            }
        }

        if (needQuiet && now - lastAnyStroke > END_QUIET_MS) needQuiet = false

        if (active) {
            when {
                // Went on too long: this is shaking or running, so ignore until it calms down.
                now - gestureStart > MAX_GESTURE_MS -> { active = false; needQuiet = true; lastAnyStroke = now }
                // Motion has stopped: judge what we just saw.
                now - lastAnyStroke > END_QUIET_MS -> { active = false; evaluate(now) }
            }
        }
    }

    private fun startGesture(now: Long) {
        active = true
        gestureStart = now
        lastAnyStroke = now
        for (i in 0..2) { strokes[i] = 0; lastSign[i] = 0; lastStrokeAt[i] = 0L }
    }

    private fun evaluate(now: Long) {
        val total = strokes.sum()
        val dominant = strokes.max()
        val isChopChop = dominant in MIN_STROKES..MAX_STROKES &&
            dominant >= total * AXIS_SHARE

        if (isChopChop && now >= cooldownUntil) {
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
