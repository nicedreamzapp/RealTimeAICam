package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * Where the phone points and how fast it turns, while the team runs (the iPhone reads CoreMotion the same way):
 * [heading] from the game rotation vector (gyro + accelerometer, no compass), so a slow pan of about 17 degrees since
 * a name was given sends the name to be checked again (TeamPace.SLOW_PAN), and [rotationRate] from the gyroscope,
 * over 1.2 rad/s being a quick turn (a new view). A phone without the sensors: both null, and only the frame's look
 * notices a new view.
 */
class GyroWatch(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyro = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val attitude = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    @Volatile private var on = false
    @Volatile private var rate: Double? = null
    @Volatile private var rateAt = 0L
    @Volatile private var pointing: Heading? = null
    @Volatile private var pointingAt = 0L

    /** The turning speed now in rad/s, or null when off, missing, or the last reading is over half a second old. */
    val rotationRate: Double?
        get() = rate?.takeIf { on && SystemClock.elapsedRealtime() - rateAt < 500 }

    /** Where the phone points now, or null when off, missing, or stale. */
    val heading: Heading?
        get() = pointing?.takeIf { on && SystemClock.elapsedRealtime() - pointingAt < 500 }

    @Synchronized
    fun setOn(want: Boolean) {
        if (want == on || manager == null || (gyro == null && attitude == null)) return
        on = want
        if (want) {
            gyro?.let { manager.registerListener(this, it, 20_000) }
            attitude?.let { manager.registerListener(this, it, 20_000) }
        } else {
            manager.unregisterListener(this)
            rate = null; pointing = null
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        when (e.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                rate = sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble())
                rateAt = SystemClock.elapsedRealtime()
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val q = FloatArray(4)
                SensorManager.getQuaternionFromVector(q, v)   // w, x, y, z
                pointing = Heading(q[1].toDouble(), q[2].toDouble(), q[3].toDouble(), q[0].toDouble())
                pointingAt = SystemClock.elapsedRealtime()
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
}
