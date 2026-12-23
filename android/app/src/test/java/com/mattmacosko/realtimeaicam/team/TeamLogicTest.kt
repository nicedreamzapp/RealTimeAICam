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

/** A look of one flat colour (0..1 per channel). */
fun flatLook(r: Float, g: Float, b: Float) = Look(FloatArray(Look.GRID * Look.GRID * 3) { floatArrayOf(r, g, b)[it % 3] })

class UnknownTrackerTest {
    private val box = Box(0.4, 0.3, 0.2, 0.25)
    private val cabinet = flatLook(0.55f, 0.40f, 0.25f)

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
        assertTrue(t.setName("blender", id))
        t.update(listOf(box))
        assertTrue(t.track(id)?.name == "blender" && t.track(id)?.asked == true)
        assertFalse(t.setName("toaster", 12345L))   // a track that's gone takes no answer
    }

    @Test fun oneMissedCheckDoesNotHideAConfirmedThing() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box)) }
        val id = t.tracks[0].id
        t.setName("kettle", id)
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

    @Test fun aThingThatFlickersBackKeepsItsAnswerAndIsNotAskedAgain() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box), listOf(cabinet)) }
        t.markAsked(t.tracks[0].id)
        t.setName("cabinet", t.tracks[0].id)
        repeat(5) { t.update(emptyList()) }
        assertTrue(t.tracks.isEmpty())
        val jittered = Box(0.42, 0.31, 0.15, 0.22)
        val sameLook = flatLook(0.57f, 0.41f, 0.27f)
        repeat(3) { t.update(listOf(jittered), listOf(sameLook)) }
        val back = t.tracks.first()
        assertTrue(back.name == "cabinet" && back.asked && back.answered)
        assertNull(TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) })
    }

    @Test fun anUnsureAnswerIsRememberedToo() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box), listOf(cabinet)) }
        t.markAsked(t.tracks[0].id)
        t.setName(null, t.tracks[0].id)
        repeat(5) { t.update(emptyList()) }
        repeat(3) { t.update(listOf(box), listOf(cabinet)) }
        assertTrue(t.tracks.first().answered && t.visible().isEmpty())
    }

    @Test fun anAnswerIsForgottenAfterAboutFiveSeconds() {
        val t = UnknownTracker()
        assertEquals(5.0, t.rememberSeconds, 0.0)
        for (i in 0 until 3) t.update(listOf(box), listOf(cabinet), i * 0.3)
        t.markAsked(t.tracks[0].id)
        t.setName("cabinet", t.tracks[0].id)
        for (i in 0 until 4) t.update(emptyList(), now = 1 + i * 0.3)
        assertTrue(t.tracks.isEmpty() && t.recentCount == 1)
        t.update(emptyList(), now = 7.5)
        t.update(listOf(box), listOf(cabinet), 7.8)
        assertFalse(t.tracks.first().asked)
    }

    @Test fun somethingElseElsewhereIsStillAsked() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(box)) }
        t.setName("cabinet", t.tracks[0].id)
        t.update(listOf(box, Box(0.0, 0.7, 0.2, 0.2)))
        assertFalse(t.tracks.last().asked)
    }

    @Test fun dropWhenThe601CanNameIt() {
        val t = UnknownTracker()
        t.update(listOf(box))
        t.drop { TeamGeometry.isKnown(it, listOf(box)) }
        assertTrue(t.tracks.isEmpty())
    }
}

/** Matt 12/22: "pointing it toward a hairbrush... still saying it's a toilet". Port of TeamStickyNameTests. */
class TeamStickyNameTest {
    private val middle = Box(0.35, 0.35, 0.3, 0.3)
    private val toilet = flatLook(0.92f, 0.92f, 0.90f)
    private val hairbrush = flatLook(0.15f, 0.12f, 0.14f)
    private val shampoo = flatLook(0.95f, 0.45f, 0.70f)

