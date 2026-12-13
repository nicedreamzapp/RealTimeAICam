package com.mattmacosko.realtimeaicam.narrator

import com.mattmacosko.realtimeaicam.AppLang
import com.mattmacosko.realtimeaicam.R
import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * The four sizes of What's this?, smartest first (1.24, same as iPhone 1.4.0).
 *
 * Blind scores are the living benchmark's (27 public photos, three judges):
 * github.com/nicedreamzapp/RealTimeAICam/tree/main/benchmarks. Balanced ships in
 * the install-time asset pack so the first photo works offline; the other three
 * download once from our own server and are then just as offline.
 */
enum class ModelLevel(
    /** The level's name, in the app's language (resource). */
    private val titleRes: Int,
    val score: Int,
    private val blurbRes: Int,
    val modelFile: String,
    val mmprojFile: String,
    val bytes: Long,
    /**
     * Time for one answer compared with Balanced on a phone CPU. Quick is the
     * Cricket's measured ratio in this build (warm, 768 px scene: 97 s vs Balanced
     * 135 s, 2026-10-30).
     * Clear and Sharp are estimates from how llama.cpp's quant types run on a
     * CPU (speed-grid.md), not timed on a phone yet; real answers correct them.
     */
    val costVsBalanced: Double,
    /** Total RAM (ActivityManager.totalMem) before the level is offered. */
    val minimumMemory: Long,
) {
    SHARP(R.string.e_level_sharp, 78, R.string.e_level_sharp_blurb,
        "lfm3-omni-2b-Q8_0.gguf", "lfm3-omni-2b-mmproj-vision-Q8_0.gguf",
        2_049_283_586L, 1.3, 7_000_000_000L),
    CLEAR(R.string.e_level_clear, 75, R.string.e_level_clear_blurb,
        "lfm3-omni-2b-Q3_K_M.gguf", "lfm3-omni-2b-mmproj-vision-Q8_0.gguf",
        1_117_944_898L, 1.05, 3_500_000_000L),
    BALANCED(R.string.e_level_balanced, 57, R.string.e_level_balanced_blurb,
        NarratorEngine.MODEL_FILE, NarratorEngine.MMPROJ_FILE,
        735_090_426L, 1.0, 0L),
    QUICK(R.string.e_level_quick, 47, R.string.e_level_quick_blurb,
        "vision-narrator-0.8b-Q4_K_M.gguf", "vision-narrator-0.8b-mmproj-F16.gguf",
        736_644_128L, 0.72, 0L);

    val key: String get() = name.lowercase()
    /** Shown and spoken: "Sharp" / "Nítido". */
    val title: String get() = AppLang.str(titleRes)
    val blurb: String get() = AppLang.str(blurbRes)
    /** The real model behind the level, shown small after the plain sentence. */
    val modelName: String get() = when (this) {
        SHARP -> "LFM3-Omni 2B, 8-bit"
        CLEAR -> "LFM3-Omni 2B, 3-bit"
        BALANCED -> "LFM3-Omni 2B, 2-bit"
        QUICK -> "Vision Narrator 0.8B, 4-bit"
    }
    fun technicalLine(): String = AppLang.str(R.string.e_level_technical, modelName, sizeText())
    val isBundled: Boolean get() = this == BALANCED
    val usesLfm3Prompt: Boolean get() = this != QUICK
    /** Folder on our server. */
    val remoteBase: String get() = "https://ineedhemp.com/models/rtcam/$key/"

    fun sizeText(): String = sizeText(bytes)

    /** Bytes this level takes on the phone right now: its files, or the bundled pack. */
    fun bytesOnPhone(context: Context): Long =
        if (isBundled) bytes
        else folder(context).listFiles()?.sumOf { it.length() } ?: 0L

    fun fitsThisPhone(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.totalMem >= minimumMemory
    }

    /** Where a downloaded level lives: filesDir/models/<level>. */
    fun folder(context: Context): File = File(context.filesDir, "models/$key")
    fun staging(context: Context): File = File(context.filesDir, "models/$key.partial")

    fun isInstalled(context: Context): Boolean {
        if (isBundled) return NarratorEngine.get(context).hasModel()
        val dir = folder(context)
        val manifest = File(dir, "manifest.json")
        if (!manifest.isFile) return false
        return ModelDownloader.readManifest(manifest)?.files?.all { File(dir, it.name).length() == it.size } == true
    }

    companion object {
        fun fromKey(key: String?): ModelLevel? = entries.firstOrNull { it.key == key }
        fun sizeText(bytes: Long): String =
            if (bytes >= 1_000_000_000L) String.format(AppLang.locale(), "%.2f GB", bytes / 1e9)
            else String.format(AppLang.locale(), "%.0f MB", bytes / 1e6)
    }
}

