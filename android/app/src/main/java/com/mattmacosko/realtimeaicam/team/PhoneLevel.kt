package com.mattmacosko.realtimeaicam.team

import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

// How much the team does on this phone (Matt 12/19): "it's androids too so we need to really make the app smart
// and know what to do with any particular phone", and "especially on slower phones we need to make hybrids and
// quality ones".
//
// Port of the iPhone's PhoneLevel.swift, same cutoffs. The phone is measured, never looked up by name: a short
// silent self-test (PhoneSelfTest) times the 601 and one describer answer, and the numbers pick the level. Plain
// logic with no camera, model, clock or Android class, so it is unit tested on the JVM (PhoneLevelTest).

/** What the team does beside the 601. Declared lowest first, so BASIC < FAST < QUALITY. */
enum class PhoneLevel(val raw: String) {
    /** The 601 only; the team is off. */
    BASIC("basic"),
    /** The 601 at full speed; the describer is asked only about the ONE unknown nearest the middle. */
    FAST("fast"),
    /** The whole team: YOLOE outlines every thing, the 601 names its own, the describer names the rest. */
    QUALITY("quality");

    val lower: PhoneLevel get() = when (this) { QUALITY -> FAST; FAST, BASIC -> BASIC }
    val higher: PhoneLevel get() = when (this) { BASIC -> FAST; FAST, QUALITY -> QUALITY }

    companion object {
        fun fromRaw(s: String?): PhoneLevel? = entries.firstOrNull { it.raw == s?.lowercase() }
    }
}

/**
 * The phone's heat, in the iPhone's four steps so the rules read the same. Android's thermal status
 * (PowerManager): NONE is nominal, LIGHT and MODERATE are fair, SEVERE is serious, CRITICAL and above critical.
 * Only NONE counts as cool for the quicker QUALITY pace (TeamPace.isCool).
 */
enum class Thermal {
    NOMINAL, FAIR, SERIOUS, CRITICAL;

    companion object {
        /** PowerManager.THERMAL_STATUS_* (0 none ... 6 shutdown). */
        fun fromAndroidStatus(status: Int): Thermal = when {
            status <= 0 -> NOMINAL
            status <= 2 -> FAIR
            status == 3 -> SERIOUS
            else -> CRITICAL
        }
    }
}

/** The cutoffs, the iPhone's numbers exactly. */
object PhoneLevelRules {
    /** A describer answer this quick or quicker: the whole team (QUALITY). */
    const val QUALITY_MAX_DESCRIBER_SECONDS = 0.8
    /** Up to this: FAST (one ask, the thing in the middle). Slower: BASIC. */
    const val FAST_MAX_DESCRIBER_SECONDS = 5.0
    /** The 601 under this many frames a second has no room for anything beside it: BASIC. */
    const val MIN_SPOTTER_FPS = 20.0

    /** Live: the spotter under this for STEP_DOWN_AFTER seconds (or the phone hot that long): one level down. */
    const val STEP_DOWN_FPS = 20.0
    const val STEP_DOWN_AFTER = 5.0
    /** Live: cool and the spotter over this for STEP_UP_AFTER seconds (doubling after slow step downs): one up. */
    const val STEP_UP_FPS = 25.0
    const val STEP_UP_AFTER = 60.0
    const val MAX_STEP_UP_AFTER = 960.0
    /** QUALITY's outliner taking longer than this a frame counts as slow (self-test cap and live step down). */
    const val MAX_OUTLINER_MS = 250.0

    /**
     * Android only: a phone with less RAM than this (ActivityManager totalMem) whose describer could not load
     * stays at BASIC. That falls out of [level] (no describer time = BASIC); it is named here so the rule is
     * written down and tested.
     */
    const val LOW_MEMORY_BYTES = 6_000_000_000L

