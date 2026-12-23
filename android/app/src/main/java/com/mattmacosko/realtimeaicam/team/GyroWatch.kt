package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * The phone's turning speed from the gyroscope, at QUALITY only (the iPhone reads CoreMotion's gyro the same way):
 * under 0.35 rad/s the phone is held steady (a thing in the middle counts on its first check), over 1.2 rad/s it
 * is a quick turn (a new view for the name check). Off at FAST and BASIC; no gyro on the phone = never "steady".
 */
class GyroWatch(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    @Volatile private var on = false
    @Volatile private var rate: Double? = null
    @Volatile private var at = 0L

    /** The latest turning speed in rad/s, or null when off, missing, or the last reading is over half a second old. */
    val rotationRate: Double?
        get() = rate?.takeIf { on && SystemClock.elapsedRealtime() - at < 500 }

    @Synchronized
    fun setOn(want: Boolean) {
        if (want == on || sensor == null || manager == null) return
        on = want
        if (want) manager.registerListener(this, sensor, 50_000) else { manager.unregisterListener(this); rate = null }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        rate = sqrt(x * x + y * y + z * z)
        at = SystemClock.elapsedRealtime()
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
}
