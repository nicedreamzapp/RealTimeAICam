package com.mattmacosko.realtimeaicam.team

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Port of the iPhone's TeamTests (geometry, tracker, ask planner, answer cleanup) plus the 12/22 look and pacing rules. */
class TeamGeometryTest {
    private fun b(x: Double, y: Double, w: Double, h: Double) = Box(x, y, w, h)

    @Test fun iouOfSameBoxIsOneAndOfApartBoxesIsZero() {
        val a = b(0.1, 0.1, 0.2, 0.2)
        assertTrue(abs(TeamGeometry.iou(a, a) - 1) < 1e-9)
        assertEquals(0.0, TeamGeometry.iou(a, b(0.6, 0.6, 0.2, 0.2)), 0.0)
    }

    @Test fun aSalientBoxOnA601BoxIsKnown() {
        val chair = b(0.2, 0.3, 0.3, 0.4)
        val salient = b(0.22, 0.32, 0.3, 0.38)
        assertTrue(TeamGeometry.isKnown(salient, listOf(chair)))
        assertTrue(TeamGeometry.unknownCandidates(listOf(salient), listOf(chair)).isEmpty())
    }

    @Test fun aSalientBoxMostlyInsideASimilarSized601BoxIsKnown() {
        val chair = b(0.2, 0.2, 0.4, 0.4)
        val seat = b(0.25, 0.35, 0.3, 0.15)
        assertTrue(TeamGeometry.iou(seat, chair) < 0.3)
        assertTrue(TeamGeometry.isKnown(seat, listOf(chair)))
    }

    @Test fun aTableDoesNotHideWhatIsOnIt() {
        val table = b(0.0, 0.4, 1.0, 0.5)
        val onTable = b(0.4, 0.5, 0.1, 0.1)
        assertFalse(TeamGeometry.isKnown(onTable, listOf(table)))
        assertEquals(listOf(onTable), TeamGeometry.unknownCandidates(listOf(onTable), listOf(table)))
    }

    @Test fun aPersonDoesNotHideWhatIsInTheirHand() {
        assertFalse(TeamGeometry.isKnown(b(0.55, 0.5, 0.12, 0.12), listOf(b(0.2, 0.05, 0.6, 0.9))))
    }

    @Test fun aSmall601BoxInsideABigUnknownDoesNotNameTheBigOne() {
        val appliance = b(0.3, 0.3, 0.4, 0.4)
        val cup = b(0.45, 0.45, 0.06, 0.06)
        assertFalse(TeamGeometry.isKnown(appliance, listOf(cup)))
        assertEquals(listOf(appliance), TeamGeometry.unknownCandidates(listOf(appliance), listOf(cup)))
    }

    @Test fun aBoxWithNoSpotterBoxNearIsUnknown() {
        val blender = b(0.6, 0.2, 0.2, 0.3)
        assertEquals(listOf(blender), TeamGeometry.unknownCandidates(listOf(blender), listOf(b(0.0, 0.5, 0.3, 0.4))))
    }

    @Test fun tinyAndWholeSceneBoxesAreNotAsked() {
        assertTrue(TeamGeometry.unknownCandidates(listOf(b(0.5, 0.5, 0.05, 0.05), b(0.0, 0.0, 0.95, 0.9)), emptyList()).isEmpty())
    }

    @Test fun biggerAndMoreCentralAsksFirst() {
        val centre = b(0.4, 0.4, 0.2, 0.2)
        assertTrue(TeamGeometry.priority(centre) > TeamGeometry.priority(b(0.0, 0.0, 0.2, 0.2)))
        assertTrue(TeamGeometry.priority(b(0.3, 0.3, 0.4, 0.4)) > TeamGeometry.priority(centre))
    }

    @Test fun cropKeepsAMarginAndStaysInTheFrame() {
        val r = b(0.4, 0.4, 0.2, 0.2)
        val c = TeamGeometry.cropRect(r)
        assertTrue(c.contains(r) && c.w > r.w)
        val edge = TeamGeometry.cropRect(b(0.0, 0.9, 0.2, 0.1))
        assertTrue(edge.x >= 0 && edge.maxY <= 1.0000001)
    }
}

