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
 * How a thing looks, coarsely: the average colour of each cell of a small grid over its box (Matt 12/22: names
 * stuck to the wrong things as the camera moved, "it's still saying it's a toilet" while pointed at a hairbrush).
 * A name is kept or reused only while the thing under the box still looks like the thing that was named.
 * Same as the iPhone's Look (231f908), same numbers.
 */
class Look(val values: FloatArray, val embedded: Boolean = false) {
    fun matches(other: Look): Boolean = distance(this, other) <= if (embedded) SAME_EMBEDDING else SAME_THING

    override fun equals(other: Any?) = other is Look && other.embedded == embedded && other.values.contentEquals(values)
    override fun hashCode() = values.contentHashCode() * 31 + embedded.hashCode()

    companion object {
        /** Cells across and down. */
        const val GRID = 4
        /** Colour looks: mean difference (0..1 per channel) at or under which two looks are the same thing. */
        const val SAME_THING = 0.12f
        /**
         * Embedded looks (12/23 review: a colour grid can't tell a white printer from a white nightstand, and an
         * exposure change flips it): cosine distance at or under which two crops are the same thing. Picked from
         * 220 real outline crops of the 12/19 photo set: 88% of the same thing under exposure, contrast, white
         * balance, 8% box shifts and low resolution stays under it (the rest are asked again, never misnamed);
         * 0.9% of different things with the same colours fall under it (the colour grid calls all 1,001 the same).
         */
        const val SAME_EMBEDDING = 0.20f

        /** Colour looks: mean absolute difference. Embedded looks (unit vectors): 1 - cosine. Mixed kinds: 1. */
        fun distance(a: Look, b: Look): Float {
            if (a.values.size != b.values.size || a.values.isEmpty() || a.embedded != b.embedded) return 1f
            if (a.embedded) {
                var dot = 0f
                for (i in a.values.indices) dot += a.values[i] * b.values[i]
                return 1f - dot
            }
            var sum = 0f
            for (i in a.values.indices) sum += kotlin.math.abs(a.values[i] - b.values[i])
            return sum / a.values.size
        }
    }
}

/** A small picture of the whole frame (about 96 px wide), made once per check; looks are read from it on the CPU. */
class Thumb(val width: Int, val height: Int, /** ARGB ints, row by row from the top. */ val argb: IntArray) {
    /** The look of [rect] (top-left normalised), or null when it covers less than one pixel a cell. */
    fun look(rect: Box, grid: Int = Look.GRID): Look? {
        val r = rect.intersection(Box.UNIT) ?: return null
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        val x0 = kotlin.math.floor(r.x * width).toInt(); val x1 = kotlin.math.ceil(r.maxX * width).toInt()
        val y0 = kotlin.math.floor(r.y * height).toInt(); val y1 = kotlin.math.ceil(r.maxY * height).toInt()
        val w = min(width, x1) - x0; val h = min(height, y1) - y0
        if (w < grid || h < grid) return null
        val values = FloatArray(grid * grid * 3)
        for (gy in 0 until grid) {
            val ya = y0 + gy * h / grid; val yb = y0 + (gy + 1) * h / grid
            for (gx in 0 until grid) {
                val xa = x0 + gx * w / grid; val xb = x0 + (gx + 1) * w / grid
                var sr = 0; var sg = 0; var sb = 0
                for (y in ya until yb) for (x in xa until xb) {
                    val p = argb[y * width + x]
                    sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
                }
                val n = max(1, (yb - ya) * (xb - xa)) * 255f
                val c = (gy * grid + gx) * 3
                values[c] = sr / n; values[c + 1] = sg / n; values[c + 2] = sb / n
            }
        }
        return Look(values)
    }

    /** The whole frame's look (a finer grid), to notice the phone being turned to a new view. */
    val sceneLook: Look? get() = look(Box.UNIT, 8)
}

/**
 * Where the phone points: its attitude as a unit quaternion (x, y, z, w), from Android's game rotation vector
 * (gyro + accelerometer, no compass). The angle between two headings is how far the phone turned between them, so
 * hand shake that comes back to where it was is not a turn. The iPhone uses CoreMotion's attitude the same way.
 */