    private fun named(name: String, l: Look): UnknownTracker {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(l)) }
        t.markAsked(t.tracks[0].id)
        assertEquals(UnknownTracker.Landing.LANDED, t.land(name, t.tracks[0].id))
        return t
    }

    @Test fun panningFromAToiletToAHairbrushDoesNotSayToilet() {
        val t = named("toilet", toilet)
        val id = t.tracks[0].id
        t.update(listOf(middle.offsetBy(0.03, 0.0)), listOf(hairbrush))
        val now = t.track(id)!!
        assertTrue(now.name == null && !now.asked && !now.answered)
        assertEquals(1, t.lastForgotten)
        assertTrue(t.visible().none { it.name == "toilet" })
        assertEquals(id, TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) }?.id)
    }

    @Test fun aDifferentThingInTheSameSpotIsAskedFresh() {
        val t = named("shampoo bottle", shampoo)
        repeat(5) { t.update(emptyList()) }
        assertTrue(t.tracks.isEmpty() && t.recentCount == 1)
        repeat(3) { t.update(listOf(middle), listOf(hairbrush)) }
        val fresh = t.tracks.first()
        assertTrue(fresh.name == null && !fresh.asked)
        assertEquals(fresh.id, TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) }?.id)
    }

    @Test fun theSameThingFlickeringKeepsItsName() {
        val t = named("ceiling panel", flatLook(0.80f, 0.80f, 0.78f))
        repeat(5) { t.update(emptyList()) }
        repeat(3) { t.update(listOf(middle.offsetBy(0.01, 0.01)), listOf(flatLook(0.78f, 0.79f, 0.76f))) }
        assertTrue(t.tracks.first().name == "ceiling panel" && t.tracks.first().asked)
        repeat(10) { t.update(listOf(middle), listOf(flatLook(0.81f, 0.80f, 0.79f))) }
        assertTrue(t.tracks.size == 1 && t.tracks[0].name == "ceiling panel")
    }

    @Test fun aSecondBoxOnTheSameSpotOnlyTakesTheNameIfItLooksTheSame() {
        val t = named("toilet", toilet)
        val beside = Box(middle.x + 0.05, middle.y + 0.05, middle.w - 0.1, middle.h - 0.1)
        t.update(listOf(middle, beside), listOf(toilet, hairbrush))
        val second = t.tracks.last()
        assertTrue(second.name == null && !second.asked)
    }

    @Test fun anAnswerForAThingThatLeftWhileTheDescriberThoughtIsNotUsed() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        val id = t.tracks[0].id
        t.markAsked(id)
        t.update(listOf(middle), listOf(hairbrush))
        assertEquals(UnknownTracker.Landing.THING_CHANGED, t.land("toilet", id))
        assertTrue(t.track(id)?.name == null && t.track(id)?.asked == false)
    }

    @Test fun turningToANewViewForgetsWhatLeftAndChecksWhatIsOnScreen() {
        val t = named("toilet", toilet)
        val gone = named("shampoo bottle", shampoo)
        repeat(5) { gone.update(emptyList()) }
        assertEquals(1, gone.recentCount)
        gone.sceneChanged()
        assertEquals(0, gone.recentCount)

        t.sceneChanged()
        assertNull(t.visible().first().name)
        t.update(listOf(middle), listOf(toilet))
        assertEquals("toilet", t.visible().first().name)

        t.sceneChanged()
        repeat(4) { t.update(listOf(middle), listOf(null)) }   // nothing to check it against: asked again
        assertTrue(t.tracks.first().name == null && !t.tracks.first().asked)
    }

    @Test fun withNoLookABigMoveLosesTheName() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle)) }
        t.setName("toilet", t.tracks[0].id)
        t.update(listOf(middle.offsetBy(0.02, 0.0)))
        assertEquals("toilet", t.tracks[0].name)
        for (i in 1..20) t.update(listOf(middle.offsetBy(0.02 * i + 0.02, 0.0)))
        assertNull(t.tracks[0].name)
    }

    @Test fun movedFarIsHalfItsSizeOrTwiceTheArea() {
        val r = Box(0.4, 0.4, 0.2, 0.2)
        assertFalse(UnknownTracker.movedFar(r, r.offsetBy(0.09, 0.0)))
        assertTrue(UnknownTracker.movedFar(r, r.offsetBy(0.11, 0.0)))
        assertTrue(UnknownTracker.movedFar(r, Box(0.32, 0.32, 0.36, 0.36)))
        assertFalse(UnknownTracker.movedFar(r, Box(0.38, 0.38, 0.24, 0.24)))
    }

    @Test fun looksTellThingsApartAndForgiveSmallChanges() {
        assertFalse(toilet.matches(hairbrush))
        assertFalse(shampoo.matches(toilet))
        assertTrue(toilet.matches(flatLook(0.88f, 0.90f, 0.86f)))
        assertEquals(0f, Look.distance(toilet, toilet))
        assertEquals(1f, Look.distance(Look(FloatArray(0)), toilet))
    }

    @Test fun aThumbReadsEachBoxsOwnColours() {
        val w = 8; val h = 8
        val px = IntArray(w * h) { i -> if (i % w < 4) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
        val thumb = Thumb(w, h, px)
        val left = thumb.look(Box(0.0, 0.0, 0.5, 1.0))!!
        val right = thumb.look(Box(0.5, 0.0, 0.5, 1.0))!!
        assertTrue(left.values[0] == 1f && left.values[2] == 0f)
        assertTrue(right.values[0] == 0f && right.values[2] == 1f)
        assertFalse(left.matches(right))
        assertNull(thumb.look(Box(0.0, 0.0, 0.1, 0.1)))
        assertEquals(8 * 8 * 3, thumb.sceneLook?.values?.size)
    }

    @Test fun aNewViewLetsTheNextQuestionGoAtOnce() {
        val p = TeamAskPlanner()
        p.began(1L)
        p.finished(10.0, 4.0, false)
        assertEquals(14.0, p.nextAllowed, 0.0)
        p.sceneChanged(11.0)
        assertEquals(11.0, p.nextAllowed, 0.0)
    }
}