/** Test looks: two clearly different things, and a slightly lit version of the first (the same thing). */
object Looks {
    private fun make(f: (Int, Int) -> Int) = Fingerprint.of(IntArray(64) { f(it % 8, it / 8) })
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    /** A white toilet: bright, a dark ring in the middle. */
    val toilet = make { x, y -> if (x in 2..5 && y in 2..5) rgb(150, 150, 150) else rgb(235, 235, 235) }
    val toiletLit = make { x, y -> if (x in 2..5 && y in 2..5) rgb(160, 160, 160) else rgb(245, 245, 245) }
    /** A pink hairbrush: stripes. */
    val hairbrush = make { x, _ -> if (x % 2 == 0) rgb(230, 120, 170) else rgb(90, 40, 60) }
    /** A dark wooden thing with a gradient. */
    val cabinet = make { _, y -> rgb(60 + y * 10, 40 + y * 6, 20) }
}

class FingerprintTest {
    @Test fun theSameThingMatchesAndADifferentOneDoesNot() {
        assertTrue(Looks.toilet.matches(Looks.toilet))
        assertTrue(Looks.toilet.matches(Looks.toiletLit))
        assertFalse(Looks.toilet.matches(Looks.hairbrush))
        assertFalse(Looks.toilet.matches(Looks.cabinet))
    }

    @Test fun twoFlatPatchesOfTheSameColorMatch() {
        val flat = Fingerprint.of(IntArray(64) { 0xFF808080.toInt() })
        val red = Fingerprint.of(IntArray(64) { 0xFFC03030.toInt() })
        assertTrue(flat.matches(flat))
        assertFalse(flat.matches(red))
    }
}

class UnknownTrackerTest {
    private val box = Box(0.4, 0.3, 0.2, 0.25)

    @Test fun keepsOneIdWhileTheThingStays() {
        val t = UnknownTracker()
        t.update(listOf(box))
        val id = t.tracks[0].id
        t.update(listOf(box.offsetBy(0.01, 0.0)))
        t.update(listOf(box.offsetBy(0.02, 0.01)))
        assertTrue(t.tracks.size == 1 && t.tracks[0].id == id && t.tracks[0].hits == 3)
    }

    @Test fun aFlickerIsNotStable() {
        val t = UnknownTracker()
        t.update(listOf(box)); t.update(listOf(box))
        assertFalse(t.isStable(t.tracks[0]))
        t.update(listOf(box))
        assertTrue(t.isStable(t.tracks[0]))
    }

    @Test fun goneAfterEnoughMisses() {
        val t = UnknownTracker()
        t.update(listOf(box))
        repeat(t.maxMisses) { t.update(emptyList()) }
        assertEquals(1, t.tracks.size)
        t.update(emptyList())
        assertTrue(t.tracks.isEmpty())
    }

    @Test fun aSecondThingGetsItsOwnId() {
        val t = UnknownTracker()
        t.update(listOf(box, Box(0.0, 0.6, 0.2, 0.2)))
        assertTrue(t.tracks.size == 2 && t.tracks[0].id != t.tracks[1].id)
    }

    @Test fun theAnswerStaysOnItsTrack() {
        val t = UnknownTracker()
        t.update(listOf(box))
        val id = t.tracks[0].id
        t.markAsked(id)
        assertTrue(t.setName("blender", id))
        t.update(listOf(box))
        assertTrue(t.track(id)?.name == "blender" && t.track(id)?.asked == true)
        assertFalse(t.setName("toaster", 12345L))   // a track that's gone takes no answer
    }

