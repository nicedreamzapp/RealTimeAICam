package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * The phone's turning from the gyroscope while the team runs: the speed now (over 1.2 rad/s is a quick turn, a new
 * view for the name check) and how far it has turned in all since it started ([turn], radians), so a slow pan of
 * about 17 degrees since a name was given sends the name to be checked again (TeamPace.SLOW_PAN). No gyro on the
 * phone: both are null and only the frame's look notices a new view.
 */
class GyroWatch(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    @Volatile private var on = false
    @Volatile private var rate: Double? = null
    @Volatile private var at = 0L
    @Volatile private var total = 0.0
    private var lastEventNs = 0L

    /** How far the phone has turned in all since the watch started, in radians; null when off or no gyro. */
    val turn: Double? get() = if (on) total else null

    /** The latest turning speed in rad/s, or null when off, missing, or the last reading is over half a second old. */
    val rotationRate: Double?
        get() = rate?.takeIf { on && SystemClock.elapsedRealtime() - at < 500 }

    @Synchronized
    fun setOn(want: Boolean) {
        if (want == on || sensor == null || manager == null) return
        on = want
        if (want) { lastEventNs = 0L; manager.registerListener(this, sensor, 20_000) } else { manager.unregisterListener(this); rate = null }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        val r = sqrt(x * x + y * y + z * z)
        rate = r
        at = SystemClock.elapsedRealtime()
        // Integrate the turning speed; a gap over half a second (sensor paused) is not counted.
        if (lastEventNs != 0L) { val dt = (e.timestamp - lastEventNs) / 1e9; if (dt in 0.0..0.5) total += r * dt }
        lastEventNs = e.timestamp
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
}