/** "It needs to send the picture to the other model faster." Port of TeamPaceTests. */
class TeamPaceTest {
    @Test fun qualityAsksAgainAlmostAtOnceOnlyWhenCool() {
        assertEquals(0.1, TeamPace.minGap(PhoneLevel.QUALITY, true, Thermal.NOMINAL), 0.0)
        // Cool = thermal status NONE only (12/23 review): LIGHT and MODERATE (FAIR) already take the slower gap.
        assertEquals(0.6, TeamPace.minGap(PhoneLevel.QUALITY, true, Thermal.FAIR), 0.0)
        assertEquals(0.6, TeamPace.minGap(PhoneLevel.QUALITY, true, Thermal.SERIOUS), 0.0)
        assertEquals(1.5, TeamPace.minGap(PhoneLevel.QUALITY, false, Thermal.NOMINAL), 0.0)
        assertEquals(1.5, TeamPace.minGap(PhoneLevel.FAST, false, Thermal.NOMINAL), 0.0)
        assertEquals(1.5, TeamPace.minGap(PhoneLevel.BASIC, false, Thermal.NOMINAL), 0.0)
    }

    @Test fun qualityChecksUpToFiveTimesASecondFastKeepsThree() {
        assertEquals(0.2, TeamPace.checkInterval(PhoneLevel.QUALITY, null, Thermal.NOMINAL), 1e-9)
        assertEquals(0.22, TeamPace.checkInterval(PhoneLevel.QUALITY, 0.11, Thermal.NOMINAL), 1e-9)
        assertEquals(1.0 / 3, TeamPace.checkInterval(PhoneLevel.QUALITY, 0.11, Thermal.FAIR), 1e-9)
        assertEquals(0.6, TeamPace.checkInterval(PhoneLevel.QUALITY, 0.2, Thermal.SERIOUS), 1e-9)
        assertEquals(1.0 / 3, TeamPace.checkInterval(PhoneLevel.FAST, null, Thermal.NOMINAL), 1e-9)
    }

    @Test fun qualityNeedsTwoChecksEvenInTheMiddleFastThree() {
        assertEquals(2, TeamPace.stableHits(PhoneLevel.QUALITY))
        assertEquals(3, TeamPace.stableHits(PhoneLevel.FAST))
        val t = UnknownTracker().apply { stableHits = TeamPace.stableHits(PhoneLevel.QUALITY) }
        val middle = Box(0.4, 0.4, 0.2, 0.2)
        t.update(listOf(middle))
        assertFalse(t.isStable(t.tracks[0]))   // no one-check shortcut in the middle
        t.update(listOf(middle))
        assertTrue(t.isStable(t.tracks[0]))
    }