    @Test fun oneMissedCheckDoesNotHideAConfirmedThing() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box)) }
        val id = t.tracks[0].id
        t.markAsked(id); t.setName("kettle", id)
        t.update(emptyList())
        assertEquals(listOf(id), t.visible().map { it.id })
        t.update(listOf(box))
        assertEquals("kettle", t.visible().first().name)
    }

    @Test fun anUnsureThingIsNotLeftAsAQuestionMark() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box)) }
        val id = t.tracks[0].id
        t.markAsked(id)
        assertEquals(1, t.visible().size)
        t.setName(null, id)
        assertTrue(t.visible().isEmpty())
        assertEquals(1, t.tracks.size)
    }

    /** Named with a look, gone for a moment (dropped), then back. */
    private fun nameThenLeave(t: UnknownTracker, name: String?, look: Fingerprint, start: Double = 0.0): Double {
        var now = start
        repeat(3) { t.update(listOf(box), now, { look }); now += 0.3 }
        val id = t.tracks[0].id
        t.markAsked(id); t.setName(name, id, look)
        repeat(5) { t.update(emptyList(), now); now += 0.3 }
        assertTrue(t.tracks.isEmpty())
        return now
    }

    @Test fun theSameThingFlickeringBackKeepsItsNameAndIsNotAskedAgain() {
        val t = UnknownTracker()
        var now = nameThenLeave(t, "cabinet", Looks.cabinet)
        val jittered = Box(0.42, 0.31, 0.15, 0.22)
        repeat(3) { t.update(listOf(jittered), now, { Looks.cabinet }); now += 0.3 }
        val back = t.tracks.first()
        assertTrue(back.name == "cabinet" && back.asked && back.answered)
        assertNull(TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) })
    }

    @Test fun aDifferentThingInTheSameSpotIsAskedFresh() {
        val t = UnknownTracker()
        var now = nameThenLeave(t, "toilet", Looks.toilet)
        repeat(3) { t.update(listOf(box), now, { Looks.hairbrush }); now += 0.3 }
        val back = t.tracks.first()
        assertFalse(back.asked)
        assertNull(back.name)
        assertNotNull(TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) })
    }

    @Test fun panningFromAToiletToAHairbrushDoesNotSayToilet() {
        // Matt 12/22: "pointing it toward a hairbrush... still saying it's a toilet". The box tracker keeps the
        // same track through the pan; the look under it changes, so the name goes and it is asked again.
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box), 0.0, { Looks.toilet }) }
        val id = t.tracks[0].id
        t.markAsked(id); t.setName("toilet", id, Looks.toilet)
        t.update(listOf(box.offsetBy(0.01, 0.0)), 1.0, { Looks.toiletLit })
        assertEquals("toilet", t.track(id)?.name)            // the same thing, a bit brighter: kept
        t.update(listOf(box.offsetBy(0.02, 0.0)), 1.3, { Looks.hairbrush })
        assertNull(t.track(id)?.name)
        assertFalse(t.track(id)!!.asked)
        assertTrue(t.visible().none { it.name == "toilet" })
    }

    @Test fun withNoLookNothingIsReused() {
        val t = UnknownTracker()
        var now = nameThenLeave(t, "cabinet", Looks.cabinet)
        t.update(listOf(box), now)
        assertFalse(t.tracks.first().asked)
    }

    @Test fun anUnsureAnswerIsRememberedForTheSameLook() {
        val t = UnknownTracker()
        var now = nameThenLeave(t, null, Looks.cabinet)
        repeat(3) { t.update(listOf(box), now, { Looks.cabinet }); now += 0.3 }
        assertTrue(t.tracks.first().answered && t.visible().isEmpty())
    }

    @Test fun anAnswerIsForgottenAfterAboutFiveSeconds() {
        assertEquals(5.0, UnknownTracker().rememberSeconds, 0.0)
        val t = UnknownTracker()
        val now = nameThenLeave(t, "cabinet", Looks.cabinet)
        t.update(emptyList(), now + 6)
        t.update(listOf(box), now + 6.3, { Looks.cabinet })
        assertFalse(t.tracks.first().asked)
    }

    @Test fun thePhoneMovingForgetsWhatJustLeftAndRechecksLiveNames() {
        val t = UnknownTracker()
        val now = nameThenLeave(t, "trash can", Looks.cabinet)
        assertEquals(1, t.recentCount)
        repeat(3) { t.update(listOf(Box(0.0, 0.6, 0.2, 0.2)), now, { Looks.toilet }) }
        val live = t.tracks.first().id
        t.markAsked(live); t.setName("toilet", live, Looks.toilet)
        t.phoneMoved()
        assertEquals(0, t.recentCount)
        assertNull(t.track(live)?.name)
        assertFalse(t.track(live)!!.asked)
        t.update(listOf(box), now + 0.3, { Looks.cabinet })
        assertFalse(t.tracks.last().asked)                    // not "trash can" from before the turn
    }

    @Test fun aNameIsCheckedAgainWhenItsBoxMovedOrResizedALot() {
        val t = UnknownTracker()
        t.smoothing = 0.0
        repeat(3) { t.update(listOf(box)) }
        val id = t.tracks[0].id
        t.markAsked(id); t.setName("lamp", id)
        t.update(listOf(box.offsetBy(0.02, 0.0)))
        assertEquals("lamp", t.track(id)?.name)
        t.update(listOf(Box(0.4, 0.3, 0.32, 0.38)))          // area 2.4x: asked again
        assertNull(t.track(id)?.name)
    }

    @Test fun anAnswerForAThingSentBackIsNotLanded() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box), 0.0, { Looks.toilet }) }
        val id = t.tracks[0].id
        t.markAsked(id); t.setName("toilet", id, Looks.toilet)
        t.phoneMoved()
        assertFalse(t.setName("toilet", id, Looks.toilet))   // a late answer from before the turn
    }

    @Test fun somethingElseElsewhereIsStillAsked() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box), 0.0, { Looks.cabinet }) }
        t.markAsked(t.tracks[0].id); t.setName("cabinet", t.tracks[0].id, Looks.cabinet)
        t.update(listOf(box, Box(0.0, 0.7, 0.2, 0.2)), 0.3, { Looks.cabinet })
        assertFalse(t.tracks.last().asked)
    }

    @Test fun dropWhenThe601CanNameIt() {
        val t = UnknownTracker()
        t.update(listOf(box))
        t.drop { TeamGeometry.isKnown(it, listOf(box)) }
        assertTrue(t.tracks.isEmpty())
    }

    @Test fun aCenteredThingIsRealSoonerWhenAsked() {
        val t = UnknownTracker()
        t.centerStableHits = 1
        t.update(listOf(Box(0.4, 0.4, 0.2, 0.2), Box(0.0, 0.0, 0.2, 0.2)))
        val (mid, corner) = t.tracks
        assertTrue(t.isStable(mid))
        assertFalse(t.isStable(corner))
    }
}

