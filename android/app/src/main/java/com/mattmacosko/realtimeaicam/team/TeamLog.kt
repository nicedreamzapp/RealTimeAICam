package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Test builds only (debuggable): what the team did, for on-phone testing, one JSON line per event in
 * filesDir/team/log.jsonl (pull with `adb shell run-as com.mattmacosko.realtimeaicam.test cat files/team/log.jsonl`),
 * capped at 5 MB with one older file kept. Also mirrored to logcat under the tag "RtcamTeam".
 * Store builds keep nothing. Same events as the iPhone's TeamLog.
 */
object TeamLog {
    private const val TAG = "RtcamTeam"
    private const val MAX_BYTES = 5_000_000L
    @Volatile private var folder: File? = null
    private val start = SystemClock.elapsedRealtime()
    private val lock = Any()

    fun init(context: Context) {
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        folder = if (debuggable) File(context.filesDir, "team") else null
    }

    val enabled: Boolean get() = folder != null

    fun log(vararg pairs: Pair<String, Any?>) {
        val dir = folder ?: return
        val o = JSONObject()
        for ((k, v) in pairs) o.put(k, when (v) {
            null -> JSONObject.NULL
            is List<*> -> JSONArray(v.map { if (it is List<*>) JSONArray(it) else it })
            else -> v
        })
        o.put("t", (SystemClock.elapsedRealtime() - start) / 1000.0)
        val line = o.toString()
        Log.i(TAG, line)
        synchronized(lock) {
            try {
                dir.mkdirs()
                val f = File(dir, "log.jsonl")
                if (f.length() > MAX_BYTES) {
                    val old = File(dir, "log.1.jsonl")
                    old.delete()
                    f.renameTo(old)
                }
                f.appendText(line + "\n")
            } catch (t: Throwable) {
                Log.w(TAG, "log write failed", t)
            }
        }
    }

    fun box(r: Box): List<Double> = listOf(r.x, r.y, r.w, r.h).map { Math.round(it * 1000) / 1000.0 }
}