    @Test fun theNewestThingInTheMiddleGoesBeforeOlderOutlines() {
        val t = UnknownTracker().apply { stableHits = 2 }
        val big = Box(0.05, 0.05, 0.5, 0.5)
        val olderMiddle = Box(0.32, 0.55, 0.15, 0.15)
        repeat(3) { t.update(listOf(big, olderMiddle)) }
        val pointedAt = Box(0.45, 0.4, 0.12, 0.12)
        repeat(2) { t.update(listOf(big, olderMiddle, pointedAt)) }
        val p = TeamAskPlanner().apply { newestNearMiddleFirst = true }
        val ask = p.next(100.0, t.tracks) { t.isStable(it) }!!
        assertTrue(ask.rect.midX > 0.45 && ask.rect.midX < 0.55)
        val old = TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) }!!
        assertTrue(old.rect.w > 0.4)
    }

    @Test fun aThingThatLeftTheFrameIsNotAsked() {
        val t = UnknownTracker()
        val a = Box(0.4, 0.4, 0.2, 0.2)
        repeat(3) { t.update(listOf(a)) }
        t.update(emptyList())
        assertEquals(1, t.tracks.size)
        val p = TeamAskPlanner().apply { newestNearMiddleFirst = true }
        assertNull(p.next(100.0, t.tracks) { t.isStable(it) })
        t.update(listOf(a))
        assertNotNull(p.next(100.0, t.tracks) { t.isStable(it) })
    }

    @Test fun theGovernorAndSelfTestThresholdsAreUnchanged() {
        assertEquals(250.0, PhoneLevelRules.MAX_OUTLINER_MS, 0.0)
        assertEquals(0.8, PhoneLevelRules.QUALITY_MAX_DESCRIBER_SECONDS, 0.0)
        assertEquals(20.0, PhoneLevelRules.STEP_DOWN_FPS, 0.0)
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
        repeat(3) { tracker.update(listOf(r)) }
        val first = p.next(0.0, tracker.tracks) { tracker.isStable(it) }!!
        p.began(first.id); tracker.markAsked(first.id)
        tracker.setName("air fryer", first.id)
        p.finished(1.0, 1.0, false)
        repeat(5) { tracker.update(listOf(r)) }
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

/** 12/23 review: slow pans, late answers, embedded looks. Ported from the iPhone's a8d4d45 tests where they exist. */
class TeamReviewFixTest {
    private val middle = Box(0.35, 0.35, 0.3, 0.3)
    private val toilet = flatLook(0.92f, 0.92f, 0.90f)
    private val h0 = Heading(0.0, 0.0, 0.0, 1.0)

    @Test fun aSlowPanStopsAnAnswerBeingReusedForATwinAcrossTheRoom() {
        val t = UnknownTracker()
        val h30 = Heading(0.0, kotlin.math.sin(0.26), 0.0, kotlin.math.cos(0.26))
        val panel = flatLook(0.80f, 0.80f, 0.78f)
        repeat(3) { t.update(listOf(middle), listOf(panel), heading = h0) }
        t.markAsked(t.tracks[0].id, heading = h0)
        assertEquals(UnknownTracker.Landing.LANDED, t.land("ceiling panel", t.tracks[0].id, heading = h0))
        repeat(5) { t.update(emptyList(), heading = h0) }
        repeat(3) { t.update(listOf(middle), listOf(panel), heading = h30) }
        assertFalse(t.tracks.first().asked)
        assertTrue(Heading.angle(h0, h30) > 0.5)
    }

    @Test fun aNameWithNoLookIsDroppedAfterTheRoomTurnsAround() {
        val t = UnknownTracker()
        val h20 = Heading(0.0, kotlin.math.sin(0.18), 0.0, kotlin.math.cos(0.18))   // about 20 degrees
        repeat(3) { t.update(listOf(middle), heading = h0) }
        t.setName("toilet", t.tracks[0].id)
        t.update(listOf(middle), heading = h0)
        assertEquals("toilet", t.visible().first().name)
        t.update(listOf(middle), heading = h20)
        assertNull(t.visible().first().name)                    // held back until a look checks it
        repeat(3) { t.update(listOf(middle), heading = h20) }
        assertTrue(t.tracks[0].name == null && !t.tracks[0].asked)
    }

    @Test fun aSlowPanKeepsTheNameWhenTheThingStillLooksTheSame() {
        val t = UnknownTracker()
        val h20 = Heading.yaw(0.35)
        repeat(3) { t.update(listOf(middle), listOf(toilet), heading = h0) }
        val id = t.tracks[0].id
        t.markAsked(id, heading = h0)
        t.land("toilet", id, heading = h0)
        t.update(listOf(middle), listOf(flatLook(0.90f, 0.91f, 0.88f)), heading = h20)
        assertEquals("toilet", t.track(id)?.name)
        repeat(4) { t.update(listOf(middle), listOf(null), heading = h20) }   // re-anchored at the new heading
        assertEquals("toilet", t.track(id)?.name)
    }

    @Test fun handShakeThatComesBackIsNotATurn() {
        assertEquals(0.0, Heading.angle(Heading.yaw(0.2), Heading.yaw(0.2)), 1e-6)   // float noise, well under a degree
        assertEquals(0.35, Heading.angle(h0, Heading.yaw(0.35)), 1e-9)
        assertEquals(0.0, Heading.angle(null, h0), 0.0)
    }

    @Test fun anAnswerForAThingThatMissedACheckOrWasTurnedAwayFromIsNotUsed() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        val id = t.tracks[0].id
        t.markAsked(id, look = toilet)
        t.update(emptyList())
        t.update(listOf(middle), listOf(null))
        assertEquals(UnknownTracker.Landing.THING_CHANGED, t.land("toilet", id))

        val u = UnknownTracker()
        val h40 = Heading(0.0, kotlin.math.sin(0.35), 0.0, kotlin.math.cos(0.35))
        repeat(3) { u.update(listOf(middle), listOf(toilet), heading = h0) }
        u.markAsked(u.tracks[0].id, look = toilet, heading = h0)
        assertEquals(UnknownTracker.Landing.THING_CHANGED, u.land("toilet", u.tracks[0].id, heading = h40))
    }

    @Test fun aLateAnswerIsNotUsedWhenTheBoxJumpedOrTheViewDrifted() {
        val t = UnknownTracker()
        t.smoothing = 0.0
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        val id = t.tracks[0].id
        t.markAsked(id, look = toilet)
        t.update(listOf(Box(0.38, 0.35, 0.3, 0.3)), listOf(toilet))   // a small move: still used
        assertEquals(UnknownTracker.Landing.LANDED, t.land("toilet", id))
        val j = UnknownTracker()
        j.smoothing = 0.0
        repeat(3) { j.update(listOf(middle), listOf(toilet)) }
        val jid = j.tracks[0].id
        j.markAsked(jid, look = toilet)
        j.update(listOf(Box(0.33, 0.33, 0.48, 0.48)), listOf(toilet))  // grew 2.6 times: jumped
        assertEquals(UnknownTracker.Landing.THING_CHANGED, j.land("toilet", jid))

        val v = UnknownTracker()
        repeat(3) { v.update(listOf(middle), listOf(toilet)) }
        val scene = flatLook(0.5f, 0.5f, 0.5f)
        v.markAsked(v.tracks[0].id, scene)
        assertEquals(UnknownTracker.Landing.THING_CHANGED, v.land("toilet", v.tracks[0].id, flatLook(0.85f, 0.5f, 0.5f)))
        val w = UnknownTracker()
        repeat(3) { w.update(listOf(middle), listOf(toilet)) }
        w.markAsked(w.tracks[0].id, scene)
        assertEquals(UnknownTracker.Landing.LANDED, w.land("toilet", w.tracks[0].id, flatLook(0.53f, 0.5f, 0.5f)))
    }

    @Test fun onlyBoxesOnAnAnswerOrWhereOneJustLeftWantALook() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        t.markAsked(t.tracks[0].id); t.land("toilet", t.tracks[0].id)
        repeat(5) { t.update(emptyList()) }
        assertTrue(t.hasRecentAt(middle))
        assertFalse(t.hasRecentAt(Box(0.0, 0.0, 0.15, 0.15)))
    }

    @Test fun embeddedLooksUseCosineDistance() {
        fun unit(vararg v: Float): Look { val n = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); return Look(FloatArray(v.size) { v[it] / n }, true) }
        val a = unit(1f, 0f, 0f); val near = unit(1f, 0.3f, 0f); val far = unit(0.6f, 0.8f, 0f)
        assertEquals(0f, Look.distance(a, a), 1e-6f)
        assertTrue(a.matches(near))                            // 1 - 0.958 = 0.042
        assertFalse(a.matches(far))                            // 1 - 0.6 = 0.4
        assertEquals(1f, Look.distance(a, flatLook(1f, 0f, 0f)))   // a colour look never matches an embedding
        assertEquals(0.20f, Look.SAME_EMBEDDING)
    }

    @Test fun theEmbeddersBrightnessEveningOutIsTheSameForADarkerCopy() {
        val x = FloatArray(300) { ((it * 37) % 100) / 100f * 0.6f + 0.2f }
        val dark = FloatArray(300) { x[it] * 0.6f }
        LookEmbedder.normalize(x); LookEmbedder.normalize(dark)
        for (i in x.indices) assertEquals(x[i], dark[i], 1e-4f)
    }
}