class TeamAskPlannerTest {
    private var seq = -1L
    private fun stable(r: Box) = UnknownTracker.Track(id = seq--, rect = r, hits = 5, misses = 0)
    private val always: (UnknownTracker.Track) -> Boolean = { true }

    @Test fun asksTheBiggestMostCentralStableThing() {
        val small = stable(Box(0.0, 0.0, 0.1, 0.1)); val big = stable(Box(0.35, 0.35, 0.3, 0.3))
        assertEquals(big.id, TeamAskPlanner().next(0.0, listOf(small, big), always)?.id)
    }

    @Test fun neverAsksAnUnstableThing() {
        val t = stable(Box(0.4, 0.4, 0.2, 0.2)).copy(hits = 1)
        val tracker = UnknownTracker()
        assertNull(TeamAskPlanner().next(0.0, listOf(t)) { tracker.isStable(it) })
    }

    @Test fun oneQuestionAtATime() {
        val p = TeamAskPlanner()
        p.began(1L)
        assertNull(p.next(100.0, listOf(stable(Box(0.0, 0.0, 0.2, 0.2))), always))
    }

    @Test fun waitsAsLongAsTheLastAnswerTookAtLeastTheMinimum() {
        val p = TeamAskPlanner()
        val a = stable(Box(0.4, 0.4, 0.2, 0.2))
        p.began(1L); p.finished(10.0, 0.4, false)
        assertNull(p.next(10 + p.minGap - 0.01, listOf(a), always))
        assertNotNull(p.next(10 + p.minGap, listOf(a), always))
        p.began(2L); p.finished(20.0, 4.0, false)
        assertNull(p.next(23.9, listOf(a), always))
        assertNotNull(p.next(24.0, listOf(a), always))
    }

