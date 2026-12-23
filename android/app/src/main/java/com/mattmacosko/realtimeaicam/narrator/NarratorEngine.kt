package com.mattmacosko.realtimeaicam.narrator

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Owns the on-device vision model: where its two files live, when they are
 * loaded, and the one blocking call that turns a photo into a spoken sentence.
 *
 * Nothing here touches the network. The weights ship with the app as a Play
 * install-time asset pack, so the phone already has them the moment the app
 * opens, exactly like the iPhone build.
 */
class NarratorEngine private constructor(private val appContext: Context) {

    /**
     * The native handle. Swapped (load, release) and touched by [stop] only under [ctl], a
     * small lock never held for long, so a stop can't reach a handle being freed.
     */
    @Volatile private var handle: Long = 0L
    private val ctl = Any()

    /** Who is running passes right now (see [runFor]); only they can stop them. Under [ctl]. */
    private var owner: Any? = null
    @Volatile private var stopRequested = false

    /** Sets or clears the native stop on the current handle. Call under [ctl]. */
    private fun pushAbort(abort: Boolean) {
        handle.takeIf { it != 0L }?.let { NarratorNative.nativeSetAbort(it, abort) }
    }

    /**
     * Runs [block] holding the engine, as [who]: [stop] with the same [who] then ends the pass
     * that is running (and makes any further pass return "" at once) instead of letting a
     * picture nobody is waiting for keep the phone busy for minutes.
     */
    fun <T> runFor(who: Any, block: () -> T): T = synchronized(this) {
        // Flags cleared before the new owner is set, so an old stop can't land on it.
        synchronized(ctl) { stopRequested = false; pushAbort(false); owner = who }
        try {
            block()
        } finally {
            synchronized(ctl) { owner = null; stopRequested = false; pushAbort(false) }
        }
    }

    /** Stops [who]'s passes (not anyone else's). Safe from any thread, never waits long. */
    fun stop(who: Any) = synchronized(ctl) {
        if (owner !== who) return@synchronized
        stopRequested = true
        pushAbort(true)
    }

    /** The level the next load uses (1.24 model picker), and the one loaded now. */
    @Volatile private var wanted: ModelLevel = ModelLevel.BALANCED
    @Volatile var loadedLevel: ModelLevel? = null
        private set

    /** Seconds the last describe call spent in the model itself. */
    @Volatile var lastPassSeconds = 0.0
        private set
    /** The last answer used every token it was allowed, so it may stop mid-sentence. */
    @Volatile var lastHitTokenLimit = false
        private set

    /** An answer and whether it ran into the token limit (so it may stop mid-sentence). */
    data class Answer(val text: String, val hitTokenLimit: Boolean)

    /**
     * [describe] and its token-limit flag read together under the same lock, so another
     * caller's pass (Help Me Aim, the speed check) can never swap in its own flag.
     */
    @Synchronized
    fun describeAnswer(photo: File, question: String, system: String = NarratorPrompt.SYSTEM): Answer {
        val text = describe(photo, question, system)
        return Answer(text, text.isNotBlank() && lastHitTokenLimit)
    }

    /**
     * Picks the level for the next answers. Holds the engine, so it never switches the level
     * under another caller's pass (call it off the main thread); the next load lets go of a
     * different level first, so two models never sit in memory together.
     */
    @Synchronized
    fun select(level: ModelLevel) {
        wanted = level
    }

    val isAvailable: Boolean get() = handle != 0L

    /** 64-bit and Android 9 or newer: the only phones the model can run on at all. */
    val isSupportedPhone: Boolean get() = supportedDevice()

    /** Whether the weights are on this phone at all, without loading them. */
    fun hasModel(): Boolean = supportedDevice() && modelDirectory() != null

    /** Any model at all this phone can answer with: the built-in one or a downloaded level. */
    fun hasAnyModel(): Boolean = hasModel() ||
        (supportedDevice() && ModelLevel.entries.any { !it.isBundled && it.isInstalled(appContext) })

    /**
     * On-phone test only: when on, every describe call appends its native
     * timings ("ttftMs,totalMs,encodeMs,promptTokens,genTokens") here.
     */
    @Volatile var recordStats = false
    val statsLog: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    /** Blocking: loads ~735 MB off storage. Call from a background thread. */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (handle != 0L && loadedLevel == wanted) return true
        // A different level was selected since: free this one before loading that one.
        if (handle != 0L) release()
        if (!supportedDevice()) return false
        if (!NarratorNative.load()) return false

