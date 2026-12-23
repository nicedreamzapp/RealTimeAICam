package com.mattmacosko.realtimeaicam.team

import com.mattmacosko.realtimeaicam.team.PhoneLevelGovernor.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iPhone's PhoneLevelTests and OutlinerStepDownTests: level choice, storage and the live governor. */
class PhoneLevelChoiceTest {
    private fun level(fps: Double, d: Double?, o: Double? = null) = PhoneLevelRules.level(fps, d, o)

    @Test fun theTwoTestPhonesLandWhereExpected() {
        assertEquals(PhoneLevel.QUALITY, level(29.0, 0.25))
        assertEquals(PhoneLevel.FAST, level(30.0, 2.5))
    }

    @Test fun cutoffsAreInclusive() {
        assertEquals(PhoneLevel.QUALITY, level(60.0, 0.8))
        assertEquals(PhoneLevel.FAST, level(60.0, 0.81))
        assertEquals(PhoneLevel.FAST, level(60.0, 5.0))
        assertEquals(PhoneLevel.BASIC, level(60.0, 5.01))
        assertEquals(PhoneLevel.QUALITY, level(20.0, 0.2))
    }

    @Test fun aSlowSpotterOrNoDescriberIsBasic() {
        assertEquals(PhoneLevel.BASIC, level(19.9, 0.2))
        assertEquals(PhoneLevel.BASIC, level(60.0, null))
        assertEquals(PhoneLevel.BASIC, level(60.0, 0.0))
        assertEquals(PhoneLevel.BASIC, level(0.0, null))
    }

    @Test fun aLowMemoryPhoneWhoseDescriberWontLoadStaysBasic() {
        // Under ~6 GB the describer may not load beside the 601: no answer time, so the 601 alone.
        assertEquals(6_000_000_000L, PhoneLevelRules.LOW_MEMORY_BYTES)
        assertEquals(PhoneLevel.BASIC, level(45.0, null, 60.0))
    }

    @Test fun theSelfTestCapsASlowOutlinerPhoneAtFast() {
        assertEquals(PhoneLevel.FAST, level(29.0, 0.25, 480.0))
        assertEquals(PhoneLevel.QUALITY, level(29.0, 0.25, 250.0))
        assertEquals(PhoneLevel.QUALITY, level(29.0, 0.25, 60.0))
        assertEquals(PhoneLevel.QUALITY, level(29.0, 0.25, null))
        assertEquals(PhoneLevel.FAST, level(30.0, 2.5, 480.0))
        assertEquals(PhoneLevel.BASIC, level(10.0, 0.25, 480.0))
    }

    private fun result(describer: Double?, fps: Double = 30.0, level: PhoneLevel = PhoneLevel.FAST) =
        PhoneSelfTestResult(level, fps, describer, null, null, null, "1.31 (37)", "16 123", 0L)

    @Test fun runsOnFirstLaunchAndAfterAnAppOrOsUpdateOnly() {
        assertTrue(PhoneLevelRules.needsTest(null, "1.31 (37)", "16 123", true))
        val r = result(2.5)
        assertFalse(PhoneLevelRules.needsTest(r, "1.31 (37)", "16 123", true))
        assertTrue(PhoneLevelRules.needsTest(r, "1.31 (38)", "16 123", true))
        assertTrue(PhoneLevelRules.needsTest(r, "1.31 (37)", "16 124", true))
    }

    @Test fun noDescriberLastTimeRetestsOnceOneIsThere() {
        val r = result(null)
        assertFalse(PhoneLevelRules.needsTest(r, "1.31 (37)", "16 123", false))
        assertTrue(PhoneLevelRules.needsTest(r, "1.31 (37)", "16 123", true))
    }

    @Test fun neverTimesAHotPhoneBatterySaverOrTheBackground() {
        assertTrue(PhoneLevelRules.canTest(Thermal.NOMINAL, false, true))
        assertTrue(PhoneLevelRules.canTest(Thermal.FAIR, false, true))
        assertFalse(PhoneLevelRules.canTest(Thermal.SERIOUS, false, true))
        assertFalse(PhoneLevelRules.canTest(Thermal.CRITICAL, false, true))
        assertFalse(PhoneLevelRules.canTest(Thermal.NOMINAL, true, true))
        assertFalse(PhoneLevelRules.canTest(Thermal.NOMINAL, false, false))
    }

    @Test fun androidThermalStatusMapsToTheIphonesSteps() {
        assertEquals(Thermal.NOMINAL, Thermal.fromAndroidStatus(0))
        assertEquals(Thermal.FAIR, Thermal.fromAndroidStatus(1))   // LIGHT is not cool (12/23 review)
        assertEquals(Thermal.FAIR, Thermal.fromAndroidStatus(2))
        assertEquals(Thermal.SERIOUS, Thermal.fromAndroidStatus(3))
        assertEquals(Thermal.CRITICAL, Thermal.fromAndroidStatus(4))
        assertEquals(Thermal.CRITICAL, Thermal.fromAndroidStatus(6))
    }

    private fun measured(fps: Double, d: Double?) = result(d, fps, PhoneLevelRules.level(fps, d))