class Heading(val x: Double, val y: Double, val z: Double, val w: Double) {
    companion object {
        /** Radians between two headings; 0 when either is missing. */
        fun angle(a: Heading?, b: Heading?): Double {
            if (a == null || b == null) return 0.0
            val dot = kotlin.math.abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w).coerceAtMost(1.0)
            return 2 * kotlin.math.acos(dot)
        }

        /** Turned [radians] about the vertical (tests). */
        fun yaw(radians: Double) = Heading(0.0, 0.0, kotlin.math.sin(radians / 2), kotlin.math.cos(radians / 2))
    }
}

/**
 * Keeps an ID on each unknown thing across the low-rate checks, so a thing is asked about once and its answer
 * stays on it, but only while it is the same thing: each answer keeps the look of what was named (Look), and a box
 * that now shows something else loses the name and is asked about fresh. Port of the iPhone's UnknownTracker at
 * d5e14f9 (12/22 fixes: look-checked names, 5 s memory, new-view recheck, QUALITY's quicker first check).
 * Track IDs are negative so they never meet the spotter tracker's (positive) IDs.
 */
class UnknownTracker {
    data class Track(
        val id: Long,
        var rect: Box,
        var hits: Int,                 // checks in a row it was seen
        var misses: Int,               // checks in a row it was not
        var asked: Boolean = false,    // the describer was asked about what is in this box now
        var answered: Boolean = false, // the describer's answer came back
        var name: String? = null,      // the answer; null while unknown or when it was unsure
        var confirmed: Boolean = false, // reached stableHits once; a missed check or two no longer hides it
        /** How the thing looked when it was named (or when the answer was last checked against it). */
        var look: Look? = null,
        /** Where it was when named; a big move or size change with no look to check against loses the name. */
        var namedRect: Box? = null,
        /** How the box looked on the last check it was seen. */
        var lastLook: Look? = null,
        /** What was in the box when the describer was asked (its answer is only for that). */
        var askedLook: Look? = null,
        var askedRect: Box? = null,
        /** The phone moved to a new view: the name must be checked against the thing's look before it is kept. */
        var needsRecheck: Boolean = false,
        /** The check it first appeared on (QUALITY asks the newest thing in the middle first). */
        var born: Int = 0,
        /** Where the phone pointed when the name was given or last checked; turned past TeamPace.SLOW_PAN since,
         *  the name is held back until its look checks out, and dropped after maxRecheckWaits checks without one. */
        var namedHeading: Heading? = null,
        /** Where the phone pointed on the last check this box was seen (so a name given without a heading of its
         *  own still knows where it was given, the iPhone's lastHeading). */
        var lastHeading: Heading? = null,
        /** Checks the name has waited for its look since it was sent to be checked again. */
        var recheckWaits: Int = 0,
        /** Where the phone pointed and the whole frame's look when the describer was asked (a late answer is
         *  checked against them), and whether the box was missed by a check since. */
        var askedHeading: Heading? = null,
        var askedScene: Look? = null,
        var missedSinceAsked: Boolean = false,
    )

    /** What became of an answer when it came back. */
    enum class Landing { LANDED, GONE, THING_CHANGED }

    var matchIoU = 0.3
    /** Seen on this many checks in a row before it is a real thing (not a flicker). */
    var stableHits = 3
    /** Dropped after this many checks in a row without it. */
    var maxMisses = 3
    var smoothing = 0.5
    /** How long an answer is remembered after its thing left the frame, in seconds (a minute until 12/22). */
    var rememberSeconds = 5.0
    /** Checks a name may wait for its look after a turn or a big move before it is dropped (the iPhone's 3). */
    var maxRecheckWaits = 3

    private val list = ArrayList<Track>()
    /** A copy of the tracks now. */
    val tracks: List<Track> get() = list.map { it.copy() }

    private data class Recent(val rect: Box, val name: String?, val look: Look, val time: Double, val heading: Heading?)
    private val recent = ArrayList<Recent>()
    val recentCount: Int get() = recent.size
    /** Names taken off boxes on the last update because the thing under them changed (for the team log). */
    var lastForgotten = 0
        private set
    private var checkCount = 0

