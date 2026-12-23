package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.mattmacosko.realtimeaicam.detection.Detection
import com.mattmacosko.realtimeaicam.detection.DetectionSource
import com.mattmacosko.realtimeaicam.narrator.ModelPicker
import com.mattmacosko.realtimeaicam.narrator.NarratorEngine
import com.mattmacosko.realtimeaicam.narrator.PhotoKind
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The team in Object Detection (Matt 12/18), Android port of the iPhone's SpotterTeam.swift. The 601 spotter keeps
 * running every frame exactly as before; this runs beside it a few times a second, on its own thread.
 *
 * 1. Things without a name are found: at QUALITY by YOLOE (Outliner + OutlineTrim, the 12/19 photo test's rules);
 *    at FAST, and at QUALITY until the outliner has downloaded and loaded, by the FAST stand-in: the 601's own
 *    "something here, no name it trusts" boxes from the pass it already ran (YoloDetector.lastWeakBoxes). Android
 *    has no built-in saliency like the iPhone's, and this costs no extra model and no download.
 * 2. A thing no 601 box covers, seen on a few checks in a row, becomes an unknown with its own ID.
 * 3. The describer (the What's this? vision model already on the phone) is shown a crop and asked its name. One
 *    question at a time, never twice for the same thing; nearest the middle first at FAST and with the outliner.
 * 4. The name rides on that box and is announced like a 601 object (SpeechAnnouncer). "Unsure" means silence.
 *
 * No vision model, a 32-bit phone, or object names in a language other than English: the team stays out of the way.
 */
class SpotterTeam(
    context: Context,
    private val thermal: () -> Thermal,
    private val checksPerSecond: Double = 3.0,
) {
    companion object {
        private const val TAG = "SpotterTeam"
        /** Outliner frames in a row that gave nothing; at this many it is let go for the session. */
        const val MAX_OUTLINE_FAILURES = 3
        /** Describer gap at QUALITY with the outliner (1.5 s elsewhere): a room has about 5 things to name. */
        const val OUTLINER_MIN_GAP = 0.6
        /**
         * QUALITY pacing (Matt 12/22: "It needs to send the picture to the other model faster"): the gap while the
         * phone is cool (thermal none or light); the heat and fps step-down stay the safety net.
         */
        const val OUTLINER_COOL_GAP = 0.1
        /** The outliner runs at most once per this many of its own frame times (about half the time at QUALITY). */
        const val OUTLINER_DUTY = 2.0
        /** Checks a second at QUALITY (3 at FAST, the iPhone's default). */
        const val QUALITY_CHECKS_PER_SECOND = 5.0
        /** Checks a thing must be seen at QUALITY before it is asked (3 elsewhere) ... */
        const val QUALITY_STABLE_HITS = 2
        /** ... and for a thing in the middle while the phone is steady. */
        const val QUALITY_CENTER_STABLE_HITS = 1
        /** The describer sees the crop at this long side, like the iPhone. */
        const val CROP_LONG_SIDE = 384

        /** Whether the team may run on this phone right now: English object names and a vision model on the phone. */
        fun isAvailable(context: Context, objectNamesLanguage: String): Boolean {
            if (objectNamesLanguage != "en") return false
            val engine = NarratorEngine.get(context)
            return engine.isSupportedPhone && engine.hasAnyModel()
        }

        fun now(): Double = SystemClock.elapsedRealtimeNanos() / 1e9
    }

    private val appContext = context.applicationContext
    /** Called on the team's thread with the team's boxes to draw and announce (unknowns and named ones). */
    @Volatile var onUpdate: ((List<Detection>) -> Unit)? = null

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "rtcam-team").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val describerExecutor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "rtcam-team-describer").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val lock = Any()
    private var running = true
    private var busy = false
    private var lastCheck = 0.0
    private var spotterBoxes: List<Box> = emptyList()
    private val tracker = UnknownTracker()
    private val planner = TeamAskPlanner()
    private var usedDescriber = false
    private var outliner: Outliner? = null
    private var outlinerWanted = false
    private var outlinerLoading = false
    private var outlinerFailed = false
    private var outlinerSeconds: Double? = null
    private var outlinerFrames = 0
    private var outlineFailures = 0
    private var level = PhoneLevel.BASIC
    private var generation = 0
    private val cropFile = File(appContext.cacheDir, "team-crop.jpg")
    /** The whole frame's look at the last check (team thread only), to notice the phone moving. */
    private var lastFrameLook: Fingerprint? = null

    // ---- Inputs ----

    /** The 601's current (tracked) boxes. Any thread. */
    fun setSpotter(detections: List<Detection>) {
        val boxes = detections.filter { it.source == DetectionSource.SPOTTER }.map { it.rect.toBox() }
        synchronized(lock) { spotterBoxes = boxes }
    }

    /**
     * A camera frame, offered by the 601's frame callback right after its pass: the camera's bitmap, its rotation
     * and mirroring (folded in the same way the 601's letterbox does, so both sets of boxes share one space), and
     * the 601's "something, no name" boxes from that same pass. Taken only when a check is due and none is running.
     */
    fun offer(frame: Bitmap, rotationDegrees: Int, mirror: Boolean, weak: List<RectF>) {
        val t = now()
        val gen: Int
        val outliner: Outliner?
        synchronized(lock) {
            val base = 1 / if (level == PhoneLevel.QUALITY) QUALITY_CHECKS_PER_SECOND else checksPerSecond
            val interval = if (this.outliner != null) max(base, OUTLINER_DUTY * (outlinerSeconds ?: 0.0)) else base
            if (!running || busy || t - lastCheck < interval) return
            if (thermal() == Thermal.CRITICAL) return   // rest when very hot
            busy = true
            lastCheck = t
            gen = generation
            outliner = this.outliner
        }
        val weakBoxes = weak.map { it.toBox() }
        try {
            executor.execute {
                try {
                    check(frame, rotationDegrees, mirror, weakBoxes, gen, outliner)
                } catch (e: Throwable) {
                    Log.w(TAG, "check failed", e)
                } finally {
                    synchronized(lock) { busy = false }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            synchronized(lock) { busy = false }
        }
    }

    /** The phone's level now. QUALITY wants the outliner (downloads it the first time); below QUALITY it is let go. */
    fun setLevel(level: PhoneLevel) {
        val load: Boolean
        val release: Outliner?
        var needDownload = false
        synchronized(lock) {
            val want = level == PhoneLevel.QUALITY && running && !outlinerFailed
            this.level = level
            outlinerWanted = want
            val haveFile = want && outliner == null && !outlinerLoading && OutlinerModel.installedFile(appContext) != null
            if (want && outliner == null && !outlinerLoading && !haveFile) needDownload = true
            load = haveFile
            if (load) outlinerLoading = true
            release = if (!want) outliner else null
            if (release != null) { outliner = null; outlinerSeconds = null }
            applyAskPace()
        }
        if (release != null) {
            executor.execute { release.close() }
            TeamLog.log("event" to "outliner_release", "level" to level.raw)
        }
        if (needDownload) {
            OutlinerModel.requestForQuality(appContext) {
                // Here now: the self-test times one frame first (over 250 ms caps the phone at FAST), then load.
                PhoneSelfTest.checkOutliner(appContext)
                setLevel(PhoneLevels.level)
            }
        }
        if (load) loadOutliner()
    }

    /** Center first and the short describer gap only once the outliner is really running. Call under the lock. */
    private fun applyAskPace(steady: Boolean = true) {
        val outlining = outliner != null
        val quality = level == PhoneLevel.QUALITY
        planner.centerOnly = level == PhoneLevel.FAST || outlining
        planner.qualityPacing = quality
        planner.minGap = when {
            outlining && thermal() == Thermal.NOMINAL -> OUTLINER_COOL_GAP
            outlining -> OUTLINER_MIN_GAP
            else -> TeamAskPlanner().minGap
        }
        tracker.stableHits = if (quality) QUALITY_STABLE_HITS else UnknownTracker().stableHits
        tracker.centerStableHits = if (outlining && steady) QUALITY_CENTER_STABLE_HITS else null
    }

    /** The outliner's time a frame in ms while it runs (for the live step down), else null. Any thread. */
    val outlinerMs: Double?
        get() = synchronized(lock) { if (outliner == null) null else outlinerSeconds?.let { it * 1000 } }

    private fun loadOutliner() {
        Thread({
            val started = now()
            val file = OutlinerModel.installedFile(appContext)
            val made = file?.let { Outliner.load(it) }
            val loaded = now()
            // One warm-up frame, camera-sized, so the first live frame isn't timed cold.
            if (made != null) {
                val warm = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
                made.timeFrame(warm)
                warm.recycle()
            }
            val warmS = now() - loaded
            val keep: Boolean
            synchronized(lock) {
                outlinerLoading = false
                keep = made != null && outlinerWanted && running
                if (keep) { outliner = made; outlinerSeconds = null; outlinerFrames = 0; outlineFailures = 0 }
                if (made == null) outlinerFailed = true   // won't load on this phone: the stand-in for the session
                applyAskPace()
            }
            if (!keep) made?.close()
            TeamLog.log("event" to "outliner_load", "ok" to (made != null), "kept" to keep,
                "load_s" to PhoneSelfTestResult.round(loaded - started, 2), "warm_ms" to Math.round(warmS * 1000))
        }, "outliner-load").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Leaving Object Detection or the camera paused: forget every unknown and any answer still on its way. */
    fun reset() {
        synchronized(lock) {
            generation++
            tracker.reset()
            planner.reset()
        }
        onUpdate?.invoke(emptyList())
    }

    fun stop() {
        val old: Outliner?
        synchronized(lock) {
            running = false; outlinerWanted = false
            old = outliner; outliner = null; outlinerSeconds = null
        }
        reset()
        NarratorEngine.get(appContext).stop(this)
        releaseDescriber()
        executor.execute { old?.close() }
        executor.shutdown()
        describerExecutor.shutdown()
    }

    /** Let the vision model go, so it doesn't sit in memory beside the 601. Only if the team used it. */
    fun releaseDescriber() {
        val used = synchronized(lock) { usedDescriber.also { usedDescriber = false } }
        if (!used) return
        Thread({ NarratorEngine.get(appContext).release() }, "team-release").start()
    }

    // ---- One check (team thread) ----

    private fun check(frame: Bitmap, rotationDegrees: Int, mirror: Boolean, weak: List<Box>, gen: Int, outliner: Outliner?) {
        val started = now()
        val upright = upright(frame, rotationDegrees, mirror)
        var outlined: Triple<List<Outline>, Int, Pair<Int, Int>>? = null
        if (outliner != null) {
            val got = outliner.outline(upright)
            if (got != null) {
                outlined = Triple(got.first, got.second, upright.width to upright.height)
                synchronized(lock) { outlineFailures = 0 }
            } else {
                val failures: Int
                val giveUp: Boolean
                synchronized(lock) {
                    outlineFailures++
                    failures = outlineFailures
                    giveUp = failures >= MAX_OUTLINE_FAILURES && this.outliner != null
                    if (giveUp) {
                        this.outliner = null; outlinerSeconds = null; outlinerFailed = true; outlinerWanted = false
                        applyAskPace()
                    }
                }
                if (giveUp) outliner.close()
                TeamLog.log("event" to "outline_failed", "in_a_row" to failures, "gave_up" to giveUp)
                if (!giveUp) return
            }
        }
        val elapsed = now() - started

        // How things look in this frame (names are only reused or kept while the thing still looks the same), and
        // whether the whole picture changed since the last check (the phone moved: forget what just left, check
        // live names again). Computed outside the lock; a few 8 x 8 thumbnails.
        val frameLook = look(upright, Box.UNIT)
        val moved = lastFrameLook?.let { frameLook != null && !it.matches(frameLook, Fingerprint.FRAME_MIN_CORRELATION, Fingerprint.FRAME_MAX_COLOR) } ?: false
        lastFrameLook = frameLook
        val looks = HashMap<Box, Fingerprint?>()
        val lookOf: (Box) -> Fingerprint? = { b -> looks.getOrPut(b) { look(upright, b) } }

        val spotter: List<Box>
        val candidates: List<Box>
        var trimmed: OutlineTrim.Result? = null
        val tracks: List<UnknownTracker.Track>
        val stable: List<UnknownTracker.Track>
        val ask: UnknownTracker.Track?
        synchronized(lock) {
            if (gen != generation) return
            spotter = spotterBoxes
            if (outlined != null) {
                if (this.outliner != null) {
                    // The first live frame is not counted (it can still be slow after the warm-up).
                    outlinerFrames++
                    if (outlinerFrames > 1) outlinerSeconds = outlinerSeconds?.let { it * 0.7 + elapsed * 0.3 } ?: elapsed
                }
                val r = OutlineTrim.run(outlined.first, spotter, outlined.third.first, outlined.third.second)
                r.raw = outlined.second
                trimmed = r
                candidates = r.forDescriber
            } else {
                candidates = TeamGeometry.unknownCandidates(weak, spotter)
            }
            applyAskPace(steady = !moved)   // heat and steadiness change from check to check
            if (moved) tracker.phoneMoved()
            // An unknown the 601 now sits on is the 601's: forget it.
            tracker.drop { TeamGeometry.isKnown(it, spotter) }
            tracker.update(candidates, now(), lookOf)
            tracks = tracker.tracks
            stable = tracker.visible()
            ask = planner.next(now(), tracks) { tracker.isStable(it) }
            if (ask != null) { planner.began(ask.id); tracker.markAsked(ask.id); usedDescriber = true }
        }

        val ms = Math.round(elapsed * 1000)
        trimmed?.let { r ->
            TeamLog.log("event" to "outline", "ms" to ms, "raw" to r.raw, "selected" to r.selected, "low_score" to r.lowScore,
                "merged" to r.merged, "by_601" to r.by601, "too_small" to r.tooSmall, "known_to_601" to r.knownTo601,
                "too_big" to r.tooBig, "for_describer" to r.forDescriber.size,
                "boxes" to r.forDescriber.take(12).map { TeamLog.box(it) }, "tracks" to tracks.size,
                "stable" to stable.size, "spotter" to spotter.size)
        } ?: TeamLog.log("event" to "check", "moved" to moved, "weak" to weak.size, "unknown" to candidates.size, "tracks" to tracks.size,
            "stable" to stable.size, "spotter" to spotter.size, "ms" to ms)
        publish(stable, gen)

        if (moved) TeamLog.log("event" to "phone_moved")
        if (ask != null) {
            val askedLook = lookOf(ask.rect)
            val wrote = writeCrop(upright, TeamGeometry.cropRect(ask.rect))
            if (upright !== frame) upright.recycle()
            if (!wrote) {
                synchronized(lock) { planner.finished(now(), 0.0, false) }
                return
            }
            askDescriber(ask, gen, if (trimmed != null) "outline" else "weak601", askedLook)
        } else if (upright !== frame) {
            upright.recycle()
        }
    }

    private fun askDescriber(track: UnknownTracker.Track, gen: Int, via: String, look: Fingerprint?) {
        TeamLog.log("event" to "ask", "via" to via, "track" to track.id, "box" to TeamLog.box(track.rect))
        try {
            describerExecutor.execute {
                val engine = NarratorEngine.get(appContext)
                val reply = try {
                    engine.runFor(this) {
                        engine.select(engine.loadedLevel ?: ModelPicker.level(appContext, PhotoKind.SCENE))
                        engine.nameObject(cropFile, DescriberAnswer.SYSTEM, DescriberAnswer.QUESTION)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "describer failed", t)
                    null
                }
                try {
                    executor.execute { answered(track, gen, via, reply, look) }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    // The team was stopped while the describer ran: nothing to land.
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            synchronized(lock) { planner.finishedStale() }
        }
    }

    private fun answered(track: UnknownTracker.Track, gen: Int, via: String, reply: NarratorEngine.Named?, look: Fingerprint?) {
        val hot = PhoneLevelGovernor.isHot(thermal())
        val name: String?
        val stillThere: Boolean
        val stable: List<UnknownTracker.Track>
        synchronized(lock) {
            // Asked before a reset: the question is over, but its answer belongs to things that are gone.
            if (gen != generation) { planner.finishedStale(); return }
            if (reply == null) {
                // No model, or it failed: the spotter carries on alone; tried again after 30 s doubling to 5 min.
                planner.failed(now())
                val failures = planner.failures
                TeamLog.log("event" to "describer_unavailable", "failures" to failures)
                return
            }
            planner.finished(now(), reply.seconds, hot)
            name = DescriberAnswer.name(reply.answer)
            stillThere = tracker.setName(name, track.id, look)
            stable = tracker.visible()
        }
        TeamLog.log("event" to "answer", "via" to via, "track" to track.id, "raw" to reply!!.answer, "name" to name,
            "seconds" to PhoneSelfTestResult.round(reply.seconds, 2), "level" to reply.level, "still_there" to stillThere)
        publish(stable, gen)
    }

    /** Unknown boxes still waiting for a name, and named ones, for the overlay and the voice. */
    private fun publish(tracks: List<UnknownTracker.Track>, gen: Int) {
        val out = tracks.map { t ->
            val r = RectF(t.rect.x.toFloat(), t.rect.y.toFloat(), t.rect.maxX.toFloat(), t.rect.maxY.toFloat())
            val name = t.name
            if (name != null) Detection(t.id, -1, name, 1f, r, DetectionSource.DESCRIBER)
            else Detection(t.id, -1, "", 0f, r, DetectionSource.UNKNOWN)
        }
        val current = synchronized(lock) { gen == generation && running }
        if (current) onUpdate?.invoke(out)   // never put back boxes from before a reset
    }

    // ---- Pictures ----

    /** The camera's frame turned upright and mirrored the way the 601's letterbox does it. */
    private fun upright(src: Bitmap, rotationDegrees: Int, mirror: Boolean): Bitmap {
        if (rotationDegrees % 360 == 0 && !mirror) return src
        val m = Matrix()
        m.postRotate(rotationDegrees.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** How what is inside [rect] looks: its pixels scaled to 8 x 8 (Fingerprint). Null for a box too small to see. */
    private fun look(img: Bitmap, rect: Box): Fingerprint? {
        val x0 = floor(rect.x * img.width).toInt().coerceIn(0, img.width)
        val y0 = floor(rect.y * img.height).toInt().coerceIn(0, img.height)
        val x1 = ceil(rect.maxX * img.width).toInt().coerceIn(0, img.width)
        val y1 = ceil(rect.maxY * img.height).toInt().coerceIn(0, img.height)
        if (x1 - x0 < 4 || y1 - y0 < 4) return null
        val m = Matrix().apply { postScale(Fingerprint.SIDE.toFloat() / (x1 - x0), Fingerprint.SIDE.toFloat() / (y1 - y0)) }
        val small = try { Bitmap.createBitmap(img, x0, y0, x1 - x0, y1 - y0, m, true) } catch (t: Throwable) { return null }
        if (small.width != Fingerprint.SIDE || small.height != Fingerprint.SIDE) {
            val fixed = Bitmap.createScaledBitmap(small, Fingerprint.SIDE, Fingerprint.SIDE, true)
            if (small !== img) small.recycle()
            return pixelsOf(fixed).also { if (fixed !== img) fixed.recycle() }
        }
        return pixelsOf(small).also { if (small !== img) small.recycle() }
    }

    private fun pixelsOf(b: Bitmap): Fingerprint {
        val px = IntArray(Fingerprint.SIDE * Fingerprint.SIDE)
        b.getPixels(px, 0, Fingerprint.SIDE, 0, 0, Fingerprint.SIDE, Fingerprint.SIDE)
        return Fingerprint.of(px)
    }

    /** The describer's crop (top-left normalised), at most 384 px on its long side, as a JPEG file. */
    private fun writeCrop(img: Bitmap, rect: Box): Boolean {
        val x0 = floor(rect.x * img.width).toInt().coerceIn(0, img.width)
        val y0 = floor(rect.y * img.height).toInt().coerceIn(0, img.height)
        val x1 = ceil(rect.maxX * img.width).toInt().coerceIn(0, img.width)
        val y1 = ceil(rect.maxY * img.height).toInt().coerceIn(0, img.height)
        if (x1 - x0 < OutlineRules.MIN_CROP_PIXELS || y1 - y0 < OutlineRules.MIN_CROP_PIXELS) return false
        var crop = Bitmap.createBitmap(img, x0, y0, x1 - x0, y1 - y0)
        val long = max(crop.width, crop.height)
        if (long > CROP_LONG_SIDE) {
            val s = CROP_LONG_SIDE.toFloat() / long
            val small = Bitmap.createScaledBitmap(crop, max(1, (crop.width * s).toInt()), max(1, (crop.height * s).toInt()), true)
            if (small !== crop && crop !== img) crop.recycle()
            crop = small
        }
        return try {
            cropFile.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            true
        } catch (t: Throwable) {
            false
        } finally {
            if (crop !== img) crop.recycle()
        }
    }
}

private fun RectF.toBox() = Box(left.toDouble(), top.toDouble(), (right - left).toDouble(), (bottom - top).toDouble())
