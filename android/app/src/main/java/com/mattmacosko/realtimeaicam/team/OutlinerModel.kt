package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Where QUALITY's outliner (YOLOE-26s prompt-free, Ultralytics, AGPL-3.0) comes from on Android. Matt 12/20:
 * "Download on fast phones only". It is never in the app: the first time a phone is at QUALITY and needs it, it
 * comes down once from our own server (the same place and the same manifest pattern as the What's this? levels:
 * ineedhemp.com/models/rtcam/outliner/), each file checked against the manifest's size and SHA-256, a cut-off file
 * resumed from its last byte (about 49 MB). Automatic, so only on unmetered Wi-Fi (or Ethernet), never on cellular
 * data or a metered hotspot (12/23 review: an automatic download must not spend someone's data plan). A failed or
 * not-yet-allowed try waits 30 s, doubling to 30 min. Until it is here the FAST stand-in finds the unknowns. The request carries nothing but the file name.
 */
object OutlinerModel {
    private const val TAG = "OutlinerModel"
    const val REMOTE_BASE = "https://ineedhemp.com/models/rtcam/outliner/"
    const val MODEL_FILE = "yoloe26s_pf.tflite"
    /** After a failed or not-allowed try, wait this long before the next one, doubling to [MAX_RETRY_MS]. */
    private const val FIRST_RETRY_MS = 30_000L
    private const val MAX_RETRY_MS = 30 * 60_000L

    fun folder(context: Context) = File(context.filesDir, "models/outliner")
    private fun staging(context: Context) = File(context.filesDir, "models/outliner.partial")

    @Volatile private var downloading = false
    @Volatile private var lastTry = 0L
    @Volatile private var failuresInARow = 0
    /** One callback per owner (a team, the self-test), removed when the owner stops (12/23 review). */
    private val listeners = ReadyCallbacks()

    /** The model file, when every file in the manifest is here at its size. */
    fun installedFile(context: Context): File? {
        val dir = folder(context)
        val manifest = File(dir, "manifest.json")
        if (!manifest.isFile) return null
        val files = try { parse(manifest.readText()) } catch (t: Throwable) { return null }
        if (files.isEmpty() || !files.all { File(dir, it.name).length() == it.size }) return null
        return File(dir, MODEL_FILE).takeIf { it.isFile }
    }

    /** On unmetered Wi-Fi or Ethernet with internet. */
    private fun allowed(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    private fun retryWaitMs() = if (failuresInARow == 0) 0L else minOf(MAX_RETRY_MS, FIRST_RETRY_MS shl minOf(16, failuresInARow - 1))

    /** A download is running, or the last try is still inside its back-off: asking now would do nothing. */
    val isWaiting: Boolean
        get() = synchronized(this) {
            downloading || (lastTry != 0L && SystemClock.elapsedRealtime() - lastTry < retryWaitMs())
        }

    /** [owner] stopped: its ready-callback is dropped (it must not keep a stopped team alive). */
    fun cancel(owner: Any) = listeners.remove(owner)

    /**
     * The phone is at QUALITY and wants the outliner: start the download if it isn't here, isn't already coming
     * and the last try wasn't just now. [whenReady] runs (on the download thread) once it is in place; one per
     * [owner], replaced by a later ask, dropped by [cancel].
     */
    fun requestForQuality(context: Context, owner: Any, whenReady: (() -> Unit)? = null) {
        val app = context.applicationContext
        if (installedFile(app) != null) return
        synchronized(this) {
            if (whenReady != null) listeners.put(owner, whenReady)
            if (downloading) return
            val now = SystemClock.elapsedRealtime()
            if (lastTry != 0L && now - lastTry < retryWaitMs()) return
            lastTry = now
            if (!allowed(app)) {
                failuresInARow++
                TeamLog.log("event" to "outliner_download", "state" to "waiting for unmetered wifi")
                return
            }
            downloading = true
        }
        Thread({
            val t0 = SystemClock.elapsedRealtime()
            val ok = try { fetch(app); true } catch (t: Throwable) { Log.w(TAG, "outliner download failed", t); false }
            val done: List<() -> Unit>
            synchronized(this) {
                downloading = false
                failuresInARow = if (ok) 0 else failuresInARow + 1
                done = if (ok) listeners.drain() else emptyList()
            }
            TeamLog.log("event" to "outliner_download", "state" to if (ok) "ready" else "failed",
                "s" to (SystemClock.elapsedRealtime() - t0) / 1000.0)
            done.forEach { runCatching(it) }
        }, "outliner-download").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private data class Entry(val name: String, val size: Long, val sha256: String?)

    private fun parse(text: String): List<Entry> {
        val arr = JSONObject(text).getJSONArray("files")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(o.getString("name"), o.getLong("size"), o.optString("sha256").takeIf { it.isNotEmpty() })
        }
    }

    private fun fetch(context: Context) {
        val staging = staging(context).apply { mkdirs() }
        val manifestText = get(URL(REMOTE_BASE + "manifest.json"))
        val files = parse(manifestText)
        if (files.none { it.name == MODEL_FILE }) throw IOException("the outliner list on the server has no model")
        for (f in files) {
            if (f.name.contains('/') || f.name.startsWith(".")) throw IOException("bad file name ${f.name}")
            val dst = File(staging, f.name)
            if (dst.length() > f.size) dst.delete()
            if (dst.length() < f.size) download(URL(REMOTE_BASE + f.name), dst, f.size)
        }
        for (f in files) {
            val file = File(staging, f.name)
            if (file.length() != f.size) throw IOException("${f.name} came down the wrong size")
            if (f.sha256 != null && sha256(file) != f.sha256.lowercase()) {
                file.delete()   // a bad file must not be trusted next time
                throw IOException("${f.name} failed its integrity check")
            }
        }
        File(staging, "manifest.json").writeText(manifestText)
        val final = folder(context)
        final.deleteRecursively()
        if (!staging.renameTo(final)) throw IOException("could not move the outliner into place")
    }

    private fun get(url: URL): String {
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        try {
            if (c.responseCode !in 200..299) throw IOException("the server answered ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    private fun download(url: URL, dst: File, size: Long) {
        val have = dst.length()
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
        try {
            val code = c.responseCode
            if (code != 200 && code != 206) throw IOException("the server answered $code for ${dst.name}")
            val append = code == 206
            var got = if (append) have else 0L
            FileOutputStream(dst, append).use { out ->
                c.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                    }
                }
            }
            if (got < size) throw IOException("${dst.name} stopped early; it picks up from here next time")
        } finally { c.disconnect() }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