/** The final review's must-fixes that are plain logic (12/23). */
class TeamFinalReviewTest {
    private val middle = Box(0.35, 0.35, 0.3, 0.3)
    private val toilet = flatLook(0.92f, 0.92f, 0.90f)

    @Test fun oneDownloadCallbackPerOwnerAndNoneAfterItStops() {
        val c = ReadyCallbacks()
        val team = Any(); val selfTest = Any()
        var calls = 0
        repeat(1200) { c.put(team) { calls++ } }          // asked every 3 s for an hour
        c.put(selfTest) { calls += 10 }
        assertEquals(2, c.size())
        c.remove(team)                                     // the team stopped
        c.drain().forEach { it() }
        assertEquals(10, calls)
        assertEquals(0, c.size())
    }

    @Test fun aQuestionThatCouldNotGoOutIsAskedAgainAfterTheBackOff() {
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        val p = TeamAskPlanner()
        val first = p.next(0.0, t.tracks) { t.isStable(it) }!!
        p.began(first.id); t.markAsked(first.id)
        // The crop couldn't be written (or the describer failed): not stuck as asked forever.
        t.unask(first.id); p.failed(0.0)
        assertNull(p.next(10.0, t.tracks) { t.isStable(it) })
        assertEquals(first.id, p.next(30.0, t.tracks) { t.isStable(it) }?.id)
    }

