package com.mattmacosko.realtimeaicam.team

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.mattmacosko.realtimeaicam.detection.DetectorConfig
import com.mattmacosko.realtimeaicam.detection.LetterboxInfo
import com.mattmacosko.realtimeaicam.detection.YoloDetector
import com.mattmacosko.realtimeaicam.narrator.ModelPicker
import com.mattmacosko.realtimeaicam.narrator.NarratorEngine
import com.mattmacosko.realtimeaicam.narrator.PhotoKind
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** What the phone is doing right now, for the self-test's fair-moment check and the live level watch. */
object PhoneState {
    fun thermal(context: Context): Thermal {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Thermal.NOMINAL
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return Thermal.NOMINAL
        return Thermal.fromAndroidStatus(pm.currentThermalStatus)
    }

    fun powerSave(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true

    /** The app is on screen (not in the background). */
    fun foreground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    fun totalMemory(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
    }
}

/**
 * The silent self-test (Matt 12/19), Android port of the iPhone's PhoneSelfTest.swift: the first time Object
 * Detection could use the team, and again after an app or Android update, time this phone and pick its PhoneLevel.
 * A few seconds; nothing on screen. It never looks up the phone's model name.
 *
 * 1. The 601: the bundled speed-check photo as a camera-sized frame, through the same letterbox and model the
 *    camera uses, a few times; frames a second from the median.
 * 2. The describer: "what's this?" on a crop of the same photo (the display case), only when a vision model is
 *    already on the phone; the first answer warms it up, the second is timed by the engine's own clock.
 * 3. The outliner (YOLOE): only when 1 and 2 say QUALITY. It is not in the app; this is its first QUALITY need, so
 *    it is asked for here (OutlinerModel, unmetered Wi-Fi only) and timed the moment it arrives (checkOutliner): one warm frame
 *    over 250 ms caps the phone at FAST.
 * The result is stored and written to the team log.
 */
object PhoneSelfTest {
    private const val PREFS = "rtcam_team"
    private const val KEY = "phoneSelfTest"
    /** The display case with the statue in speedcheck.jpg (top-left normalised), the iPhone's crop. */
    val CROP = Box(0.64, 0.25, 0.32, 0.70)
    private const val SPOTTER_RUNS = 8
    private const val PHOTO = "speedcheck.jpg"

    /** Once per launch; a test skipped as unfair is tried again a minute later the same launch (12/23 review). */
    private val gate = SelfTestGate()
    /**
     * True while the 601 is being timed on the bundled photo: the live 601 pauses for those few hundred ms, so the
     * test times this phone's 601, not half of it shared with the camera's (12/23 review: capable phones measured
     * under 20 fps and stored BASIC).
     */
    @Volatile var timingSpotter = false
        private set
    @Volatile private var outlinerCheckedThisLaunch = false
    /** Debug builds: measure again now even if nothing changed (adb `-e phoneSelfTestAgain 1`). */
    @Volatile var measureAgain = false

    fun appVersion(context: Context): String = try {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        "${p.versionName} ($code)"
    } catch (t: Throwable) { "?" }

    /** Changes with every Android update, security patches included. */
    val osVersion: String get() = "${Build.VERSION.RELEASE} ${Build.VERSION.INCREMENTAL}"

    fun stored(context: Context): PhoneSelfTestResult? =
        PhoneSelfTestResult.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    private fun store(context: Context, r: PhoneSelfTestResult) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, r.encode()).apply()

    fun describerAvailable(context: Context): Boolean {
        val e = NarratorEngine.get(context)
        return e.isSupportedPhone && e.hasAnyModel()
    }