    fun reset() { list.clear(); recent.clear(); checkCount = 0; lastForgotten = 0 }

    private fun knownAnswer(b: Box, look: Look?, heading: Heading?): Triple<Boolean, String?, Look?> {
        if (look == null) return Triple(false, null, null)
        list.firstOrNull {
            it.answered && !it.needsRecheck && samePlace(it.rect, b) && (it.look?.matches(look) ?: false) &&
                Heading.angle(it.namedHeading, heading) <= TeamPace.SLOW_PAN
        }
            ?.let { return Triple(true, it.name, it.look) }
        // An answer that just left is reused only facing the same way (not for a look-alike across the room).
        recent.lastOrNull { samePlace(it.rect, b) && it.look.matches(look) && Heading.angle(it.heading, heading) <= TeamPace.SLOW_PAN }
            ?.let { return Triple(true, it.name, it.look) }
        return Triple(false, null, null)
    }

    private fun forget(t: Track) {
        t.asked = false; t.answered = false; t.name = null; t.look = null; t.namedRect = null
        t.askedLook = null; t.askedRect = null; t.needsRecheck = false
        t.namedHeading = null; t.recheckWaits = 0; t.askedHeading = null; t.askedScene = null; t.missedSinceAsked = false
        lastForgotten += 1
    }

    /**
     * One check's unknown boxes and, in the same order, how each looks (null when it could not be read). [now] is
     * the check's real time in seconds (the team passes its clock; tests without one get a third of a second a
     * check). [heading] is where the phone points now (null without a rotation sensor). Returns the tracks after.
     */
    fun update(boxes: List<Box>, looks: List<Look?> = emptyList(), now: Double? = null, heading: Heading? = null): List<Track> {
        checkCount += 1
        lastForgotten = 0
        val time = now ?: (checkCount / 3.0)
        val unmatched = boxes.mapIndexed { i, b -> b to looks.getOrNull(i) }.toMutableList()
        for (t in list) {
            var bestIndex = -1
            var bestIou = 0.0
            for ((j, b) in unmatched.withIndex()) {
                val v = TeamGeometry.iou(t.rect, b.first)
                if (v >= matchIoU && v > bestIou) { bestIndex = j; bestIou = v }
            }
            if (bestIndex >= 0) {
                val (b, look) = unmatched.removeAt(bestIndex)
                val s = smoothing; val r = t.rect
                t.rect = Box(r.x * s + b.x * (1 - s), r.y * s + b.y * (1 - s), r.w * s + b.w * (1 - s), r.h * s + b.h * (1 - s))
                t.hits += 1
                t.misses = 0
                t.lastLook = look
                t.lastHeading = heading ?: t.lastHeading
                if (t.hits >= stableHits) t.confirmed = true
                if (t.answered) recheck(t, b, look, heading)
            } else {
                t.misses += 1
                t.hits = 0
                if (t.asked && !t.answered) t.missedSinceAsked = true
            }
        }
        for (t in list) {
            val look = t.look
            if (t.misses > maxMisses && t.answered && !t.needsRecheck && look != null) recent.add(Recent(t.rect, t.name, look, time, t.lastHeading ?: t.namedHeading))
        }
        recent.removeAll { time - it.time > rememberSeconds }
        list.removeAll { it.misses > maxMisses }
        for ((b, look) in unmatched) {
            val t = Track(id = nextId.getAndDecrement(), rect = b, hits = 1, misses = 0, confirmed = stableHits <= 1)
            t.lastLook = look
            t.lastHeading = heading
            t.born = checkCount
            val (found, name, knownLook) = knownAnswer(b, look, heading)
            if (found) { t.asked = true; t.answered = true; t.name = name; t.look = knownLook; t.namedRect = b; t.namedHeading = heading }
            list.add(t)
        }
        return tracks
    }