    /**
     * The level for the self-test's numbers. [describerSeconds] null = no describer could be timed: the 601 alone.
     * [outlinerMs]: one YOLOE frame, timed only when the rest says QUALITY; over MAX_OUTLINER_MS caps at FAST.
     */
    fun level(spotterFps: Double, describerSeconds: Double?, outlinerMs: Double? = null): PhoneLevel {
        val s = describerSeconds
        if (spotterFps < MIN_SPOTTER_FPS || s == null || s <= 0) return PhoneLevel.BASIC
        if (s <= QUALITY_MAX_DESCRIBER_SECONDS) return if (PhoneLevelGovernor.outlinerSlow(outlinerMs)) PhoneLevel.FAST else PhoneLevel.QUALITY
        if (s <= FAST_MAX_DESCRIBER_SECONDS) return PhoneLevel.FAST
        return PhoneLevel.BASIC
    }

    /** Whether the self-test may run now: a hot phone, Battery Saver or the app in the background would time the moment. */
    fun canTest(thermal: Thermal, powerSave: Boolean, active: Boolean): Boolean =
        active && !powerSave && thermal != Thermal.SERIOUS && thermal != Thermal.CRITICAL

    /** A BASIC that came only from the describer's time is used this session but measured again next launch. */
    fun shouldSave(r: PhoneSelfTestResult): Boolean =
        !(r.level == PhoneLevel.BASIC && r.spotterFps >= MIN_SPOTTER_FPS && r.describerSeconds != null)

    /** Never run, the app or the OS changed, or last time there was no describer and now there is one. */
    fun needsTest(stored: PhoneSelfTestResult?, appVersion: String, osVersion: String, describerAvailable: Boolean): Boolean {
        if (stored == null) return true
        if (stored.appVersion != appVersion || stored.osVersion != osVersion) return true
        return stored.describerSeconds == null && describerAvailable
    }
}

/** What the self-test measured, kept on the phone until the app or the OS changes. */
data class PhoneSelfTestResult(
    val level: PhoneLevel,
    /** The 601 on the bundled still: frames a second (letterbox + model), the median of a few. */
    val spotterFps: Double,
    /** One warm describer answer on a bundled crop, in seconds, by the engine's own clock. Null = not timed. */
    val describerSeconds: Double?,
    val describerLevel: String?,
    val describerLoadSeconds: Double?,
    /** One warm YOLOE frame in ms, timed only when the phone otherwise qualifies for QUALITY. Null = not timed. */
    val outlinerMs: Double? = null,
    val appVersion: String,
    val osVersion: String,
    /** Epoch milliseconds. */
    val date: Long,
) {
    /** One line per field, `key=value`; nothing in the values can hold a newline. */
    fun encode(): String = buildString {
        fun put(k: String, v: Any?) { if (v != null) append(k).append('=').append(v.toString().replace("\n", " ")).append('\n') }
        put("level", level.raw); put("spotterFps", spotterFps); put("describerSeconds", describerSeconds)
        put("describerLevel", describerLevel); put("describerLoadSeconds", describerLoadSeconds); put("outlinerMs", outlinerMs)
        put("appVersion", appVersion); put("osVersion", osVersion); put("date", date)
    }

    companion object {
        fun decode(s: String?): PhoneSelfTestResult? {
            if (s.isNullOrBlank()) return null
            val m = s.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
            val level = PhoneLevel.fromRaw(m["level"]) ?: return null
            return PhoneSelfTestResult(
                level = level,
                spotterFps = m["spotterFps"]?.toDoubleOrNull() ?: return null,
                describerSeconds = m["describerSeconds"]?.toDoubleOrNull(),
                describerLevel = m["describerLevel"],
                describerLoadSeconds = m["describerLoadSeconds"]?.toDoubleOrNull(),
                outlinerMs = m["outlinerMs"]?.toDoubleOrNull(),
                appVersion = m["appVersion"] ?: return null,
                osVersion = m["osVersion"] ?: return null,
                date = m["date"]?.toLongOrNull() ?: 0L,
            )
        }

        fun round(v: Double, places: Int): Double { val f = 10.0.pow(places); return (v * f).roundToLong() / f }
    }
}

/**
 * Live, while the camera runs: steps the level down when the phone is hot or the 601 falls behind, and back up
 * when it has been cool and quick for a minute, never above the self-test's level ([ceiling]). Times in seconds.
 */
class PhoneLevelGovernor(ceiling: PhoneLevel) {
    var ceiling: PhoneLevel = ceiling
        private set
    var level: PhoneLevel = ceiling
        private set
    var badSince: Double? = null
        private set
    var goodSince: Double? = null
        private set
    private var lastFeed: Double? = null
    /** Step downs this session for a slow 601 (not heat); each one doubles [stepUpWait]. */
    var slowStepDowns = 0
        private set