    /**
     * Called by the camera each time Object Detection could use the team (every few seconds); does something only
     * the first time per launch. A still-good stored result is used at once; otherwise the team stays off while the
     * phone is measured in the background. Never at app launch.
     */
    fun startIfNeeded(context: Context, config: DetectorConfig) {
        if (!gate.tryStart(SystemClock.elapsedRealtime() / 1000.0)) return
        val app = context.applicationContext
        // Everything from here reads the disk (the stored result, whether a model is on the phone, which can mean
        // copying it out of the APK the first time): never on the camera thread (12/23 review).
        Thread({ startOffCamera(app, config) }, "phone-self-test").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    private fun startOffCamera(app: Context, config: DetectorConfig) {
        PhoneLevels.forcedLevel?.let { TeamLog.log("event" to "phone_level", "level" to it.raw, "source" to "forced (adb phoneLevel)") }
        val saved = stored(app)
        val old = if (measureAgain) null else saved
        if (old != null && !PhoneLevelRules.needsTest(old, appVersion(app), osVersion, describerAvailable(app))) {
            PhoneLevels.adopt(old)
            log(old, "stored")
            if (old.level == PhoneLevel.QUALITY && old.outlinerMs == null) checkOutlinerAsync(app)
            return
        }
        PhoneLevels.setTesting(true)
        val result = try { measure(app, config) } catch (t: Throwable) { Log.w("PhoneSelfTest", "failed", t); null }
        if (result != null) PhoneLevels.adopt(result) else if (saved != null) PhoneLevels.adopt(saved)
        PhoneLevels.setTesting(false)
        if (result == null) gate.skipped(SystemClock.elapsedRealtime() / 1000.0)   // try again in a minute
        if (result?.level == PhoneLevel.QUALITY && result.outlinerMs == null) {
            // The outliner's first QUALITY need: fetch it, time it when it lands.
            OutlinerModel.requestForQuality(app, PhoneSelfTest) { checkOutliner(app) }
            checkOutliner(app)   // already downloaded before (a re-test after an update)
        }
    }

    private fun fairMoment(context: Context): Boolean =
        PhoneLevelRules.canTest(PhoneState.thermal(context), PhoneState.powerSave(context), PhoneState.foreground())

    private fun skipped(context: Context, why: String): PhoneSelfTestResult? {
        TeamLog.log("event" to "phone_self_test_skipped", "why" to why, "thermal" to PhoneState.thermal(context).name,
            "power_save" to PhoneState.powerSave(context))
        return null
    }

    /** Measures and, when the result is worth keeping, stores it. Null when the moment was not fair. */
    private fun measure(context: Context, config: DetectorConfig): PhoneSelfTestResult? {
        if (!fairMoment(context)) return skipped(context, "not a fair moment")
        val started = SystemClock.elapsedRealtime()
        val fps = measureSpotter(context, config) ?: 0.0
        var describer: Triple<Double, String, Double>? = null
        if (describerAvailable(context)) {
            when (val d = measureDescriber(context)) {
                is DescriberTiming.Busy -> return skipped(context, "describer busy")
                is DescriberTiming.None -> {}
                is DescriberTiming.Timed -> describer = Triple(d.seconds, d.level, d.load)
            }
        }
        var outlinerMs: Double? = null
        if (PhoneLevelRules.level(fps, describer?.first) == PhoneLevel.QUALITY) outlinerMs = measureOutliner(context)
        if (!fairMoment(context)) return skipped(context, "not a fair moment by the end")
        val result = PhoneSelfTestResult(
            level = PhoneLevelRules.level(fps, describer?.first, outlinerMs),
            spotterFps = PhoneSelfTestResult.round(fps, 1),
            describerSeconds = describer?.let { PhoneSelfTestResult.round(it.first, 2) },
            describerLevel = describer?.second,
            describerLoadSeconds = describer?.let { PhoneSelfTestResult.round(it.third, 2) },
            outlinerMs = outlinerMs?.let { Math.round(it).toDouble() },
            appVersion = appVersion(context), osVersion = osVersion, date = System.currentTimeMillis(),
        )
        val save = PhoneLevelRules.shouldSave(result)
        if (save) store(context, result)
        log(result, if (save) "self-test" else "self-test (this session only, measured again next launch)",
            (SystemClock.elapsedRealtime() - started) / 1000.0, PhoneState.totalMemory(context))
        return result
    }

    /** The outliner just arrived (or was already here): time one warm frame for a stored QUALITY result that has none. */
    fun checkOutliner(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            if (outlinerCheckedThisLaunch) return
            val s = stored(app) ?: return
            if (s.level != PhoneLevel.QUALITY || s.outlinerMs != null || OutlinerModel.installedFile(app) == null) return
            outlinerCheckedThisLaunch = true
        }
        val s = stored(app) ?: return
        val ms = measureOutliner(app) ?: return
        val updated = s.copy(outlinerMs = Math.round(ms).toDouble(), level = PhoneLevelRules.level(s.spotterFps, s.describerSeconds, ms))
        store(app, updated)
        PhoneLevels.adopt(updated)
        log(updated, "outliner timed")
    }