    @Test fun aResetWhileAskingNeverLetsTwoQuestionsOverlap() {
        val p = TeamAskPlanner()
        val a = stable(Box(0.4, 0.4, 0.2, 0.2)); val b = stable(Box(0.1, 0.1, 0.2, 0.2))
        p.began(a.id); p.reset()
        assertNull(p.next(100.0, listOf(b), always))
        p.finishedStale()
        assertEquals(b.id, p.next(100.0, listOf(b), always)?.id)
    }

    @Test fun aFailedDescriberIsTriedAgainLaterNotWrittenOff() {
        val p = TeamAskPlanner()
        val a = stable(Box(0.4, 0.4, 0.2, 0.2))
        p.began(1L); p.failed(0.0)
        assertNull(p.next(29.0, listOf(a), always)); assertNotNull(p.next(30.0, listOf(a), always))
        p.began(1L); p.failed(30.0)
        assertNull(p.next(89.0, listOf(a), always)); assertNotNull(p.next(90.0, listOf(a), always))
        for (i in 0 until 10) { p.began(1L); p.failed(i.toDouble()) }
        assertEquals(p.maxBackoff, p.nextAllowed - 9, 1e-9)
        p.reset()
        assertNotNull(p.next(0.0, listOf(a), always))
        p.began(1L); p.finished(0.0, 1.0, false)
        assertEquals(0, p.failures)
    }

    @Test fun gapIsCappedAndDoubledWhenHot() {
        val p = TeamAskPlanner()
        assertEquals(p.maxGap, p.gap(30.0, false), 0.0)
        assertEquals(4.0, p.gap(2.0, true), 0.0)
    }

    @Test fun neverAsksTwiceAboutTheSameThing() {
        val asked = stable(Box(0.4, 0.4, 0.2, 0.2)).copy(asked = true)
        val named = stable(Box(0.1, 0.1, 0.2, 0.2)).copy(name = "kettle")
        assertNull(TeamAskPlanner().next(100.0, listOf(asked, named), always))
    }

    @Test fun cachedAnswerSurvivesTheNextChecks() {
        val tracker = UnknownTracker(); val p = TeamAskPlanner()
        val r = Box(0.4, 0.4, 0.2, 0.2)
        repeat(3) { tracker.update(listOf(r), 0.0, { Looks.cabinet }) }
        val first = p.next(0.0, tracker.tracks) { tracker.isStable(it) }!!
        p.began(first.id); tracker.markAsked(first.id)
        tracker.setName("air fryer", first.id, Looks.cabinet)
        p.finished(1.0, 1.0, false)
        repeat(5) { tracker.update(listOf(r), 1.0, { Looks.cabinet }) }
        assertNull(p.next(100.0, tracker.tracks) { tracker.isStable(it) })
        assertEquals("air fryer", tracker.tracks.first().name)
    }

    // ---- FAST: the thing nearest the middle ----

    @Test fun fastAsksOnlyTheThingNearestTheMiddle() {
        val p = TeamAskPlanner().apply { centerOnly = true }
        val bigCorner = stable(Box(0.0, 0.0, 0.4, 0.4)); val smallMiddle = stable(Box(0.45, 0.47, 0.1, 0.1))
        assertEquals(smallMiddle.id, p.next(0.0, listOf(bigCorner, smallMiddle), always)?.id)
        p.centerOnly = false
        assertEquals(bigCorner.id, p.next(0.0, listOf(bigCorner, smallMiddle), always)?.id)
    }

    @Test fun aNamedOrAskedMiddleThingDoesNotBlockTheOthers() {
        val p = TeamAskPlanner().apply { centerOnly = true }
        val named = stable(Box(0.4, 0.4, 0.2, 0.2)).copy(asked = true, answered = true, name = "lamp")
        val waiting = stable(Box(0.42, 0.42, 0.15, 0.15)).copy(asked = true)
        val near = stable(Box(0.2, 0.2, 0.2, 0.2)); val far = stable(Box(0.0, 0.0, 0.2, 0.2))
        assertEquals(near.id, p.next(0.0, listOf(named, waiting, far, near), always)?.id)
        assertNull(p.next(0.0, listOf(named, waiting), always))
    }

