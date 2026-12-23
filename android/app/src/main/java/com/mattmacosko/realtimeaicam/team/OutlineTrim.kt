package com.mattmacosko.realtimeaicam.team

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

// The outliner at QUALITY (Matt 12/19): "the yolo that does all the objects but then it goes over to the other
// helper and it labels all the objects that were segmented".
//
// Port of the iPhone's OutlineTrim.swift: YOLOE (prompt-free, its own labels ignored) outlines every separate
// thing; these plain-code rules trim the outlines (the 12/19 photo test's "trim combo", same numbers); the 601
// names the ones it already has; the describer names the rest, nearest the middle first. No camera, model or
// clock here, so every rule has a JVM unit test (OutlineTrimTest).

/** An outline's mask on the outliner's 160 x 160 grid (its 640 px letterboxed input, one cell per 4 px). */
class OutlineMask(val width: Int, val height: Int, val bits: BooleanArray) {
    init { require(bits.size == width * height) }

    /** Cells set. */
    val area: Int = bits.count { it }

    /** Cells set in both. */
    fun overlap(o: OutlineMask): Int {
        if (o.width != width || o.height != height) return 0
        var n = 0
        for (i in bits.indices) if (bits[i] && o.bits[i]) n++
        return n
    }

    override fun equals(other: Any?): Boolean =
        other is OutlineMask && other.width == width && other.height == height && other.bits.contentEquals(bits)

    override fun hashCode(): Int = 31 * (31 * width + height) + bits.contentHashCode()

    companion object {
        val EMPTY = OutlineMask(0, 0, BooleanArray(0))

        /** Every cell in columns x0 until x1 and rows y0 until y1 (tests, and a box with no mask). */
        fun block(width: Int, height: Int, x0: Int, y0: Int, x1: Int, y1: Int): OutlineMask {
            val b = BooleanArray(width * height)
            for (y in maxOf(0, y0) until minOf(height, y1)) for (x in maxOf(0, x0) until minOf(width, x1)) b[y * width + x] = true
            return OutlineMask(width, height, b)
        }
    }
}

/** One thing the outliner traced. [box] is normalised to the frame the 601 looks at, origin top left. */
data class Outline(val box: Box, val score: Float, val mask: OutlineMask)

/** The photo test's numbers (outline.py for the selection, combo.json T2 + T3 + T4 for the trims). */
object OutlineRules {
    /** The outliner's floor before selection. */
    const val FLOOR_SCORE = 0.001f
    /** Shorter side under this many pixels of the frame: not a thing. */
    const val MIN_SIDE_PIXELS = 12.0
    /** Class-agnostic overlap between kept boxes (NMS 0.6, the higher score stays). */
    const val SELECT_IOU = 0.6
    /** At most this many outlines a frame, highest scores first. */
    const val MAX_OUTLINES = 12
    /** T4: an outline scoring under this is dropped. */
    const val MIN_SCORE = 0.3f
    /** T2: the smaller of two outlines goes when this share of its mask lies inside the other's ... */
    const val MERGE_CONTAIN = 0.6
    /** ... or when the two masks overlap at this IoU or more. */
    const val MERGE_IOU = 0.5
    /** T3: an outline on one of the 601's boxes at this box IoU or more is the 601's. */
    const val SPOTTER_IOU = 0.5
    /** The describer's crop (box + 15% margin) under this many pixels on a side is never asked. */
    const val MIN_CROP_PIXELS = 48.0
    /** An outline over this share of the frame (a wall, the floor) is never asked. */
    const val MAX_AREA = 0.6
}

object OutlineTrim {
    /** What one outliner frame became, for the team log and the tracker. */
    data class Result(
        var raw: Int = 0,
        var selected: Int = 0,
        var lowScore: Int = 0,
        var merged: Int = 0,
        var by601: Int = 0,
        var tooSmall: Int = 0,
        var knownTo601: Int = 0,
        var tooBig: Int = 0,
        var forDescriber: List<Box> = emptyList(),
    )