    @Test fun aBasicFromTheDescribersTimeAloneIsNotSaved() {
        assertFalse(PhoneLevelRules.shouldSave(measured(120.0, 7.0)))
        assertTrue(PhoneLevelRules.shouldSave(measured(120.0, 1.6)))
        assertTrue(PhoneLevelRules.shouldSave(measured(120.0, 0.3)))
        assertTrue(PhoneLevelRules.shouldSave(measured(12.0, 7.0)))
        assertTrue(PhoneLevelRules.shouldSave(measured(120.0, null)))
    }

    @Test fun theResultSurvivesStorage() {
        val r = PhoneSelfTestResult(PhoneLevel.QUALITY, 31.5, 0.42, "balanced", 3.1, 120.0, "1.31 (37)", "16 123", 1_766_000_000_000L)
        assertEquals(r, PhoneSelfTestResult.decode(r.encode()))
        val noOutliner = result(2.5)
        assertEquals(noOutliner, PhoneSelfTestResult.decode(noOutliner.encode()))
    }

    @Test fun anOldStoredResultWithoutTheOutlinerStillReads() {
        val r = PhoneSelfTestResult.decode("level=quality\nspotterFps=29\ndescriberSeconds=0.25\nappVersion=1.31 (37)\nosVersion=16 1\ndate=0\n")!!
        assertEquals(PhoneLevel.QUALITY, r.level)
        assertNull(r.outlinerMs)
        assertNull(PhoneSelfTestResult.decode("garbage"))
    }

    @Test fun levelsStepOneAtATime() {
        assertTrue(PhoneLevel.QUALITY.lower == PhoneLevel.FAST && PhoneLevel.FAST.lower == PhoneLevel.BASIC && PhoneLevel.BASIC.lower == PhoneLevel.BASIC)
        assertTrue(PhoneLevel.BASIC.higher == PhoneLevel.FAST && PhoneLevel.FAST.higher == PhoneLevel.QUALITY && PhoneLevel.QUALITY.higher == PhoneLevel.QUALITY)
        assertTrue(PhoneLevel.BASIC < PhoneLevel.FAST && PhoneLevel.FAST < PhoneLevel.QUALITY)
    }
}

class PhoneLevelGovernorTest {
    /** Readings ten a second from [from] to [to] seconds. */
    private fun run(g: PhoneLevelGovernor, from: Double, to: Double, fps: Double, thermal: Thermal = Thermal.NOMINAL,
                    outlinerMs: Double? = null): List<Step> {
        val steps = ArrayList<Step>()
        for (tenth in Math.round(from * 10).toInt()..Math.round(to * 10).toInt()) {
            g.update(tenth / 10.0, fps, thermal, outlinerMs)?.let { steps.add(it) }
        }
        return steps
    }