    @Test fun anUnstableMiddleThingDoesNotBlockTheNearestStableOne() {
        val p = TeamAskPlanner().apply { centerOnly = true }
        val flicker = stable(Box(0.45, 0.45, 0.1, 0.1)).copy(hits = 1)
        val steady = stable(Box(0.1, 0.1, 0.2, 0.2))
        val tracker = UnknownTracker()
        assertEquals(steady.id, p.next(0.0, listOf(flicker, steady)) { tracker.isStable(it) }?.id)
    }

    @Test fun fastStillWaitsBetweenQuestions() {
        val p = TeamAskPlanner().apply { centerOnly = true }
        p.began(1L)
        assertNull(p.next(0.0, listOf(stable(Box(0.4, 0.4, 0.2, 0.2))), always))
    }

    // ---- QUALITY pacing (12/22) ----

    @Test fun qualityAsksTheNewestThingInTheMiddleFirst() {
        val p = TeamAskPlanner().apply { centerOnly = true; qualityPacing = true }
        val older = stable(Box(0.38, 0.38, 0.2, 0.2))       // nearer the exact middle, but queued earlier
        val newer = stable(Box(0.35, 0.42, 0.2, 0.2))
        assertEquals(newer.id, p.next(0.0, listOf(older, newer), always)?.id)
    }

    @Test fun qualityDropsQueuedThingsThatLeftTheFrame() {
        val p = TeamAskPlanner().apply { centerOnly = true; qualityPacing = true }
        val gone = stable(Box(0.4, 0.4, 0.2, 0.2)).copy(misses = 1)
        val here = stable(Box(0.0, 0.0, 0.2, 0.2))
        assertEquals(here.id, p.next(0.0, listOf(gone, here), always)?.id)
        assertNull(p.next(0.0, listOf(gone), always))
    }
}

class DescriberAnswerTest {
    @Test fun plainNamesComeThrough() {
        val cases = mapOf(
            "Blender" to "blender", "A blender." to "blender", "It is an air fryer." to "air fryer",
            "**Coffee grinder**" to "coffee grinder", "Answer: the stand mixer" to "stand mixer",
            "<think></think>Kettle" to "kettle", "Answer: \"It's a blender.\"" to "blender", "\"A toaster\"" to "toaster",
            "Answer: It is a rice cooker" to "rice cooker", "“Stand mixer”" to "stand mixer",
            "Black chair" to "black chair", "Glass jar" to "glass jar", "Artwork" to "artwork", "Watch" to "watch",
            "Moka pot" to "moka pot", "Wooden block" to "wooden block", "Rubik's cube" to "rubik's cube",
            "Café table" to "café table", "Jalapeño" to "jalapeño", "Ice cube" to "ice cube",
            "Chess piece" to "chess piece", "T-shirt" to "t-shirt", "3D printer" to "3d printer",
        )
        for ((raw, want) in cases) assertEquals(raw, want, DescriberAnswer.name(raw))
        for (word in listOf("Glass", "Paper", "Stone", "Cloth", "Gold", "Rubber", "Silver", "Black light")) {
            assertEquals(word, word.lowercase(), DescriberAnswer.name(word))
        }
    }

    @Test fun garbledOrVagueNamesStaySilent() {
        for (s in listOf("l阔窗", "White object", "Metal cylinder", "Small black thing", "Rectangular object",
            "Cylindrical object", "Colorful object", "Blurry object", "Multicolored thing", "Black and white", "White")) {
            assertNull(s, DescriberAnswer.name(s))
        }
    }

    @Test fun unsureMeansSilence() {
        for (s in listOf("unsure", "Unsure.", "I'm not sure.", "I can't tell what this is.", "Unknown object", "", "  ",
            "Sorry, the image is too blurry")) assertNull(s, DescriberAnswer.name(s))
    }

    @Test fun emptyOrRoomWordsMeanSilence() {
        for (s in listOf("object", "Something", "a wall", "The floor", "background", "Shadow")) assertNull(s, DescriberAnswer.name(s))
    }

    @Test fun longSentencesAreNotNames() {
        assertNull(DescriberAnswer.name("This appears to be a kitchen appliance on a counter"))
        assertEquals("toaster", DescriberAnswer.name("Toaster, next to a mug"))
    }
}