/** What kind of photo is being answered: the page reader or a scene. */
enum class PhotoKind { PAGE, SCENE }

/** Settings > Models: "Accuracy first" (default) or "Speed first". */
enum class ModelPriority(private val titleRes: Int) {
    ACCURACY(R.string.e_priority_accuracy), SPEED(R.string.e_priority_speed);

    val title: String get() = AppLang.str(titleRes)

    /** One plain line under the choice. */
    val explanation: String get() = if (this == ACCURACY)
        AppLang.str(R.string.e_priority_accuracy_line)
    else AppLang.str(R.string.e_priority_speed_line)

    /**
     * The longest a level may take and still be picked automatically. Matt's rule
     * (2026-10-30): mail, money and medicine get the most accurate level the phone
     * can run in about a minute; a scene gets the smartest within about 20 s.
     */
    fun budget(kind: PhotoKind): Double = when (this) {
        ACCURACY -> if (kind == PhotoKind.PAGE) 60.0 else 20.0
        SPEED -> if (kind == PhotoKind.PAGE) 20.0 else 10.0
    }
}

/** Picks a level for each photo, from this phone's measured speed and what is on it. */
object ModelPicker {
    private const val PREFS = "model_picker"
    const val CHOICE = "choice"              // "auto" or a level key
    const val PRIORITY = "priority"
    const val BALANCED_SECONDS = "balanced_seconds"
    /** Levels the person deleted or stopped: automatic mode never fetches them again. */
    const val REMOVED = "removed"
    /** A level the person asked to download: it becomes the choice once it is installed. */
    const val PENDING = "pending"

    /** A page is read at 1024 px, a scene at 768 px. */
    const val PAGE_COST = 1.4

    fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun manualLevel(context: Context): ModelLevel? = ModelLevel.fromKey(prefs(context).getString(CHOICE, "auto"))
    fun setManualLevel(context: Context, level: ModelLevel?) =
        prefs(context).edit().putString(CHOICE, level?.key ?: "auto").remove(FALLBACK_SAID).apply()

    private const val FALLBACK_SAID = "fallback_said"

    /**
     * "Using Clear, the model on this phone.": said once when the level the person picked is
     * not on the phone and another one answers instead (nothing waits for a download). Null
     * when the pick is here, or this same swap was already said.
     */
    fun fallbackLine(context: Context, kind: PhotoKind): String? {
        val picked = manualLevel(context) ?: return null
        if (picked.isInstalled(context)) return null
        val used = level(context, kind)
        if (used == picked) return null
        // Once per picked level: switching which one fills in doesn't repeat it.
        val said = picked.key
        if (prefs(context).getString(FALLBACK_SAID, null) == said) return null
        prefs(context).edit().putString(FALLBACK_SAID, said).apply()
        return AppLang.str(R.string.e_models_using_instead, used.title)
    }

    fun removed(context: Context): Set<ModelLevel> =
        prefs(context).getStringSet(REMOVED, emptySet()).orEmpty().mapNotNull { ModelLevel.fromKey(it) }.toSet()
    fun markRemoved(context: Context, level: ModelLevel) =
        prefs(context).edit().putStringSet(REMOVED, removed(context).map { it.key }.toSet() + level.key).apply()
    fun clearRemoved(context: Context, level: ModelLevel) =
        prefs(context).edit().putStringSet(REMOVED, removed(context).map { it.key }.toSet() - level.key).apply()

    /** Levels the person said yes to downloading (only these resume after a cut-off). */
    fun approved(context: Context): Set<ModelLevel> =
        prefs(context).getStringSet(APPROVED, emptySet()).orEmpty().mapNotNull { ModelLevel.fromKey(it) }.toSet()
    fun markApproved(context: Context, level: ModelLevel) =
        prefs(context).edit().putStringSet(APPROVED, approved(context).map { it.key }.toSet() + level.key).apply()
    fun clearApproved(context: Context, level: ModelLevel) =
        prefs(context).edit().putStringSet(APPROVED, approved(context).map { it.key }.toSet() - level.key).apply()
    private const val APPROVED = "approved"