    private fun checkOutlinerAsync(context: Context) {
        if (OutlinerModel.installedFile(context) == null) return
        Thread({ checkOutliner(context) }, "outliner-time").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun log(r: PhoneSelfTestResult, source: String, tookSeconds: Double? = null, totalMem: Long? = null) {
        TeamLog.log("event" to "phone_level", "level" to r.level.raw, "source" to source, "spotter_fps" to r.spotterFps,
            "describer_s" to r.describerSeconds, "describer_level" to r.describerLevel,
            "describer_load_s" to r.describerLoadSeconds, "outliner_ms" to r.outlinerMs,
            "app" to r.appVersion, "os" to r.osVersion, "forced" to PhoneLevels.forcedLevel?.raw,
            "test_s" to tookSeconds, "ram_gb" to totalMem?.let { PhoneSelfTestResult.round(it / 1e9, 1) })
    }

    // ---- The pictures ----

    private fun photo(context: Context): Bitmap? = try {
        context.assets.open(PHOTO).use { BitmapFactory.decodeStream(it) }
    } catch (t: Throwable) { null }

    /** The photo stretched onto an upright 480 x 640 frame, the camera's analysis size in portrait. */
    private fun cameraSizedFrame(photo: Bitmap): Bitmap = Bitmap.createScaledBitmap(photo, 480, 640, true)

    // ---- The 601 ----

    /** Frames a second of the 601 on the bundled photo (letterbox + model, as the camera runs it), or null. */
    fun measureSpotter(context: Context, config: DetectorConfig): Double? {
        val photo = photo(context) ?: return null
        val frame = cameraSizedFrame(photo)
        val detector = try { YoloDetector.create(context, config) } catch (t: Throwable) { return null }
        try {
            val lb = Bitmap.createBitmap(detector.inputWidth, detector.inputHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(lb)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val times = ArrayList<Double>()
            timingSpotter = true
            Thread.sleep(150)   // let a live 601 pass already running finish
            for (i in 0..SPOTTER_RUNS) {   // the first run warms the model up and is not counted
                val t = SystemClock.elapsedRealtimeNanos()
                canvas.drawColor(Color.BLACK)
                val scale = min(lb.width.toFloat() / frame.width, lb.height.toFloat() / frame.height)
                val padX = (lb.width - frame.width * scale) / 2f; val padY = (lb.height - frame.height * scale) / 2f
                canvas.drawBitmap(frame, Matrix().apply { postScale(scale, scale); postTranslate(padX, padY) }, paint)
                detector.detect(lb, LetterboxInfo(scale, padX, padY, frame.width, frame.height))
                if (i > 0) times.add((SystemClock.elapsedRealtimeNanos() - t) / 1e9)
            }
            val median = times.sorted()[times.size / 2]
            return if (median > 0) 1 / median else null
        } catch (t: Throwable) {
            return null
        } finally {
            timingSpotter = false
            detector.close()
        }
    }

    // ---- The outliner ----

    /** One warm YOLOE frame on the bundled photo as a camera-sized frame, in ms; null when it isn't on the phone. */
    fun measureOutliner(context: Context): Double? {
        val file = OutlinerModel.installedFile(context) ?: return null
        val photo = photo(context) ?: return null
        val outliner = Outliner.load(file) ?: return null
        return try {
            val frame = cameraSizedFrame(photo)
            outliner.timeFrame(frame)
            outliner.timeFrame(frame)
        } finally {
            outliner.close()
        }
    }

    // ---- The describer ----

    sealed class DescriberTiming {
        data class Timed(val seconds: Double, val level: String, val load: Double) : DescriberTiming()
        object None : DescriberTiming()
        object Busy : DescriberTiming()
    }

    /**
     * A warm answer on the bundled crop with the model the team would use, timed by the engine's own clock. Never
     * downloads; never starts beside another answer. The model is let go afterwards. On a phone under ~6 GB whose
     * model won't load this is None, so it stays at BASIC.
     */
    private fun measureDescriber(context: Context): DescriberTiming {
        val photo = photo(context) ?: return DescriberTiming.None
        val x0 = (CROP.x * photo.width).toInt(); val y0 = (CROP.y * photo.height).toInt()
        val w = min(photo.width - x0, (CROP.w * photo.width).toInt()); val h = min(photo.height - y0, (CROP.h * photo.height).toInt())
        var crop = Bitmap.createBitmap(photo, x0, y0, w, h)
        val long = max(crop.width, crop.height)
        if (long > SpotterTeam.CROP_LONG_SIDE) {
            val s = SpotterTeam.CROP_LONG_SIDE.toFloat() / long
            crop = Bitmap.createScaledBitmap(crop, (crop.width * s).toInt(), (crop.height * s).toInt(), true)
        }
        val file = File(context.cacheDir, "self-test-crop.jpg")
        file.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val engine = NarratorEngine.get(context)
        if (engine.answering > 0) return DescriberTiming.Busy
        return try {
            engine.runFor(this) {
                engine.select(engine.loadedLevel ?: ModelPicker.level(context, PhotoKind.SCENE))
                val started = SystemClock.elapsedRealtime()
                val cold = engine.nameObject(file, DescriberAnswer.SYSTEM, DescriberAnswer.QUESTION)
                    ?.takeIf { it.answer.isNotBlank() }   // a blank answer is no timing of a working model
                    ?: return@runFor DescriberTiming.None
                val load = max(0.0, (SystemClock.elapsedRealtime() - started) / 1000.0 - cold.seconds)
                var warm = cold
                if (cold.seconds <= PhoneLevelRules.FAST_MAX_DESCRIBER_SECONDS * 3) {
                    engine.nameObject(file, DescriberAnswer.SYSTEM, DescriberAnswer.QUESTION)?.let { warm = it }
                }
                TeamLog.log("event" to "phone_self_test_answer", "raw" to warm.answer,
                    "cold_s" to PhoneSelfTestResult.round(cold.seconds, 2), "warm_s" to PhoneSelfTestResult.round(warm.seconds, 2))
                DescriberTiming.Timed(warm.seconds, warm.level, load)
            }
        } finally {
            engine.release()
        }
    }
}
