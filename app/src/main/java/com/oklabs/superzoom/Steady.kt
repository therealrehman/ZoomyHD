package com.oklabs.superzoom

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.sqrt

/** Gyroscope-based steadiness. Arm an action; it fires once the phone has been still for ~0.6 s. */
class Steady(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val available: Boolean = gyro != null
    var motion by mutableFloatStateOf(0f); private set   // rad/s, smoothed
    @Volatile var armed: (() -> Unit)? = null
    private var ema = 0f
    private var steadySince = 0L

    fun isSteady(): Boolean = motion < THRESH

    fun start() { gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    fun stop() { sm.unregisterListener(this); steadySince = 0L }

    override fun onSensorChanged(e: SensorEvent) {
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        ema = 0.8f * ema + 0.2f * m
        motion = ema
        val now = System.currentTimeMillis()
        if (ema < THRESH) {
            if (steadySince == 0L) steadySince = now
            else if (now - steadySince > 600L) {
                val a = armed
                if (a != null) { armed = null; steadySince = 0L; a() }
            }
        } else steadySince = 0L
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

    companion object { const val THRESH = 0.04f }
}
