package com.mattmacosko.realtimeaicam.team

import java.text.Normalizer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// The team (Matt 12/18, approved plan): "1. The spotter watches constantly and calls out what it knows,
// instantly: 'chair, on your left.' 2. When the spotter sees something it doesn't have a name for, it points
// at it and asks the describer, 'what's this?' A second later the describer answers: 'a blender.'"
//
// Port of the iPhone's TeamLogic.swift, rule for rule and number for number. Everything in this file is plain
// logic with no camera, model, clock or Android class of its own, so every rule has a JVM unit test
// (TeamLogicTest). Boxes are normalised 0..1 with the origin at the top left, the same space as Detection.rect.

/** A box normalised 0..1, origin top left (CGRect on the iPhone: minX, minY, width, height). */
data class Box(val x: Double, val y: Double, val w: Double, val h: Double) {
    val maxX: Double get() = x + w
    val maxY: Double get() = y + h
    val midX: Double get() = x + w / 2
    val midY: Double get() = y + h / 2

    /** The overlap, or null when the two don't touch (CGRect.intersection's null rect). */
    fun intersection(o: Box): Box? {
        val x0 = max(x, o.x); val y0 = max(y, o.y)
        val x1 = min(maxX, o.maxX); val y1 = min(maxY, o.maxY)
        if (x1 < x0 || y1 < y0) return null
        return Box(x0, y0, x1 - x0, y1 - y0)
    }

    fun contains(o: Box): Boolean = o.x >= x && o.y >= y && o.maxX <= maxX && o.maxY <= maxY

    fun offsetBy(dx: Double, dy: Double) = Box(x + dx, y + dy, w, h)

    companion object {
        val UNIT = Box(0.0, 0.0, 1.0, 1.0)
        fun ltrb(l: Double, t: Double, r: Double, b: Double) = Box(l, t, r - l, b - t)
    }
}

object TeamGeometry {
    fun area(r: Box): Double = max(0.0, r.w) * max(0.0, r.h)

    fun iou(a: Box, b: Box): Double {
        val i = a.intersection(b) ?: return 0.0
        val inter = area(i)
        val union = area(a) + area(b) - inter
        return if (union > 0) inter / union else 0.0
    }

    /** How much of [a] is covered by [b] (0..1). */
    fun covered(a: Box, by: Box): Double {
        val i = a.intersection(by) ?: return 0.0
        if (area(a) <= 0) return 0.0
        return area(i) / area(a)
    }

    /**
     * A box is "already known" when the 601 has a box on the same thing: they overlap (IoU >= 0.3), or a 601
     * box of about the same size covers most of it. A 601 box much bigger (a Table, a Countertop, a Person) does
     * NOT hide what sits on the table or in the hand, and a small 601 box inside a big unknown does not make the
     * big one known either.
     */
    fun isKnown(
        salient: Box, spotter: List<Box>, iouLimit: Double = 0.3, coverLimit: Double = 0.6,
        maxAreaRatio: Double = 4.0,
    ): Boolean {
        val a = area(salient)
        return spotter.any { s ->
            iou(salient, s) >= iouLimit || (covered(salient, s) >= coverLimit && area(s) <= a * maxAreaRatio)
        }
    }

    /** Boxes worth asking about: not too small, not the whole scene (a wall, the floor), not already named. */
    fun unknownCandidates(
        salient: List<Box>, spotter: List<Box>, minArea: Double = 0.01, maxArea: Double = 0.6,
    ): List<Box> = salient.filter { r ->
        val a = area(r)
        a >= minArea && a <= maxArea && !isKnown(r, spotter)
    }

    /** Bigger and nearer the middle asks first: area times how central it is. */
    fun priority(r: Box): Double {
        val d = hypot(r.midX - 0.5, r.midY - 0.5) / hypot(0.5, 0.5)   // 0 centre .. 1 corner
        return area(r) * (1 - 0.7 * min(1.0, d))
    }

    /** A box whose centre lies within this distance of the middle of the frame counts as "in the middle". */
    const val CENTER_RADIUS = 0.2

    fun isCentered(r: Box): Boolean = hypot(r.midX - 0.5, r.midY - 0.5) <= CENTER_RADIUS

    /** The track whose box centre is nearest the middle of the frame. */
    fun nearestCenter(tracks: List<UnknownTracker.Track>): UnknownTracker.Track? =
        tracks.minByOrNull { hypot(it.rect.midX - 0.5, it.rect.midY - 0.5) }