        if (wanted != ModelLevel.BALANCED) {
            if (load(wanted)) return true
            // A downloaded level that will not load: the built-in one answers.
            Log.w(TAG, "${wanted.key} would not load; falling back to balanced")
            wanted = ModelLevel.BALANCED
        }
        if (load(ModelLevel.BALANCED)) return true
        // No built-in model (a sideloaded build without the pack): any downloaded level will
        // do, best first, rather than no answer at all.
        for (level in ModelLevel.entries) {
            if (level.isBundled || !level.isInstalled(appContext)) continue
            if (load(level)) { wanted = level; return true }
        }
        return false
    }

    private fun load(level: ModelLevel): Boolean {
        val dir = if (level.isBundled) modelDirectory() ?: return false else level.folder(appContext)
        val model = File(dir, level.modelFile)
        val mmproj = File(dir, level.mmprojFile)
        if (!model.isFile || !mmproj.isFile) {
            Log.w(TAG, "model files missing under ${dir.absolutePath}")
            return false
        }

        // All cores: on the Helio P35 (8x Cortex-A53) 8 threads answered the same
        // picture in 49 s against 57 s with 6 (llama-mtmd-cli on the phone, 2026-09-17).
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        // Crash guard for odd GPU drivers: a marker file is left on disk while
        // the GPU path is being tried. If the app died inside the driver the
        // marker is still there next launch, and that phone stays on the CPU.
        val marker = File(appContext.filesDir, GPU_ATTEMPT_MARKER)
        val useGpu = !marker.exists()
        if (!useGpu) Log.w(TAG, "a previous GPU attempt never finished; staying on the CPU")
        if (useGpu) marker.writeText("trying")
        val made = NarratorNative.nativeInit(model.absolutePath, mmproj.absolutePath, threads, useGpu,
            level.usesLfm3Prompt)
        synchronized(ctl) {
            handle = made
            // A stop asked for while this loaded applies to it at once.
            if (stopRequested) pushAbort(true)
        }
        loadedLevel = if (made != 0L) level else null
        // We came back at all, so the driver did not take the process down;
        // a plain failure is reported by the return value, not the marker.
        marker.delete()
        return handle != 0L
    }

    /**
     * Blocking. Returns "" when the model could not answer.
     *
     * `system` is a parameter so the last-resort passes can drop the page and
     * money rules entirely and ask for nothing but a description.
     */
    @JvmOverloads
    @Synchronized
    fun describe(photo: File, question: String, system: String = NarratorPrompt.SYSTEM, maxTokens: Int = MAX_TOKENS): String {
        lastHitTokenLimit = false
        if (stopRequested) return ""
        if (!ensureLoaded()) return ""
        // A load may have just made the handle: carry a stop asked for meanwhile over to it.
        if (stopRequested) return ""
        val first = describeOnce(photo, question, system, maxTokens)
        if (first.isNotBlank() || stopRequested) return first
        // Empty means the native side failed (a model answer is never empty):
        // drop the engine, load it fresh and try once more. Callers speak a
        // fallback sentence if this is still empty, never silence.
        Log.w(TAG, "empty answer, reloading the engine once")
        release()
        if (!ensureLoaded()) return ""
        if (stopRequested) return ""
        return describeOnce(photo, question, system, maxTokens)
    }

    /** Answers on the model right now (the phone self-test never starts beside one). */
    @Volatile var answering = 0
        private set

    /** The last pass's whole time inside the model in ms, by the engine's own clock (0 = not reported). */
    @Volatile var lastTotalMs = 0.0
        private set

    /** The last pass threw (not just an empty answer). */
    @Volatile private var lastPassFailed = false

    /** What the team's describer said about one crop, how long the model took, and which level answered. */
    data class Named(val answer: String, val seconds: Double, val level: String)

    /**
     * The team's "what's this?" (Matt 12/18, same as the iPhone's nameObject): one small crop the 601 has no name
     * for, answered in a few words (10 tokens), no retries: an unsure or empty answer just means silence. Timed by
     * the engine's own clock, not time spent queued behind another answer. Blocking; null when there is no model
     * or it failed.
     */
    @Synchronized
    fun nameObject(crop: File, system: String, question: String): Named? {
        if (stopRequested) return null
        if (!ensureLoaded()) return null
        if (stopRequested) return null
        val started = System.nanoTime()
        val text = describeOnce(crop, question, system, 10)
        // Only a real failure is null (the team backs off). A blank answer is an answer: it stays quiet and the
        // team moves on, like the iPhone's nameObject (12/23 review).
        if (lastPassFailed) return null
        val seconds = if (lastTotalMs > 0) lastTotalMs / 1000 else (System.nanoTime() - started) / 1e9
        return Named(text, seconds, loadedLevel?.key ?: "?")
    }

    private fun describeOnce(photo: File, question: String, system: String, maxTokens: Int = MAX_TOKENS): String {
        lastHitTokenLimit = false
        lastTotalMs = 0.0
        lastPassFailed = false
        answering++
        return try {
            NarratorNative.nativeDescribe(
                handle, photo.absolutePath,
                system, question, maxTokens,
            ).also {
                val stats = NarratorNative.nativeLastStats(handle)
                // Counted as a 120-token answer, as before 1.29: a longer description is not a slower phone,
                // so Automatic never drops a level because Sharp now says more.
                val f = stats.split(",").map { it.trim().toDoubleOrNull() ?: 0.0 }
                val ttft = f.getOrElse(0) { 0.0 }; val total = f.getOrElse(1) { 0.0 }; val gen = f.getOrElse(4) { 0.0 }
                lastPassSeconds = (ttft + (total - ttft) * minOf(1.0, 120.0 / maxOf(gen, 1.0))) / 1000
                lastTotalMs = total
                lastHitTokenLimit = hitLimit(stats, maxTokens)
                if (recordStats) statsLog.add(stats)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "describe failed", t)
            lastPassFailed = true
            ""
        } finally {
            answering--
        }
    }

    @Synchronized
    fun release() {
        // The handle is taken out under the small lock (a stop can no longer reach it), then
        // freed outside it, so a stop from the main thread never waits on GPU teardown.
        val old = synchronized(ctl) {
            handle.also { handle = 0L; loadedLevel = null }
        }
        if (old != 0L) NarratorNative.nativeFree(old)
    }

    /**
     * The install-time asset pack first, then a plain folder in app storage so a
     * sideloaded debug build can be fed the same two files by hand.
     */
    private fun modelDirectory(): File? {
        assetPackDirectory()?.let { return it }
        val local = File(appContext.filesDir, LOCAL_DIR)
        if (File(local, MODEL_FILE).isFile && File(local, MMPROJ_FILE).isFile) return local
        return apkAssetsDirectory(local)
    }

    /**
     * Third home for the weights: a universal or sideloaded APK carries the
     * asset pack's two files inside its own assets/, and Play's install-time
     * packs are reachable the same way. llama.cpp needs a real path, so they
     * are copied out once into app storage and reused on every later open.
     */
    private fun apkAssetsDirectory(local: File): File? {
        val assets = appContext.assets
        val present = try { assets.list("")?.toSet() ?: emptySet() } catch (t: Throwable) { emptySet() }
        if (MODEL_FILE !in present || MMPROJ_FILE !in present) {
            Log.w(TAG, "no model in the asset pack, app storage or the APK itself")
            return null
        }
        local.mkdirs()
        // Before 1.23 the same folder held the 0.8B model's two files; give
        // that space back once the new model is being copied in.
        for (old in OLD_FILES) File(local, old).delete()
        for (name in listOf(MODEL_FILE, MMPROJ_FILE)) {
            val dst = File(local, name)
            if (dst.isFile) continue
            val tmp = File(local, "$name.part")
            try {
                assets.open(name).use { src ->
                    tmp.outputStream().use { src.copyTo(it, 1 shl 20) }
                }
                if (!tmp.renameTo(dst)) throw java.io.IOException("rename failed for $name")
                Log.i(TAG, "copied $name out of the APK (${dst.length()} bytes)")
            } catch (t: Throwable) {
                Log.e(TAG, "copying $name out of the APK failed", t)
                tmp.delete()
                return null
            }
        }
        return local
    }

    private fun assetPackDirectory(): File? = try {
        val managerClass = Class.forName("com.google.android.play.core.assetpacks.AssetPackManagerFactory")
        val manager = managerClass.getMethod("getInstance", Context::class.java).invoke(null, appContext)
        val location = manager!!.javaClass.getMethod("getPackLocation", String::class.java)
            .invoke(manager, PACK_NAME)
        val path = location?.javaClass?.getMethod("assetsPath")?.invoke(location) as? String
        path?.let { File(it) }?.takeIf { File(it, MODEL_FILE).isFile }
    } catch (t: Throwable) {
        // Play Core absent (debug build, sideload): fall through to app storage.
        null
    }

    /**
     * 32-bit phones cannot map 736 MB of weights, the kernels are aarch64, and
     * the Vulkan build links the Android 9 (API 28) libvulkan.
     */
    private fun supportedDevice(): Boolean =
        Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    companion object {
        private const val TAG = "NarratorEngine"
        private const val PACK_NAME = "vision_model"
        private const val LOCAL_DIR = "narrator"
        private const val GPU_ATTEMPT_MARKER = "narrator-gpu-attempt"
        // LFM3-Omni-2B by Liquid AI (LFM Open License v1.0), untrained: text model
        // at IQ2_XS, vision-only projector at Q4_K_M. 735 MB together.
        const val MODEL_FILE = "lfm3-omni-2b-IQ2_XS.gguf"
        const val MMPROJ_FILE = "lfm3-omni-2b-mmproj-vision-Q4_K_M.gguf"
        private val OLD_FILES = listOf(
            "narrator-Q4_K_M.gguf", "narrator-mmproj-f16.gguf",
            "narrator-Q4_K_M.gguf.part", "narrator-mmproj-f16.gguf.part",
        )
        /** 300 since 1.29: Sharp and Clear describe in more detail, and 120 cut long answers off (AppleVis 11/11). */
        private const val MAX_TOKENS = 300

        /** From "ttftMs,totalMs,encodeMs,promptTokens,genTokens": the answer ran into [maxTokens]. */
        fun hitLimit(stats: String, maxTokens: Int): Boolean =
            (stats.split(",").getOrNull(4)?.trim()?.toIntOrNull() ?: 0) >= maxTokens

        @Volatile private var instance: NarratorEngine? = null

        fun get(context: Context): NarratorEngine =
            instance ?: synchronized(this) {
                instance ?: NarratorEngine(context.applicationContext).also { instance = it }
            }
    }
}