    @Test fun slowForFiveSecondsStepsDownOne() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        assertTrue(run(g, 0.0, 4.8, 15.0).isEmpty())
        assertEquals(listOf(Step.Down(PhoneLevel.FAST)), run(g, 4.9, 5.05, 15.0))
    }

    @Test fun eachStepDownNeedsItsOwnFiveSeconds() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        assertEquals(listOf(Step.Down(PhoneLevel.FAST)), run(g, 0.0, 9.0, 15.0))
        assertEquals(listOf(Step.Down(PhoneLevel.BASIC)), run(g, 9.1, 10.1, 15.0))
        assertTrue(run(g, 10.2, 30.0, 15.0).isEmpty())
        assertEquals(PhoneLevel.BASIC, g.level)
    }

    @Test fun aHotPhoneStepsDownEvenAtFullSpeed() {
        assertEquals(listOf(Step.Down(PhoneLevel.FAST)), run(PhoneLevelGovernor(PhoneLevel.QUALITY), 0.0, 5.05, 30.0, Thermal.SERIOUS))
        assertEquals(listOf(Step.Down(PhoneLevel.BASIC)), run(PhoneLevelGovernor(PhoneLevel.FAST), 0.0, 5.05, 30.0, Thermal.CRITICAL))
    }

    @Test fun aShortDipDoesNothing() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 4.0, 15.0); run(g, 4.1, 4.5, 30.0)
        assertTrue(run(g, 4.6, 8.0, 15.0).isEmpty())
        assertEquals(PhoneLevel.QUALITY, g.level)
    }

    @Test fun coolAndQuickForAMinuteStepsBackUpAfterHeat() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 5.05, 30.0, Thermal.SERIOUS)
        assertEquals(PhoneLevel.FAST, g.level)
        assertEquals(60.0, g.stepUpWait, 0.0)
        assertTrue(run(g, 5.1, 65.0, 30.0, Thermal.FAIR).isEmpty())
        assertEquals(listOf(Step.Up(PhoneLevel.QUALITY)), run(g, 65.1, 65.3, 30.0, Thermal.FAIR))
    }

    @Test fun between20And25NeitherStepsDownNorUp() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 5.05, 15.0)
        assertTrue(run(g, 5.1, 200.0, 22.0).isEmpty())
        assertEquals(PhoneLevel.FAST, g.level)
    }

    @Test fun neverRisesAboveTheSelfTestLevel() {
        val g = PhoneLevelGovernor(PhoneLevel.FAST)
        assertTrue(run(g, 0.0, 300.0, 60.0).isEmpty())
        val b = PhoneLevelGovernor(PhoneLevel.BASIC)
        assertTrue(run(b, 0.0, 300.0, 60.0).isEmpty())
        val d = PhoneLevelGovernor(PhoneLevel.FAST)
        run(d, 0.0, 5.05, 10.0)
        assertEquals(PhoneLevel.BASIC, d.level)
        assertEquals(listOf(Step.Up(PhoneLevel.FAST)), run(d, 5.1, 600.0, 60.0))
    }

    @Test fun eachSlowStepDownDoublesTheWaitBeforeSteppingUp() {
        val g = PhoneLevelGovernor(PhoneLevel.FAST)
        run(g, 0.0, 5.0, 15.0)
        assertTrue(g.level == PhoneLevel.BASIC && g.slowStepDowns == 1 && g.stepUpWait == 120.0)
        assertTrue(run(g, 5.1, 125.0, 30.0).isEmpty())
        assertEquals(listOf(Step.Up(PhoneLevel.FAST)), run(g, 125.1, 125.2, 30.0))
        run(g, 125.3, 130.3, 15.0)
        assertTrue(g.level == PhoneLevel.BASIC && g.stepUpWait == 240.0)
        assertTrue(run(g, 130.4, 370.3, 30.0).isEmpty())
        assertEquals(listOf(Step.Up(PhoneLevel.FAST)), run(g, 370.4, 370.5, 30.0))
    }

    @Test fun theWaitBeforeSteppingUpStopsGrowingAt16Minutes() {
        val g = PhoneLevelGovernor(PhoneLevel.FAST)
        var t = 0.0
        repeat(8) {
            run(g, t, t + 5, 10.0)
            run(g, t + 5.1, t + 5.1 + g.stepUpWait, 30.0)
            t += 6 + g.stepUpWait
        }
        assertEquals(PhoneLevelRules.MAX_STEP_UP_AFTER, g.stepUpWait, 0.0)
    }

    @Test fun aHotStepDownDoesNotGrowTheWait() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 5.0, 30.0, Thermal.CRITICAL)
        assertTrue(g.level == PhoneLevel.FAST && g.slowStepDowns == 0 && g.stepUpWait == 60.0)
    }

    @Test fun aGapInReadingsStartsTheClocksOver() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 4.0, 15.0)
        assertTrue(run(g, 14.0, 18.5, 15.0).isEmpty())
        assertEquals(listOf(Step.Down(PhoneLevel.FAST)), run(g, 18.6, 19.1, 15.0))
    }

    @Test fun aNewSelfTestResultResetsTheLevel() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 5.05, 15.0)
        g.setCeiling(PhoneLevel.FAST)
        assertTrue(g.level == PhoneLevel.FAST && g.ceiling == PhoneLevel.FAST)
    }

    // ---- The outliner's time at QUALITY ----

    @Test fun aSlowOutlinerForFiveSecondsDropsQualityToFast() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        assertEquals(listOf(Step.Down(PhoneLevel.FAST)), run(g, 0.0, 6.0, 30.0, outlinerMs = 480.0))
        assertEquals(1, g.slowStepDowns)
    }

    @Test fun aQuickOutlinerKeepsQuality() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        assertTrue(run(g, 0.0, 30.0, 30.0, outlinerMs = 60.0).isEmpty())
        assertEquals(PhoneLevel.QUALITY, g.level)
    }

    @Test fun noOutlinerReadingIsNotSlow() {
        assertTrue(run(PhoneLevelGovernor(PhoneLevel.QUALITY), 0.0, 30.0, 30.0).isEmpty())
    }

    @Test fun anOutlinerTimeOnlyCountsAtQuality() {
        val g = PhoneLevelGovernor(PhoneLevel.QUALITY)
        run(g, 0.0, 6.0, 15.0)
        assertEquals(PhoneLevel.FAST, g.level)
        assertTrue(run(g, 7.0, 17.0, 30.0, outlinerMs = 480.0).isEmpty())
        assertEquals(PhoneLevel.FAST, g.level)
    }

    @Test fun theAppWideLevelIsBasicWhileTestingAndUntilAResult() {
        PhoneLevels.resetForTests()
        assertEquals(PhoneLevel.BASIC, PhoneLevels.level)
        PhoneLevels.adopt(PhoneSelfTestResult(PhoneLevel.QUALITY, 30.0, 0.3, null, null, null, "a", "b", 0))
        assertEquals(PhoneLevel.QUALITY, PhoneLevels.level)
        PhoneLevels.setTesting(true)
        assertEquals(PhoneLevel.BASIC, PhoneLevels.level)
        PhoneLevels.setTesting(false)
        PhoneLevels.forcedLevel = PhoneLevel.FAST
        assertEquals(PhoneLevel.FAST, PhoneLevels.level)
        PhoneLevels.resetForTests()
    }
}