    val stepUpWait: Double
        get() = min(PhoneLevelRules.MAX_STEP_UP_AFTER, PhoneLevelRules.STEP_UP_AFTER * 2.0.pow(slowStepDowns))

    /** A gap this long between readings (camera paused, another screen) starts both clocks over. */
    var maxFeedGap = 1.5

    fun setCeiling(c: PhoneLevel) {
        ceiling = c
        level = c
        badSince = null
        goodSince = null
    }

    sealed class Step {
        data class Down(val to: PhoneLevel) : Step()
        data class Up(val to: PhoneLevel) : Step()
    }

    fun update(now: Double, spotterFps: Double, thermal: Thermal, outlinerMs: Double? = null): Step? {
        lastFeed?.let { if (now - it > maxFeedGap) { badSince = null; goodSince = null } }
        lastFeed = now

        val slowOutliner = level == PhoneLevel.QUALITY && outlinerSlow(outlinerMs)
        val bad = isHot(thermal) || spotterFps < PhoneLevelRules.STEP_DOWN_FPS || slowOutliner
        val good = !isHot(thermal) && spotterFps > PhoneLevelRules.STEP_UP_FPS && !slowOutliner
        badSince = if (bad) badSince ?: now else null
        goodSince = if (good) goodSince ?: now else null

        val b = badSince
        if (b != null && now - b >= PhoneLevelRules.STEP_DOWN_AFTER - 1e-6 && level > PhoneLevel.BASIC) {
            level = level.lower
            if (!isHot(thermal)) slowStepDowns += 1
            badSince = now
            goodSince = null
            return Step.Down(level)
        }
        val g = goodSince
        if (g != null && now - g >= stepUpWait - 1e-6 && level < ceiling) {
            level = level.higher
            goodSince = now
            return Step.Up(level)
        }
        return null
    }

    companion object {
        fun isHot(t: Thermal): Boolean = t == Thermal.SERIOUS || t == Thermal.CRITICAL
        /** Whether the outliner's time a frame is too slow for QUALITY (null = it isn't running). */
        fun outlinerSlow(ms: Double?): Boolean = (ms ?: 0.0) > PhoneLevelRules.MAX_OUTLINER_MS
    }
}

/**
 * The level the camera uses right now (one per app). The self-test sets the ceiling; the camera feeds readings
 * while it runs. Any thread.
 */
object PhoneLevels {
    private val lock = Any()
    private var governor: PhoneLevelGovernor? = null
    private var testing = false
    /** Debug builds: a fixed level (adb `-e phoneLevel quality|fast|basic`). */
    @Volatile var forcedLevel: PhoneLevel? = null
    /** Where steps are written (the team log); set by the app. */
    @Volatile var onStep: ((PhoneLevelGovernor.Step, PhoneLevel, Double, Thermal, Double?) -> Unit)? = null

    /** What the team may do now. BASIC while the self-test runs and until a first result exists. */
    val level: PhoneLevel
        get() = synchronized(lock) {
            forcedLevel ?: if (testing) PhoneLevel.BASIC else governor?.level ?: PhoneLevel.BASIC
        }

    fun setTesting(on: Boolean) = synchronized(lock) { testing = on }

    fun adopt(result: PhoneSelfTestResult) = synchronized(lock) {
        val g = governor
        if (g == null) governor = PhoneLevelGovernor(result.level) else g.setCeiling(result.level)
    }

    fun feed(spotterFps: Double, thermal: Thermal, now: Double, outlinerMs: Double? = null) {
        val step: PhoneLevelGovernor.Step?
        val ceiling: PhoneLevel
        synchronized(lock) {
            val g = governor
            if (forcedLevel != null || testing || g == null) return
            step = g.update(now, spotterFps, thermal, outlinerMs)
            ceiling = g.ceiling
        }
        if (step != null) onStep?.invoke(step, ceiling, spotterFps, thermal, outlinerMs)
    }

    /** Tests only. */
    fun resetForTests() = synchronized(lock) { governor = null; testing = false; forcedLevel = null }
}