    @Test fun aBlankAnswerIsQuietNotAFailure() {
        // The engine now hands the blank text back; the team lands it as "unsure" (silent) and moves on.
        assertNull(DescriberAnswer.name(""))
        val t = UnknownTracker()
        repeat(3) { t.update(listOf(middle), listOf(toilet)) }
        val id = t.tracks[0].id
        t.markAsked(id)
        assertEquals(UnknownTracker.Landing.LANDED, t.land(DescriberAnswer.name(""), id))
        assertTrue(t.visible().isEmpty())
        assertNull(TeamAskPlanner().next(100.0, t.tracks) { t.isStable(it) })   // not asked again
    }

    @Test fun aSkippedSelfTestIsTriedAgainAMinuteLaterTheSameLaunch() {
        val g = SelfTestGate()
        assertTrue(g.tryStart(0.0))
        assertFalse(g.tryStart(3.0))                       // once per launch
        g.skipped(5.0)                                     // too hot just now
        assertFalse(g.tryStart(30.0))
        assertTrue(g.tryStart(65.0))
        assertFalse(g.tryStart(200.0))
    }

    @Test fun aThingThatLeftIsRememberedWhereItWasLastSeen() {
        val t = UnknownTracker()
        val h0 = Heading.yaw(0.0); val h10 = Heading.yaw(0.17); val h25 = Heading.yaw(0.44)
        repeat(3) { t.update(listOf(middle), listOf(toilet), heading = h0) }
        t.markAsked(t.tracks[0].id, heading = h0); t.land("toilet", t.tracks[0].id, heading = h0)
        t.update(listOf(middle), listOf(null), heading = h10)       // last seen 10 degrees on
        repeat(5) { t.update(emptyList(), heading = h10) }
        repeat(2) { t.update(listOf(middle), listOf(toilet), heading = h25) }   // 15 degrees from where last seen
        assertEquals("toilet", t.tracks.first().name)
    }

    @Test fun aPlaceThe601NamedInTheLastSecondIsNotANewUnknown() {
        val r = RecentSpotterBoxes()
        val cup = Box(0.4, 0.4, 0.1, 0.1)
        r.add(listOf(cup), 0.0)
        r.add(emptyList(), 0.3)                            // the 601 lost it under its threshold for a frame
        assertTrue(TeamGeometry.unknownCandidates(listOf(cup), r.within(0.5)).isEmpty())
        r.add(emptyList(), 1.2)
        assertEquals(listOf(cup), TeamGeometry.unknownCandidates(listOf(cup), r.within(1.2)))
    }
}