    /** The crop handed to the describer: the box plus a margin of context on every side, kept inside the frame. */
    fun cropRect(r: Box, margin: Double = 0.15): Box {
        val dx = r.w * margin; val dy = r.h * margin
        return Box(r.x - dx, r.y - dy, r.w + 2 * dx, r.h + 2 * dy).intersection(Box.UNIT) ?: Box(0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * A cheap look at a thing (Matt 12/22, after names stuck to the wrong things on the iPhone: "pointing it toward a
 * hairbrush... still saying it's a toilet"): an 8 x 8 grey thumbnail of its crop, mean taken out and scaled to one,
 * plus its average color. A name is only reused, or kept, while the thing still looks the same.
 */
class Fingerprint(val grey: DoubleArray, val rgb: DoubleArray) {
    init { require(grey.size == SIDE * SIDE && rgb.size == 3) }

    /** Pattern likeness, -1..1 (two flat patches count as alike). */
    fun correlation(o: Fingerprint): Double {
        val a = grey.sumOf { it * it }; val b = o.grey.sumOf { it * it }
        if (a < 1e-12 && b < 1e-12) return 1.0
        if (a < 1e-12 || b < 1e-12) return 0.0
        var dot = 0.0
        for (i in grey.indices) dot += grey[i] * o.grey[i]
        return dot / kotlin.math.sqrt(a * b)
    }

    /** Average-color difference, 0..1 (the largest of the three channel gaps). */
    fun colorDistance(o: Fingerprint): Double = (0 until 3).maxOf { kotlin.math.abs(rgb[it] - o.rgb[it]) }

    fun matches(o: Fingerprint, minCorrelation: Double = MIN_CORRELATION, maxColor: Double = MAX_COLOR): Boolean =
        correlation(o) >= minCorrelation && colorDistance(o) <= maxColor

    companion object {
        const val SIDE = 8
        /** The same thing: its pattern at least this alike ... */
        const val MIN_CORRELATION = 0.6
        /** ... and its average color within this much on every channel. */
        const val MAX_COLOR = 0.12
        /** The whole frame changed this much between two checks: the phone moved (a pan or a turn). */
        const val FRAME_MIN_CORRELATION = 0.5
        const val FRAME_MAX_COLOR = 0.15

        /** From SIDE x SIDE ARGB pixels (a crop scaled down to 8 x 8). */
        fun of(pixels: IntArray): Fingerprint {
            require(pixels.size == SIDE * SIDE)
            val g = DoubleArray(pixels.size)
            val rgb = DoubleArray(3)
            for ((i, p) in pixels.withIndex()) {
                val r = ((p shr 16) and 0xFF) / 255.0; val gr = ((p shr 8) and 0xFF) / 255.0; val b = (p and 0xFF) / 255.0
                g[i] = 0.299 * r + 0.587 * gr + 0.114 * b
                rgb[0] += r; rgb[1] += gr; rgb[2] += b
            }
            for (c in 0 until 3) rgb[c] = rgb[c] / pixels.size.toDouble()
            val mean = g.average()
            for (i in g.indices) g[i] -= mean
            val norm = kotlin.math.sqrt(g.sumOf { it * it })
            if (norm > 1e-6) for (i in g.indices) g[i] /= norm else java.util.Arrays.fill(g, 0.0)
            return Fingerprint(g, rgb)
        }
    }
}

/**
 * Keeps an ID on each unknown thing across the low-rate checks, so a thing is asked about once and its answer
 * stays on it while it is still the same thing. Track IDs are negative so they never meet the spotter tracker's.
 *
 * Fixed the way Matt asked on 12/22 (the iPhone's 37dec37 "remember answers by place" put names on the wrong
 * things when the camera moved): an answer is reused for a new box only when the new crop LOOKS like the named one
 * (Fingerprint), never by place alone; recently-left answers are kept about 5 s, not a minute; the phone moving
 * clears them and sends live names to be checked again; and a live name is dropped and asked again when its box
 * moved or changed size a lot since it was named, or the thing under it no longer looks the same.
 */
class UnknownTracker {
    data class Track(
        val id: Long,
        var rect: Box,
        var hits: Int,           // checks in a row it was seen
        var misses: Int,         // checks in a row it was not
        var asked: Boolean = false,      // the describer was asked about what is in this box now
        var answered: Boolean = false,   // the describer's answer came back
        var name: String? = null,        // the answer; null while unknown or when it was unsure
        var confirmed: Boolean = false,  // reached stableHits once; a missed check or two no longer hides it
        var fingerprint: Fingerprint? = null,  // how the thing looked when it was answered
        var answeredRect: Box? = null,         // where its box was when it was answered
    )

    var matchIoU = 0.3
    /** Seen on this many checks in a row before it is a real thing (not a flicker). */
    var stableHits = 3
    /**
     * QUALITY pacing (Matt 12/22: "It needs to send the picture to the other model faster"): when set, a box near
     * the middle (TeamGeometry.isCentered) is real after this many checks instead (1 while the phone is steady).
     */
    var centerStableHits: Int? = null
    /** Dropped after this many checks in a row without it. */
    var maxMisses = 3
    var smoothing = 0.5
    /** How long an answer is remembered after its thing left the frame, in seconds (about 5, not a minute). */
    var rememberSeconds = 5.0
    /** A live answer is checked again when the box now overlaps where it was answered by less than this ... */
    var movedIoU = 0.5
    /** ... or its area grew or shrank by more than this factor. */
    var resizeFactor = 2.0

    private val list = ArrayList<Track>()
    /** A copy of the tracks now. */
    val tracks: List<Track> get() = list.map { it.copy() }

    private data class Recent(val rect: Box, val name: String?, val fingerprint: Fingerprint, val at: Double)
    private val recent = ArrayList<Recent>()
    val recentCount: Int get() = recent.size

    fun reset() { list.clear(); recent.clear() }

    private fun samePlace(r: Box, b: Box) =
        TeamGeometry.iou(r, b) >= 0.2 || TeamGeometry.covered(b, r) >= 0.5 || TeamGeometry.covered(r, b) >= 0.5

    /** An answer already given for a thing in the same place that also LOOKS the same (live, or left in the last 5 s). */
    private fun knownAnswer(b: Box, look: Fingerprint?): Pair<Boolean, Track?> {
        if (look == null) return false to null
        list.firstOrNull { it.answered && it.fingerprint?.matches(look) == true && samePlace(it.rect, b) }?.let { return true to it }
        recent.lastOrNull { it.fingerprint.matches(look) && samePlace(it.rect, b) }?.let {
            return true to Track(0, it.rect, 0, 0, true, true, it.name, fingerprint = it.fingerprint)
        }
        return false to null
    }

    private fun forget(t: Track) {
        t.asked = false; t.answered = false; t.name = null; t.fingerprint = null; t.answeredRect = null
    }

    /** Whether a live answer no longer fits its box: moved, resized, or the thing under it looks different. */
    private fun answerStale(t: Track, look: Fingerprint?): Boolean {
        val at = t.answeredRect ?: return false
        if (TeamGeometry.iou(at, t.rect) < movedIoU) return true
        val a0 = TeamGeometry.area(at); val a1 = TeamGeometry.area(t.rect)
        if (a0 > 0 && a1 > 0 && (a1 / a0 > resizeFactor || a0 / a1 > resizeFactor)) return true
        val then = t.fingerprint
        return then != null && look != null && !then.matches(look)
    }

    /**
     * One check's unknown boxes at [now] seconds. [lookOf] gives the fingerprint of what is in a box in this frame
     * (null when it can't: then no answer is reused and none is dropped for its look). Returns the tracks after.
     */
    fun update(boxes: List<Box>, now: Double = 0.0, lookOf: (Box) -> Fingerprint? = { null }): List<Track> {
        val unmatched = boxes.toMutableList()
        for (t in list) {
            var bestIndex = -1
            var bestIou = 0.0
            for ((j, b) in unmatched.withIndex()) {
                val v = TeamGeometry.iou(t.rect, b)
                if (v >= matchIoU && v > bestIou) { bestIndex = j; bestIou = v }
            }
            if (bestIndex >= 0) {
                val b = unmatched.removeAt(bestIndex)
                val s = smoothing; val r = t.rect
                t.rect = Box(r.x * s + b.x * (1 - s), r.y * s + b.y * (1 - s), r.w * s + b.w * (1 - s), r.h * s + b.h * (1 - s))
                t.hits += 1
                t.misses = 0
                if (t.hits >= stableHits) t.confirmed = true
                // A name only stays while it still fits what is in the box now.
                if (t.answered && answerStale(t, lookOf(t.rect))) forget(t)
            } else {
                t.misses += 1
                t.hits = 0
            }
        }
        for (t in list) {
            val fp = t.fingerprint
            if (t.misses > maxMisses && t.answered && fp != null) recent.add(Recent(t.rect, t.name, fp, now))
        }
        recent.removeAll { now - it.at > rememberSeconds }
        list.removeAll { it.misses > maxMisses }
        for (b in unmatched) {
            val t = Track(id = nextId.getAndDecrement(), rect = b, hits = 1, misses = 0, confirmed = stableHits <= 1)
            val (found, from) = knownAnswer(b, lookOf(b))
            if (found && from != null) {
                t.asked = true; t.answered = true; t.name = from.name
                t.fingerprint = from.fingerprint; t.answeredRect = b
            }
            list.add(t)
        }
        return tracks
    }

    /** The phone moved (a pan or a turn): what just left is forgotten, and every live name is checked again. */
    fun phoneMoved() {
        recent.clear()
        for (t in list) if (t.answered) forget(t)
    }

    /** The thing just went under a 601 box (the spotter can name it after all): forget it. */
    fun drop(known: (Box) -> Boolean) { list.removeAll { known(it.rect) } }

    /** A real thing, not a flicker: seen on stableHits checks in a row at some point, and not yet gone. */
    fun isStable(t: Track): Boolean = t.confirmed || t.hits >= stableHits ||
        (centerStableHits?.let { t.hits >= it && TeamGeometry.isCentered(t.rect) } ?: false)

    /** What is drawn and spoken: stable things, except ones the describer was unsure about. */
    fun visible(): List<Track> = list.filter { isStable(it) && !(it.answered && it.name == null) }.map { it.copy() }

    fun markAsked(id: Long) { list.firstOrNull { it.id == id }?.asked = true }

    /**
     * The describer's answer lands on its track (if the track is still there and was not sent to be asked again
     * meanwhile). [look] is how the asked crop looked; it is what later boxes must match to reuse the answer.
     */
    fun setName(name: String?, id: Long, look: Fingerprint? = null): Boolean {
        val t = list.firstOrNull { it.id == id } ?: return false
        if (!t.asked) return false   // forgotten while the question ran (moved, resized, phone turned): asked again
        t.answered = true
        t.name = name
        t.fingerprint = look
        t.answeredRect = t.rect
        return true
    }

    fun track(id: Long): Track? = list.firstOrNull { it.id == id }?.copy()

    companion object {
        private val nextId = AtomicLong(-1_000_000L)
    }
}

/**
 * When the describer may be asked, and about what. One question at a time; a gap after each answer as long as
 * the answer took (at least [minGap]), so a slow phone asks less often and the describer never runs flat out.
 * Times are in seconds.
 */
class TeamAskPlanner {
    var minGap = 1.5
    var maxGap = 8.0
    /** After the describer fails (no answer at all), wait this long, doubling each failure in a row up to [maxBackoff]. */
    var firstBackoff = 30.0
    var maxBackoff = 300.0
    var inFlight: Long? = null
        private set
    var nextAllowed = 0.0
        private set
    var lastAnswerSeconds: Double? = null
        private set
    var failures = 0
        private set

    /** FAST phones: one question at a time, always about the stable, never-asked thing nearest the middle. */
    var centerOnly = false

    /**
     * QUALITY pacing (Matt 12/22): a thing not seen on the latest check has left the frame and is not asked (its
     * place in the queue is dropped), and with [centerOnly] the newest thing in the middle is asked before older
     * queued ones. Track IDs count down, so the newest has the smallest ID.
     */
    var qualityPacing = false

    /** How long to wait after an answer that took [seconds]: the same again, inside min..max, doubled when hot. */
    fun gap(afterAnswerTaking: Double, hot: Boolean): Double {
        val g = min(maxGap, max(minGap, afterAnswerTaking))
        return if (hot) min(maxGap * 2, g * 2) else g
    }

    /** The track to ask about now, or null. */
    fun next(now: Double, tracks: List<UnknownTracker.Track>, isStable: (UnknownTracker.Track) -> Boolean): UnknownTracker.Track? {
        if (inFlight != null || now < nextAllowed) return null
        var open = tracks.filter { !it.asked && it.name == null && isStable(it) }
        if (qualityPacing) open = open.filter { it.misses == 0 }
        if (centerOnly) {
            if (qualityPacing) open.filter { TeamGeometry.isCentered(it.rect) }.minByOrNull { it.id }?.let { return it }
            return TeamGeometry.nearestCenter(open)
        }
        return open.maxByOrNull { TeamGeometry.priority(it.rect) }
    }

    fun began(id: Long) { inFlight = id }

    fun finished(now: Double, seconds: Double, hot: Boolean) {
        inFlight = null
        failures = 0
        lastAnswerSeconds = seconds
        nextAllowed = now + gap(seconds, hot)
    }

    /** The describer gave no answer (model missing or failed): try again later, never give up for the session. */
    fun failed(now: Double) {
        inFlight = null
        failures += 1
        nextAllowed = now + min(maxBackoff, firstBackoff * 2.0.pow(failures - 1))
    }

    /** An answer to a question asked before the last reset: the question is over, nothing else changes. */
    fun finishedStale() { inFlight = null }

    /** A fresh start. A question still running keeps [inFlight] set, so a new one never runs beside it. */
    fun reset() { nextAllowed = 0.0; lastAnswerSeconds = null; failures = 0 }
}

/** The describer's reply turned into a name to say, or null to stay silent. Same rules as the iPhone. */
object DescriberAnswer {
    const val SYSTEM = "You name objects for a blind person. Answer with the name only."
    const val QUESTION = "What is the main object in this picture? Answer with its name in 1 to 3 words. If you are not sure, answer unsure."

    private val unsureMarks = listOf(
        "unsure", "not sure", "unknown", "can't", "cannot", "can not", "unclear",
        "i don't", "i do not", "sorry", "no object", "nothing", "not clear", "hard to",
    )
    private val emptyNames = setOf(
        "object", "objects", "thing", "things", "item", "items", "something", "image", "picture", "photo",
        "blur", "blurry", "darkness", "dark", "light", "shadow", "shadows", "background", "surface", "texture",
        "pattern", "wall", "walls", "floor", "ceiling", "ground", "sky", "room", "corner", "none", "n/a",
    )
    private val colors = setOf(
        "white", "black", "gray", "grey", "red", "orange", "yellow", "green", "blue", "purple", "pink", "brown",
        "beige", "tan", "and", "multicolored", "colorful",
    )
    private val describers = colors + setOf(
        "silver", "gold", "dark", "light", "bright", "clear", "transparent", "shiny", "metal", "metallic", "plastic",
        "wooden", "wood", "glass", "paper", "fabric", "cloth", "rubber", "stone", "small", "large", "big", "little",
        "tiny", "round", "square", "flat", "tall", "long", "short", "thin", "thick",
    )
    private val placeholderHeads = setOf(
        "object", "objects", "thing", "things", "item", "items", "stuff", "shape", "shapes", "blob", "material",
    )
    private val shapeHeads = setOf(
        "cylinder", "sphere", "cube", "rectangle", "circle", "oval", "triangle", "piece", "pieces",
    )
    private const val PLAIN = "abcdefghijklmnopqrstuvwxyz0123456789 -'’"
    private val marks = Regex("\\p{Mn}+")

    /** True for a name that would only confuse when spoken (12/18 photo replay: "l阔窗", "white object"). */
    fun isGarbled(name: String): Boolean {
        val folded = marks.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "").lowercase()
        if (folded.any { it !in PLAIN }) return true
        val words = folded.split(" ").filter { it.isNotEmpty() }
        val head = words.lastOrNull() ?: return true
        if (words.all { it in colors }) return true
        if (words.size >= 2 && head in placeholderHeads) return true
        return words.size >= 2 && head in shapeHeads && words.dropLast(1).all { it in describers }
    }

    private fun isNewline(c: Char) = c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C' || c == '\u0085' ||
        c == ' ' || c == ' '

    fun name(raw: String): String? {
        var s = raw.lowercase()
        val think = s.lastIndexOf("</think>")
        if (think >= 0) s = s.substring(think + "</think>".length)
        s = s.splitBy(::isNewline).firstOrNull { it.isNotBlank() } ?: ""
        if (unsureMarks.any { s.contains(it) }) return null
        val leads = listOf(
            "answer:", "name:", "object:", "it's ", "it’s ", "it is ", "this is ", "that is ", "the object is ",
            "the main object is ", "i see ",
        )
        val edge = " \t\"'“”‘’*`"
        while (true) {
            val before = s
            s = s.trim { it in edge || Character.isSpaceChar(it) }
            for (lead in leads) if (s.startsWith(lead)) s = s.substring(lead.length)
            if (s == before) break
        }
        s = s.trim { !(it.isLetterOrDigit() || it == '-' || it == '\'') }
        s = s.replace("\"", "").replace("*", "")
        val cut = s.indexOfFirst { it in ".,;:!?(" }
        if (cut >= 0) s = s.substring(0, cut)
        val words = s.split(' ', '\t').filter { it.isNotEmpty() }.toMutableList()
        while (words.isNotEmpty() && words.first() in setOf("a", "an", "the", "some")) words.removeAt(0)
        if (words.size !in 1..3) return null
        val name = words.joinToString(" ")
        if (name.length < 2 || name.length > 32 || name in emptyNames || name.none { it.isLetter() } || isGarbled(name)) return null
        return name
    }

    private fun String.splitBy(isSep: (Char) -> Boolean): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (c in this) if (isSep(c)) { out.add(cur.toString()); cur.setLength(0) } else cur.append(c)
        out.add(cur.toString())
        return out
    }
}
