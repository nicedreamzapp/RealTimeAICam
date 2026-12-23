package com.mattmacosko.realtimeaicam.team

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** Port of the iPhone's OutlineTrimTests: the 12/19 photo test's trim combo, same numbers. */
class OutlineTrimTest {
    private val g = 160

    private fun outline(x: Double, y: Double, w: Double, h: Double, score: Float, mask: OutlineMask? = null): Outline {
        val m = mask ?: OutlineMask.block(g, g, (x * 160).toInt(), (y * 160).toInt(), ((x + w) * 160).roundToInt(), ((y + h) * 160).roundToInt())
        return Outline(Box(x, y, w, h), score, m)
    }

    @Test fun theNumbersAreThePhotoTests() {
        assertEquals(0.3f, OutlineRules.MIN_SCORE)
        assertEquals(0.6, OutlineRules.MERGE_CONTAIN, 0.0)
        assertEquals(0.5, OutlineRules.MERGE_IOU, 0.0)
        assertEquals(0.5, OutlineRules.SPOTTER_IOU, 0.0)
        assertEquals(0.6, OutlineRules.SELECT_IOU, 0.0)
        assertEquals(12, OutlineRules.MAX_OUTLINES)
        assertEquals(12.0, OutlineRules.MIN_SIDE_PIXELS, 0.0)
        assertEquals(48.0, OutlineRules.MIN_CROP_PIXELS, 0.0)
        assertEquals(0.6, OutlineRules.MAX_AREA, 0.0)
    }

    @Test fun selectionKeepsTwelveHighestAndDropsSlivers() {
        val raw = ArrayList<Outline>()
        for (i in 0 until 20) raw.add(outline((i % 5) * 0.2, (i / 5) * 0.25, 0.15, 0.2, 0.2f + i * 0.04f))
        raw.add(outline(0.5, 0.5, 0.01, 0.3, 0.99f))
        val kept = OutlineTrim.select(raw, 640, 640)
        assertEquals(12, kept.size)
        assertEquals(raw[19].score, kept.first().score)
        assertTrue(kept.none { it.score == 0.99f })
        assertTrue(kept.zipWithNext().all { (a, b) -> a.score >= b.score })
    }

    @Test fun selectionDropsALowerBoxOverlappingAtIoU06() {
        val a = outline(0.1, 0.1, 0.4, 0.4, 0.9f)
        val b = outline(0.12, 0.12, 0.4, 0.4, 0.8f)
        val c = outline(0.3, 0.1, 0.4, 0.4, 0.7f)
        assertEquals(listOf(0.9f, 0.7f), OutlineTrim.select(listOf(b, c, a), 640, 640).map { it.score })
    }

    @Test fun outlinesUnder03Go() {
        val r = OutlineTrim.trim(listOf(outline(0.0, 0.0, 0.2, 0.2, 0.31f), outline(0.5, 0.5, 0.2, 0.2, 0.29f), outline(0.0, 0.6, 0.2, 0.2, 0.3f)))
        assertEquals(listOf(0.31f, 0.3f), r.kept.map { it.score })
        assertEquals(1, r.lowScore)
        assertEquals(0, r.merged)
    }

    @Test fun aPartMostlyInsideABiggerOutlineIsMerged() {
        val dresser = outline(0.1, 0.3, 0.6, 0.5, 0.8f)
        val drawer = outline(0.2, 0.4, 0.2, 0.1, 0.9f)
        val r = OutlineTrim.trim(listOf(drawer, dresser))
        assertEquals(listOf(dresser), r.kept)
        assertEquals(1, r.merged)
    }

    @Test fun twoNearDoublesKeepTheBigger() {
        val a = outline(0.1, 0.1, 0.30, 0.30, 0.9f)
        val b = outline(0.1, 0.1, 0.34, 0.34, 0.5f)
        assertEquals(listOf(b), OutlineTrim.trim(listOf(a, b)).kept)
    }

    @Test fun aFanOnADresserStaysItsOwnThing() {
        val dresser = Outline(Box(0.1, 0.25, 0.6, 0.65), 0.8f, OutlineMask.block(g, g, 16, 80, 112, 144))
        val fan = Outline(Box(0.25, 0.25, 0.2, 0.27), 0.7f, OutlineMask.block(g, g, 40, 40, 72, 82))
        assertTrue(TeamGeometry.covered(fan.box, dresser.box) > 0.999)
        assertEquals(2, OutlineTrim.trim(listOf(dresser, fan)).kept.size)
    }

    @Test fun aDroppedOutlineNoLongerDropsOthers() {
        val big = outline(0.0, 0.0, 0.6, 0.6, 0.9f)
        val r = OutlineTrim.trim(listOf(big, outline(0.05, 0.05, 0.3, 0.3, 0.8f), outline(0.06, 0.06, 0.1, 0.1, 0.7f)))
        assertEquals(listOf(big), r.kept)
        assertEquals(2, r.merged)
    }