    /** Every outline over the floor, highest score first; skip slivers and overlaps at IoU 0.6; stop at 12. */
    fun select(raw: List<Outline>, frameWidth: Int, frameHeight: Int): List<Outline> {
        val fw = frameWidth.toDouble(); val fh = frameHeight.toDouble()
        val kept = ArrayList<Outline>()
        for (o in raw.filter { it.score >= OutlineRules.FLOOR_SCORE }.sortedByDescending { it.score }) {
            if (o.box.w * fw < OutlineRules.MIN_SIDE_PIXELS || o.box.h * fh < OutlineRules.MIN_SIDE_PIXELS) continue
            if (kept.any { TeamGeometry.iou(it.box, o.box) >= OutlineRules.SELECT_IOU }) continue
            kept.add(o)
            if (kept.size >= OutlineRules.MAX_OUTLINES) break
        }
        return kept
    }

    data class Trimmed(val kept: List<Outline>, val lowScore: Int, val merged: Int)

    /** T4 then T2 on the masks (so a fan on a dresser stays its own thing). */
    fun trim(selected: List<Outline>): Trimmed {
        val scored = selected.filter { it.score >= OutlineRules.MIN_SCORE }
        val drop = HashSet<Int>()
        for (a in scored.indices) {
            for (b in scored.indices) {
                if (b <= a) continue
                val (small, big) = if (scored[a].mask.area <= scored[b].mask.area) a to b else b to a
                if (small in drop || big in drop || scored[small].mask.area == 0) continue
                val inter = scored[a].mask.overlap(scored[b].mask).toDouble()
                val union = (scored[a].mask.area + scored[b].mask.area).toDouble() - inter
                if (inter / scored[small].mask.area >= OutlineRules.MERGE_CONTAIN ||
                    (union > 0 && inter / union >= OutlineRules.MERGE_IOU)
                ) drop.add(small)
            }
        }
        val kept = scored.indices.filter { it !in drop }.map { scored[it] }
        return Trimmed(kept, selected.size - scored.size, drop.size)
    }

    /** T3: whether a 601 box sits on this outline (box IoU 0.5 or more). */
    fun isSpotters(box: Box, spotter: List<Box>): Boolean = spotter.any { TeamGeometry.iou(box, it) >= OutlineRules.SPOTTER_IOU }

    /** Whether the describer's crop for this box would be big enough to ask about. */
    fun croppable(box: Box, frameWidth: Int, frameHeight: Int): Boolean {
        val c = TeamGeometry.cropRect(box)
        // CGRect.integral: the smallest whole-pixel rect around it.
        val x0 = floor(c.x * frameWidth); val y0 = floor(c.y * frameHeight)
        val x1 = ceil(c.maxX * frameWidth); val y1 = ceil(c.maxY * frameHeight)
        return x1 - x0 >= OutlineRules.MIN_CROP_PIXELS && y1 - y0 >= OutlineRules.MIN_CROP_PIXELS
    }

    /** Nearest the middle of the frame first (Matt: center first); a tie goes to the bigger box. */
    fun centerFirst(boxes: List<Box>): List<Box> {
        fun d(r: Box) = hypot(r.midX - 0.5, r.midY - 0.5)
        return boxes.sortedWith(compareBy<Box> { d(it) }.thenByDescending { TeamGeometry.area(it) })
    }

    /** The whole recipe on one outliner frame. */
    fun run(raw: List<Outline>, spotter: List<Box>, frameWidth: Int, frameHeight: Int): Result {
        val r = Result()
        val floored = raw.filter { it.score >= OutlineRules.FLOOR_SCORE }
        r.raw = floored.size
        val selected = select(floored, frameWidth, frameHeight)
        r.selected = selected.size
        val t = trim(selected)
        r.lowScore = t.lowScore
        r.merged = t.merged
        val left = ArrayList<Box>()
        for (o in t.kept) {
            if (!croppable(o.box, frameWidth, frameHeight)) { r.tooSmall++; continue }
            if (isSpotters(o.box, spotter)) { r.by601++; continue }
            if (TeamGeometry.isKnown(o.box, spotter)) { r.knownTo601++; continue }
            if (TeamGeometry.area(o.box) > OutlineRules.MAX_AREA) { r.tooBig++; continue }
            left.add(o.box)
        }
        r.forDescriber = centerFirst(left)
        return r
    }
}