    /**
     * A named track was seen again: keep its name only if it is still the same thing (the iPhone's recheck at
     * a8d4d45). With a look: it must match the named look, else the name goes; a match re-anchors the check.
     * Without one: a turn past SLOW_PAN or a big move holds the name back, and it goes after maxRecheckWaits checks.
     */
    private fun recheck(t: Track, box: Box, look: Look?, heading: Heading?) {
        if (Heading.angle(t.namedHeading, heading) > TeamPace.SLOW_PAN) t.needsRecheck = true
        if (look != null) {
            val named = t.look
            if (named == null || !named.matches(look)) { forget(t); return }
            t.needsRecheck = false
            t.recheckWaits = 0
            t.namedHeading = heading ?: t.namedHeading
            t.namedRect = box
            return
        }
        val at = t.namedRect
        if (at != null && movedFar(at, box)) t.needsRecheck = true
        if (t.needsRecheck) {
            t.recheckWaits += 1
            if (t.recheckWaits > maxRecheckWaits) forget(t)
        }
    }

    /**
     * The question about this track could not go out (its crop couldn't be made) or the describer failed: it is
     * no longer "asked", so it is asked again once the planner's back-off allows (12/23 review: it used to stay
     * asked-but-unanswered forever and was never named).
     */
    fun unask(id: Long) {
        val t = list.firstOrNull { it.id == id } ?: return
        if (t.answered) return
        t.asked = false; t.askedLook = null; t.askedRect = null; t.askedScene = null; t.askedHeading = null
        t.missedSinceAsked = false
    }

    /** The look of what the describer is shown, made outside the lock after [markAsked]. */
    fun setAskedLook(id: Long, look: Look?) {
        val t = list.firstOrNull { it.id == id } ?: return
        if (!t.asked || t.answered || look == null) return
        t.lastLook = look
        t.askedLook = look
    }

    /** Whether an answer that just left sits at [b] (so a new box there needs its look made). */
    fun hasRecentAt(b: Box): Boolean = recent.any { samePlace(it.rect, b) }

    /** The phone was turned to a new view: answers for things that left are forgotten, names on screen checked again. */
    fun sceneChanged() {
        recent.clear()
        for (t in list) if (t.answered) t.needsRecheck = true
    }

    /** The thing just went under a 601 box (the spotter can name it after all): forget it. */
    fun drop(known: (Box) -> Boolean) { list.removeAll { known(it.rect) } }

    /** A real thing, not a flicker. */
    fun isStable(t: Track): Boolean = t.confirmed || t.hits >= stableHits

    /** What is drawn and spoken: stable things, except unsure ones and names waiting to be checked after a new view. */
    fun visible(): List<Track> = list.filter { isStable(it) && !(it.answered && it.name == null) }.map { t ->
        if (t.needsRecheck) t.copy(name = null) else t.copy()
    }

    /**
     * The describer is asked about this track now: what the box shows now is what the answer will be for. [scene]
     * and [turn] are the whole frame's look and the phone's turn now, so a late answer can tell the view drifted.
     */
    fun markAsked(id: Long, scene: Look? = null, heading: Heading? = null, look: Look? = null) {
        val t = list.firstOrNull { it.id == id } ?: return
        t.asked = true
        if (look != null) t.lastLook = look
        t.askedLook = t.lastLook
        t.askedRect = t.rect
        t.askedScene = scene
        t.askedHeading = heading ?: t.lastHeading
        t.missedSinceAsked = false
    }

    /**
     * The describer's answer lands on its track, if the track is still there and still shows what was asked about.
     * Not used (asked again) when the box was missed by a check since the crop was sent, the view drifted since
     * (whole-frame look past TeamPace.DRIFT or a turn past SLOW_PAN), or the thing in the box looks different now.
     */
    fun land(name: String?, id: Long, scene: Look? = null, heading: Heading? = null): Landing {
        val t = list.firstOrNull { it.id == id } ?: return Landing.GONE
        val asked = t.askedLook; val now = t.lastLook
        val askedScene = t.askedScene; val askedRect = t.askedRect
        val drifted = (askedScene != null && scene != null && Look.distance(askedScene, scene) > TeamPace.DRIFT) ||
            Heading.angle(t.askedHeading, heading) > TeamPace.SLOW_PAN
        val jumped = askedRect != null && movedFar(askedRect, t.rect)
        if (t.missedSinceAsked || drifted || jumped) { forget(t); return Landing.THING_CHANGED }
        if (asked != null && now != null && !asked.matches(now)) { forget(t); return Landing.THING_CHANGED }
        if (asked == null && t.needsRecheck) { forget(t); return Landing.THING_CHANGED }
        t.asked = true
        t.answered = true
        t.name = name
        t.look = t.askedLook ?: t.lastLook
        t.namedRect = t.askedRect ?: t.rect
        t.namedHeading = t.askedHeading ?: t.lastHeading ?: heading
        t.recheckWaits = 0
        t.needsRecheck = false
        return Landing.LANDED
    }

