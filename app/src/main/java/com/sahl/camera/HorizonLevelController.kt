package com.sahl.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Pure, low-pass filtered horizon & flat-lay tilt model driven by device gravity/accelerometer.
 *
 * - Normal shooting: reports roll deviation [rollDeg] relative to nearest 90° cardinal angle
 *   so landscape & portrait shots both snap cleanly to level (`|rollDeg| <= LEVEL_TOLERANCE_DEG`).
 * - Overhead flat-lay shooting (document scan, tabletop): when phone faces straight down/up
 *   (`abs(z) / mag >= 0.90f`), switches to [isOverhead] mode and reports normalized (dx, dy)
 *   target offsets so two concentric circles align when perfectly flat.
 */
data class LevelReading(
    val rollDeg: Float = 0f,
    val isLevel: Boolean = false,
    val isOverhead: Boolean = false,
    val overheadDx: Float = 0f,
    val overheadDy: Float = 0f,
    val isOverheadLevel: Boolean = false
)

object LevelMath {
    const val LEVEL_TOLERANCE_DEG = 1.5f
    const val OVERHEAD_FLAT_THRESHOLD = 0.045f

    fun computeReading(gx: Float, gy: Float, gz: Float): LevelReading {
        val mag = sqrt(gx * gx + gy * gy + gz * gz)
        if (mag < 0.5f) return LevelReading()
        val nx = gx / mag
        val ny = gy / mag
        val nz = gz / mag

        // Overhead flat-lay detection: > ~64° tilt from vertical (|nz| >= 0.90)
        if (abs(nz) >= 0.90f) {
            val dx = (-nx).coerceIn(-0.45f, 0.45f)
            val dy = ny.coerceIn(-0.45f, 0.45f)
            val dist = sqrt(dx * dx + dy * dy)
            val flat = dist <= OVERHEAD_FLAT_THRESHOLD
            return LevelReading(
                rollDeg = 0f,
                isLevel = flat,
                isOverhead = true,
                overheadDx = dx,
                overheadDy = dy,
                isOverheadLevel = flat
            )
        }

        // Standard roll relative to the nearest cardinal orientation (0, 90, 180, -90)
        val rawDeg = Math.toDegrees(atan2(nx.toDouble(), ny.toDouble())).toFloat()
        val nearestCardinal = when {
            rawDeg in -45f..45f -> 0f
            rawDeg > 45f && rawDeg <= 135f -> 90f
            rawDeg < -45f && rawDeg >= -135f -> -90f
            rawDeg > 135f -> 180f
            else -> -180f
        }
        var delta = rawDeg - nearestCardinal
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        val level = abs(delta) <= LEVEL_TOLERANCE_DEG
        return LevelReading(
            rollDeg = delta,
            isLevel = level,
            isOverhead = false
        )
    }
}

class HorizonLevelController(
    context: Context,
    private val onReading: (LevelReading) -> Unit,
    private val onSnappedLevel: () -> Unit = {}
) : SensorEventListener {
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var active = false
    private var fx = 0f
    private var fy = 0f
    private var fz = 0f
    private var initialized = false
    private var wasLevel = false

    fun start() {
        if (active || sensor == null || sensorManager == null) return
        active = true
        initialized = false
        wasLevel = false
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        if (!active) return
        active = false
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        if (!initialized) {
            fx = x; fy = y; fz = z
            initialized = true
        } else {
            val alpha = 0.20f
            fx += alpha * (x - fx)
            fy += alpha * (y - fy)
            fz += alpha * (z - fz)
        }
        val reading = LevelMath.computeReading(fx, fy, fz)
        if (reading.isLevel && !wasLevel) {
            onSnappedLevel()
        }
        wasLevel = reading.isLevel
        onReading(reading)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