    @Test fun theCutoffComesBeforeTheMerge() {
        val part = outline(0.1, 0.1, 0.2, 0.2, 0.6f)
        val r = OutlineTrim.trim(listOf(outline(0.0, 0.0, 0.6, 0.6, 0.2f), part))
        assertEquals(listOf(part), r.kept)
        assertTrue(r.lowScore == 1 && r.merged == 0)
    }

    @Test fun anOutlineOnA601BoxGoesToThe601() {
        assertTrue(OutlineTrim.isSpotters(Box(0.22, 0.31, 0.3, 0.4), listOf(Box(0.2, 0.3, 0.3, 0.4))))
        assertFalse(OutlineTrim.isSpotters(Box(0.4, 0.55, 0.1, 0.1), listOf(Box(0.0, 0.5, 1.0, 0.5))))
    }

    @Test fun theWholeRecipeOnOneFrame() {
        val raw = listOf(
            outline(0.05, 0.05, 0.3, 0.3, 0.9f),
            outline(0.6, 0.6, 0.3, 0.3, 0.8f),
            outline(0.42, 0.42, 0.16, 0.16, 0.7f),
            outline(0.43, 0.43, 0.05, 0.05, 0.75f),
            outline(0.1, 0.6, 0.2, 0.2, 0.1f),
            outline(0.8, 0.05, 0.03, 0.03, 0.6f),
        )
        val r = OutlineTrim.run(raw, listOf(Box(0.05, 0.05, 0.3, 0.3)), 640, 640)
        assertEquals(6, r.raw); assertEquals(6, r.selected); assertEquals(1, r.lowScore); assertEquals(1, r.merged)
        assertEquals(1, r.by601); assertEquals(1, r.tooSmall); assertTrue(r.knownTo601 == 0 && r.tooBig == 0)
        assertEquals(listOf(Box(0.42, 0.42, 0.16, 0.16), Box(0.6, 0.6, 0.3, 0.3)), r.forDescriber)
    }

    @Test fun anOutlineThe601AlreadyCoversIsNotAskedEvenUnder05() {
        val cup = Box(0.4, 0.4, 0.2, 0.2)
        val o = outline(0.48, 0.4, 0.2, 0.2, 0.8f)
        assertFalse(OutlineTrim.isSpotters(o.box, listOf(cup)))
        val r = OutlineTrim.run(listOf(o), listOf(cup), 640, 640)
        assertTrue(r.by601 == 0 && r.knownTo601 == 1 && r.forDescriber.isEmpty())
    }

    @Test fun aSmallThingOnABig601BoxIsStillAsked() {
        val r = OutlineTrim.run(listOf(outline(0.4, 0.5, 0.1, 0.1, 0.8f)), listOf(Box(0.0, 0.4, 1.0, 0.6)), 640, 640)
        assertEquals(1, r.forDescriber.size)
    }

    @Test fun anOutlineOverSixTenthsOfTheFrameIsNotAsked() {
        val wallOnly = OutlineTrim.run(listOf(outline(0.0, 0.0, 0.9, 0.8, 0.9f)), emptyList(), 640, 640)
        assertTrue(wallOnly.tooBig == 1 && wallOnly.forDescriber.isEmpty())
        val shelfOnly = OutlineTrim.run(listOf(outline(0.05, 0.05, 0.75, 0.75, 0.8f)), emptyList(), 640, 640)
        assertTrue(shelfOnly.tooBig == 0 && shelfOnly.forDescriber.size == 1)
    }

    @Test fun cropsUnder48PixelsAreNeverAsked() {
        assertFalse(OutlineTrim.croppable(Box(0.5, 0.5, 0.03, 0.03), 640, 640))
        assertTrue(OutlineTrim.croppable(Box(0.5, 0.5, 0.06, 0.06), 1080, 1080))
    }

    @Test fun centerFirstThenBigger() {
        val corner = Box(0.0, 0.0, 0.2, 0.2); val middle = Box(0.45, 0.45, 0.1, 0.1); val side = Box(0.7, 0.4, 0.2, 0.2)
        assertEquals(listOf(middle, side, corner), OutlineTrim.centerFirst(listOf(corner, side, middle)))
        val smallMid = Box(0.4375, 0.4375, 0.125, 0.125); val bigMid = Box(0.25, 0.25, 0.5, 0.5)
        assertEquals(listOf(bigMid, smallMid), OutlineTrim.centerFirst(listOf(smallMid, bigMid)))
    }

    @Test fun maskOverlapCountsSharedCells() {
        val a = OutlineMask.block(10, 10, 0, 0, 5, 5); val b = OutlineMask.block(10, 10, 3, 3, 8, 8)
        assertTrue(a.area == 25 && b.area == 25)
        assertEquals(4, a.overlap(b))
    }
}