    /** [land] for callers that only need to know whether it landed. */
    fun setName(name: String?, id: Long): Boolean = land(name, id) == Landing.LANDED

    fun track(id: Long): Track? = list.firstOrNull { it.id == id }?.copy()

    companion object {
        private val nextId = AtomicLong(-1_000_000L)

        fun samePlace(r: Box, b: Box) =
            TeamGeometry.iou(r, b) >= 0.2 || TeamGeometry.covered(b, r) >= 0.5 || TeamGeometry.covered(r, b) >= 0.5

        /** The box moved more than half its size or grew or shrank more than twice since [a]. */
        fun movedFar(a: Box, b: Box): Boolean {
            val size = max(max(a.w, a.h), 0.0001)
            val moved = hypot(a.midX - b.midX, a.midY - b.midY) / size
            val areaA = TeamGeometry.area(a); val areaB = TeamGeometry.area(b)
            if (areaA <= 0 || areaB <= 0) return true
            val ratio = areaB / areaA
            return moved > 0.5 || ratio > 2 || ratio < 0.5
        }
    }
}

/**
 * How fast the team works (Matt 12/22: "It needs to send the picture to the other model faster"). QUALITY on a cool
 * phone goes quicker; FAST and BASIC keep the 12/19 pace. The iPhone's TeamPace (d5e14f9), same numbers.
 */
object TeamPace {
    const val QUALITY_COOL_GAP = 0.1
    const val QUALITY_WARM_GAP = 0.6
    const val QUALITY_CHECKS_PER_SECOND = 5.0
    const val CHECKS_PER_SECOND = 3.0
    const val QUALITY_OUTLINER_DUTY = 2.0
    const val OUTLINER_DUTY = 3.0
    /**
     * A slow pan: the phone points this far (radians, about 17 degrees, the iPhone's maxTurn) from where it pointed
     * when a name was given, though no single moment was a quick turn and the frame never changed 0.18 at once.
     * The name is checked again (12/23 review); a late answer from before such a turn is not used.
     */
    const val SLOW_PAN = 0.30
    /** A late answer is not used when the whole frame's look moved this much since its crop was sent. */
    const val DRIFT = 0.10f
    /** Gyro over this (rad/s): a quick turn, counted as a new view for the name check. */
    const val TURNING_ROTATION = 1.2
    /** Near the middle: the box centre within this of the frame's middle on both axes. */
    const val MIDDLE = 0.2

    /** Cool = Android thermal status NONE only (12/23 review); LIGHT already counts as warm. */
    fun isCool(t: Thermal) = t == Thermal.NOMINAL
    fun nearMiddle(r: Box) = kotlin.math.abs(r.midX - 0.5) <= MIDDLE && kotlin.math.abs(r.midY - 0.5) <= MIDDLE

    fun minGap(level: PhoneLevel, outlining: Boolean, thermal: Thermal): Double {
        if (level != PhoneLevel.QUALITY || !outlining) return TeamAskPlanner().minGap
        return if (isCool(thermal)) QUALITY_COOL_GAP else QUALITY_WARM_GAP
    }

    /** Checks a thing must be seen before it is asked: 2 at QUALITY anywhere in the frame (no one-check shortcut in the
     *  middle, 12/23 review), 3 at FAST, the iPhone's numbers. */
    fun stableHits(level: PhoneLevel) = if (level == PhoneLevel.QUALITY) 2 else 3

    fun checkInterval(level: PhoneLevel, outlinerSeconds: Double?, thermal: Thermal): Double {
        val quick = level == PhoneLevel.QUALITY && isCool(thermal)
        val base = 1 / (if (quick) QUALITY_CHECKS_PER_SECOND else CHECKS_PER_SECOND)
        val s = outlinerSeconds ?: return base
        return max(base, (if (quick) QUALITY_OUTLINER_DUTY else OUTLINER_DUTY) * s)
    }
}