    fun pendingLevel(context: Context): ModelLevel? = ModelLevel.fromKey(prefs(context).getString(PENDING, null))
    fun setPending(context: Context, level: ModelLevel?) =
        prefs(context).edit().putString(PENDING, level?.key).apply()

    fun priority(context: Context): ModelPriority =
        ModelPriority.entries.firstOrNull { it.name == prefs(context).getString(PRIORITY, null) } ?: ModelPriority.ACCURACY
    fun setPriority(context: Context, p: ModelPriority) = prefs(context).edit().putString(PRIORITY, p.name).apply()

    /**
     * Seconds for one scene answer on Balanced on this phone. On Android the first
     * real answer is the speed check (a separate check would cost a budget phone
     * three minutes of CPU at launch); Settings can also run one on purpose.
     */
    fun balancedSeconds(context: Context): Double? =
        prefs(context).getFloat(BALANCED_SECONDS, 0f).toDouble().takeIf { it > 0 }

    fun setBalancedSeconds(context: Context, s: Double) =
        prefs(context).edit().putFloat(BALANCED_SECONDS, s.toFloat()).apply()

    /** Folds one real answer into the estimate (the first one sets it). */
    fun noteAnswer(context: Context, level: ModelLevel, kind: PhotoKind, seconds: Double) {
        if (seconds <= 0) return
        val asBalanced = seconds / level.costVsBalanced / (if (kind == PhotoKind.PAGE) PAGE_COST else 1.0)
        val current = balancedSeconds(context)
        setBalancedSeconds(context, if (current == null) asBalanced else current * 0.8 + asBalanced * 0.2)
    }

    fun estimate(context: Context, level: ModelLevel, kind: PhotoKind): Double? =
        balancedSeconds(context)?.let { it * level.costVsBalanced * (if (kind == PhotoKind.PAGE) PAGE_COST else 1.0) }

    fun candidates(context: Context): List<ModelLevel> = ModelLevel.entries.filter { it.fitsThisPhone(context) }

    /** The smartest level within the budget, on the phone or not; the fastest when none fit. */
    fun ideal(context: Context, kind: PhotoKind, priority: ModelPriority = priority(context)): ModelLevel {
        if (balancedSeconds(context) == null) return ModelLevel.BALANCED
        val budget = priority.budget(kind)
        val c = candidates(context)
        return c.firstOrNull { (estimate(context, it, kind) ?: Double.MAX_VALUE) <= budget } ?: c.last()
    }

    /** What automatic mode wants downloaded, never a level the person deleted or stopped. */
    fun wanted(context: Context): Set<ModelLevel> =
        if (balancedSeconds(context) == null || manualLevel(context) != null) emptySet()
        else setOf(ideal(context, PhotoKind.PAGE), ideal(context, PhotoKind.SCENE)) - removed(context)

    /** The best level already on the phone for this kind of photo (the built-in one when nothing else fits). */
    fun bestInstalled(context: Context, kind: PhotoKind): ModelLevel {
        val installed = ModelLevel.entries.filter { it.isInstalled(context) }
        val ideal = ideal(context, kind)
        if (ideal in installed) return ideal
        val budget = priority(context).budget(kind)
        val ready = candidates(context).filter { it in installed }
        return ready.firstOrNull { (estimate(context, it, kind) ?: Double.MAX_VALUE) <= budget }
            ?: ready.lastOrNull() ?: ModelLevel.BALANCED
    }

    /** The level to run right now, from what is actually on the phone. */
    fun level(context: Context, kind: PhotoKind): ModelLevel {
        manualLevel(context)?.let { return if (it.isInstalled(context)) it else bestInstalled(context, kind) }
        return bestInstalled(context, kind)
    }

    fun spoken(seconds: Double?): String = when {
        seconds == null -> AppLang.str(R.string.e_speed_unmeasured)
        seconds < 1.5 -> AppLang.str(R.string.e_speed_one_second)
        seconds < 60 -> AppLang.str(R.string.e_speed_seconds, Math.round(seconds).toInt())
        else -> Math.round(seconds / 60).let { if (it == 1L) AppLang.str(R.string.e_speed_one_minute) else AppLang.str(R.string.e_speed_minutes, it.toInt()) }
    }
}
