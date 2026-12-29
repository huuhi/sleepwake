package com.huhu.sleepwake

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlin.math.abs
import kotlin.math.sqrt

data class MotionWindow(val samples: Int, val stdDev: Float, val maxStep: Float) {
    val moved: Boolean get() = stdDev > STD_THRESHOLD || maxStep > STEP_THRESHOLD

    companion object {
        const val STD_THRESHOLD = 0.12f
        const val STEP_THRESHOLD = 0.50f
    }
}

/**
 * Watches the phone accelerometer while the screen is off. A phone lying still on a nightstand or
 * mattress has a magnitude close to 9.81 with tiny variation; turning over or picking it up creates
 * a clear spike. No permission is needed for the accelerometer.
 */
class PhoneSleepDetector(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val thread = HandlerThread("SleepWakeSensor").apply { start() }
    private val handler = Handler(thread.looper)

    val available: Boolean get() = sensor != null

    private var sum = 0.0
    private var sumSq = 0.0
    private var count = 0
    private var maxStep = 0f
    private var lastMagnitude: Float? = null

    fun start() {
        val s = sensor ?: return
        sensorManager?.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, handler)
    }

    fun stop() {
        runCatching { sensorManager?.unregisterListener(this) }
        runCatching { thread.quitSafely() }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val magnitude = sqrt(x * x + y * y + z * z)
        val prev = lastMagnitude
        if (prev != null) {
            val step = abs(magnitude - prev)
            if (step > maxStep) maxStep = step
        }
        lastMagnitude = magnitude
        synchronized(this) {
            sum += magnitude
            sumSq += magnitude * magnitude
            count++
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Returns the statistics since the previous call and starts a fresh window. */
    fun drain(): MotionWindow {
        var n = 0
        var mean = 0.0
        var variance = 0.0
        var step = 0f
        synchronized(this) {
            n = count
            mean = if (n > 0) sum / n else 0.0
            variance = if (n > 0) (sumSq / n - mean * mean).coerceAtLeast(0.0) else 0.0
            step = maxStep
            sum = 0.0
            sumSq = 0.0
            count = 0
            maxStep = 0f
        }
        return MotionWindow(n, sqrt(variance).toFloat(), step)
    }
}