/**
 * When the describer may be asked, and about what. One question at a time; a gap after each answer as long as
 * the answer took (at least [minGap]), so a slow phone asks less often. Times are in seconds.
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
    /** QUALITY: the newest thing near the middle (where the person just pointed) is asked before older outlines. */
    var newestNearMiddleFirst = false

    fun gap(afterAnswerTaking: Double, hot: Boolean): Double {
        val g = min(maxGap, max(minGap, afterAnswerTaking))
        return if (hot) min(maxGap * 2, g * 2) else g
    }

    fun next(now: Double, tracks: List<UnknownTracker.Track>, isStable: (UnknownTracker.Track) -> Boolean): UnknownTracker.Track? {
        if (inFlight != null || now < nextAllowed) return null
        // Only things seen on this check: one that left the frame would be asked about with a crop of what is there now.
        val open = tracks.filter { !it.asked && it.name == null && it.misses == 0 && isStable(it) }
        if (newestNearMiddleFirst) {
            open.filter { TeamPace.nearMiddle(it.rect) }
                .maxWithOrNull(compareBy<UnknownTracker.Track> { it.born }.thenBy { TeamGeometry.priority(it.rect) })
                ?.let { return it }
        }
        if (centerOnly) return TeamGeometry.nearestCenter(open)
        return open.maxByOrNull { TeamGeometry.priority(it.rect) }
    }

    fun began(id: Long) { inFlight = id }

    fun finished(now: Double, seconds: Double, hot: Boolean) {
        inFlight = null
        failures = 0
        lastAnswerSeconds = seconds
        nextAllowed = now + gap(seconds, hot)
    }

    fun failed(now: Double) {
        inFlight = null
        failures += 1
        nextAllowed = now + min(maxBackoff, firstBackoff * 2.0.pow(failures - 1))
    }

    fun finishedStale() { inFlight = null }

    /** The phone was turned to a new view: the next question may go at once, about what is in front of it now. */
    fun sceneChanged(now: Double) { nextAllowed = min(nextAllowed, now) }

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

/**
 * The 601's boxes over the last second (12/23 review: a 601 object flickering under its threshold for a frame or two
 * also became a team unknown and was said twice). A place the 601 named within [keepSeconds] still counts as the 601's.
 */
class RecentSpotterBoxes(private val keepSeconds: Double = 1.0) {
    private val seen = ArrayList<Pair<Double, List<Box>>>()

    fun add(boxes: List<Box>, now: Double) {
        seen.add(now to boxes)
        seen.removeAll { now - it.first > keepSeconds }
    }

    /** Every 601 box seen in the last [keepSeconds] before [now]. */
    fun within(now: Double): List<Box> = seen.filter { now - it.first <= keepSeconds }.flatMap { it.second }

    fun clear() = seen.clear()
}

/**
 * Who waits for the outliner download (12/23 review: a callback was added on every 3 s ask, about 1,200 an hour,
 * each holding a stopped team). One callback per owner, replaced not added, and removed when the owner stops.
 */
class ReadyCallbacks {
    private val byOwner = LinkedHashMap<Any, () -> Unit>()

    @Synchronized fun put(owner: Any, cb: () -> Unit) { byOwner[owner] = cb }
    @Synchronized fun remove(owner: Any) { byOwner.remove(owner) }
    @Synchronized fun size() = byOwner.size
    /** All callbacks, once; the list is empty afterwards. */
    @Synchronized fun drain(): List<() -> Unit> = byOwner.values.toList().also { byOwner.clear() }
}

/**
 * When the phone self-test may start (12/23 review): once per launch, but a test skipped because the moment was not
 * fair (hot, Battery Saver, in the background) is tried again [retrySeconds] later the same launch.
 */
class SelfTestGate(private val retrySeconds: Double = 60.0) {
    private var started = false
    private var notBefore = 0.0

    @Synchronized fun tryStart(now: Double): Boolean {
        if (started || now < notBefore) return false
        started = true
        return true
    }

    @Synchronized fun skipped(now: Double) { started = false; notBefore = now + retrySeconds }
}
