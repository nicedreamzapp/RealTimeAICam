@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// The phone self-test (Matt 12/19): measure the phone, never look it up, and pick how much the team does.
struct PhoneLevelChoiceTests {
    @Test func theTwoTestPhonesLandWhereExpected() {
        // iPhone 18 Pro Max: 601 ~29 fps, describer ~0.25 s. iPhone 12 Pro Max: 601 ~30 fps, describer ~2.5 s.
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25) == .quality)
        #expect(PhoneLevelRules.level(spotterFps: 30, describerSeconds: 2.5) == .fast)
    }

    @Test func cutoffsAreInclusive() {
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: 0.8) == .quality)
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: 0.81) == .fast)
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: 5.0) == .fast)
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: 5.01) == .basic)
        #expect(PhoneLevelRules.level(spotterFps: 20, describerSeconds: 0.2) == .quality)
    }

    @Test func aSlowSpotterOrNoDescriberIsBasic() {
        #expect(PhoneLevelRules.level(spotterFps: 19.9, describerSeconds: 0.2) == .basic)
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: nil) == .basic)
        #expect(PhoneLevelRules.level(spotterFps: 60, describerSeconds: 0) == .basic)
        #expect(PhoneLevelRules.level(spotterFps: 0, describerSeconds: nil) == .basic)
    }

    private func result(describer: Double?) -> PhoneSelfTestResult {
        PhoneSelfTestResult(level: .fast, spotterFps: 30, describerSeconds: describer, describerLevel: nil,
                            describerLoadSeconds: nil, appVersion: "1.5 (10)", osVersion: "26.2", date: Date())
    }

    @Test func runsOnFirstLaunchAndAfterAnAppOrOSUpdateOnly() {
        #expect(PhoneLevelRules.needsTest(stored: nil, appVersion: "1.5 (10)", osVersion: "26.2", describerAvailable: true))
        let r = result(describer: 2.5)
        #expect(!PhoneLevelRules.needsTest(stored: r, appVersion: "1.5 (10)", osVersion: "26.2", describerAvailable: true))
        #expect(PhoneLevelRules.needsTest(stored: r, appVersion: "1.5 (11)", osVersion: "26.2", describerAvailable: true))
        #expect(PhoneLevelRules.needsTest(stored: r, appVersion: "1.5 (10)", osVersion: "26.3", describerAvailable: true))
    }

    @Test func noDescriberLastTimeRetestsOnceOneIsThere() {
        let r = result(describer: nil)
        #expect(!PhoneLevelRules.needsTest(stored: r, appVersion: "1.5 (10)", osVersion: "26.2", describerAvailable: false))
        #expect(PhoneLevelRules.needsTest(stored: r, appVersion: "1.5 (10)", osVersion: "26.2", describerAvailable: true))
    }

    @Test func neverTimesAHotPhoneLowPowerModeOrTheBackground() {
        #expect(PhoneLevelRules.canTest(thermal: .nominal, lowPower: false, active: true))
        #expect(PhoneLevelRules.canTest(thermal: .fair, lowPower: false, active: true))
        #expect(!PhoneLevelRules.canTest(thermal: .serious, lowPower: false, active: true))
        #expect(!PhoneLevelRules.canTest(thermal: .critical, lowPower: false, active: true))
        #expect(!PhoneLevelRules.canTest(thermal: .nominal, lowPower: true, active: true))
        #expect(!PhoneLevelRules.canTest(thermal: .nominal, lowPower: false, active: false))
    }

    private func measured(fps: Double, describer: Double?) -> PhoneSelfTestResult {
        PhoneSelfTestResult(level: PhoneLevelRules.level(spotterFps: fps, describerSeconds: describer), spotterFps: fps,
                            describerSeconds: describer, describerLevel: nil, describerLoadSeconds: nil,
                            appVersion: "1.5 (10)", osVersion: "26.2", date: Date())
    }

    @Test func aBasicFromTheDescribersTimeAloneIsNotSaved() {
        #expect(!PhoneLevelRules.shouldSave(measured(fps: 120, describer: 7)))   // the warm iPhone 12, 12/19
        #expect(PhoneLevelRules.shouldSave(measured(fps: 120, describer: 1.6)))   // FAST
        #expect(PhoneLevelRules.shouldSave(measured(fps: 120, describer: 0.3)))   // QUALITY
        #expect(PhoneLevelRules.shouldSave(measured(fps: 12, describer: 7)))      // the 601 itself too slow
        #expect(PhoneLevelRules.shouldSave(measured(fps: 120, describer: nil)))   // no model: re-tested once one arrives
    }

    @Test func theResultSurvivesStorage() throws {
        let r = result(describer: 2.5)
        let back = try JSONDecoder().decode(PhoneSelfTestResult.self, from: JSONEncoder().encode(r))
        #expect(back == r)
    }
}

struct PhoneLevelGovernorTests {
    /// Readings ten a second from `from` to `to` seconds.
    private func run(_ g: inout PhoneLevelGovernor, from: Double, to: Double, fps: Double,
                     thermal: ProcessInfo.ThermalState = .nominal) -> [PhoneLevelGovernor.Step] {
        var steps: [PhoneLevelGovernor.Step] = []
        for tenth in Int((from * 10).rounded()) ... Int((to * 10).rounded()) {
            if let s = g.update(now: Double(tenth) / 10, spotterFps: fps, thermal: thermal) { steps.append(s) }
        }
        return steps
    }

    @Test func slowForFiveSecondsStepsDownOne() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        #expect(run(&g, from: 0, to: 4.8, fps: 15).isEmpty)
        #expect(run(&g, from: 4.9, to: 5.05, fps: 15) == [.down(.fast)])
        #expect(g.level == .fast)
    }

    @Test func eachStepDownNeedsItsOwnFiveSeconds() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        let steps = run(&g, from: 0, to: 9.0, fps: 15)
        #expect(steps == [.down(.fast)])
        #expect(run(&g, from: 9.1, to: 10.1, fps: 15) == [.down(.basic)])
        #expect(run(&g, from: 10.2, to: 30, fps: 15).isEmpty)   // never below basic
        #expect(g.level == .basic)
    }

    @Test func aHotPhoneStepsDownEvenAtFullSpeed() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        #expect(run(&g, from: 0, to: 5.05, fps: 30, thermal: .serious) == [.down(.fast)])
        var c = PhoneLevelGovernor(ceiling: .fast)
        #expect(run(&c, from: 0, to: 5.05, fps: 30, thermal: .critical) == [.down(.basic)])
    }

    @Test func aShortDipDoesNothing() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 4, fps: 15)
        _ = run(&g, from: 4.1, to: 4.5, fps: 30)
        #expect(run(&g, from: 4.6, to: 8, fps: 15).isEmpty)
        #expect(g.level == .quality)
    }

    @Test func coolAndQuickForAMinuteStepsBackUpAfterHeat() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 5.05, fps: 30, thermal: .serious)
        #expect(g.level == .fast)
        #expect(g.stepUpWait == 60)
        #expect(run(&g, from: 5.1, to: 65.0, fps: 30, thermal: .fair).isEmpty)
        #expect(run(&g, from: 65.1, to: 65.3, fps: 30, thermal: .fair) == [.up(.quality)])
    }

    @Test func between20And25NeitherStepsDownNorUp() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 5.05, fps: 15)
        #expect(run(&g, from: 5.1, to: 200, fps: 22).isEmpty)
        #expect(g.level == .fast)
    }

    @Test func neverRisesAboveTheSelfTestLevel() {
        var g = PhoneLevelGovernor(ceiling: .fast)
        #expect(run(&g, from: 0, to: 300, fps: 60).isEmpty)
        #expect(g.level == .fast)
        var b = PhoneLevelGovernor(ceiling: .basic)
        #expect(run(&b, from: 0, to: 300, fps: 60).isEmpty)
        #expect(b.level == .basic)
        var d = PhoneLevelGovernor(ceiling: .fast)
        _ = run(&d, from: 0, to: 5.05, fps: 10)
        #expect(d.level == .basic)
        #expect(run(&d, from: 5.1, to: 600, fps: 60) == [.up(.fast)])
        #expect(d.level == .fast)
    }

    @Test func eachSlowStepDownDoublesTheWaitBeforeSteppingUp() {
        // The team itself slows the 601: FAST -> BASIC -> FAST must not flip every minute.
        var g = PhoneLevelGovernor(ceiling: .fast)
        _ = run(&g, from: 0, to: 5.0, fps: 15)
        #expect(g.level == .basic && g.slowStepDowns == 1 && g.stepUpWait == 120)
        #expect(run(&g, from: 5.1, to: 125.0, fps: 30).isEmpty)
        #expect(run(&g, from: 125.1, to: 125.2, fps: 30) == [.up(.fast)])
        // slow again: down, and now four minutes before the next try
        _ = run(&g, from: 125.3, to: 130.3, fps: 15)
        #expect(g.level == .basic && g.stepUpWait == 240)
        #expect(run(&g, from: 130.4, to: 370.3, fps: 30).isEmpty)
        #expect(run(&g, from: 370.4, to: 370.5, fps: 30) == [.up(.fast)])
    }

    @Test func theWaitBeforeSteppingUpStopsGrowingAt16Minutes() {
        var g = PhoneLevelGovernor(ceiling: .fast)
        var t = 0.0
        for _ in 0 ..< 8 {
            _ = run(&g, from: t, to: t + 5, fps: 10)   // down
            _ = run(&g, from: t + 5.1, to: t + 5.1 + g.stepUpWait, fps: 30)   // back up
            t += 6 + g.stepUpWait
        }
        #expect(g.stepUpWait == PhoneLevelRules.maxStepUpAfter)
    }

    @Test func aHotStepDownDoesNotGrowTheWait() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 5.0, fps: 30, thermal: .critical)
        #expect(g.level == .fast && g.slowStepDowns == 0 && g.stepUpWait == 60)
    }

    @Test func aGapInReadingsStartsTheClocksOver() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 4, fps: 15)
        // camera paused 10 s, then slow again: needs 5 fresh seconds
        #expect(run(&g, from: 14, to: 18.5, fps: 15).isEmpty)
        #expect(run(&g, from: 18.6, to: 19.1, fps: 15) == [.down(.fast)])
    }

    @Test func aNewSelfTestResultResetsTheLevel() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, from: 0, to: 5.05, fps: 15)
        g.setCeiling(.fast)
        #expect(g.level == .fast && g.ceiling == .fast)
    }
}

struct FastLevelCenterPickTests {
    private func track(_ r: CGRect) -> UnknownTracker.Track { UnknownTracker.Track(id: UUID(), rect: r, hits: 5, misses: 0) }
    private let always: (UnknownTracker.Track) -> Bool = { _ in true }

    @Test func fastAsksOnlyTheThingNearestTheMiddle() {
        var p = TeamAskPlanner()
        p.centerOnly = true
        let bigCorner = track(CGRect(x: 0, y: 0, width: 0.4, height: 0.4))
        let smallMiddle = track(CGRect(x: 0.45, y: 0.47, width: 0.1, height: 0.1))
        #expect(p.next(now: 0, tracks: [bigCorner, smallMiddle], isStable: always)?.id == smallMiddle.id)
        // QUALITY picks by size and place instead
        p.centerOnly = false
        #expect(p.next(now: 0, tracks: [bigCorner, smallMiddle], isStable: always)?.id == bigCorner.id)
    }

    @Test func aNamedOrAskedMiddleThingDoesNotBlockTheOthers() {
        var p = TeamAskPlanner()
        p.centerOnly = true
        var named = track(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        named.asked = true
        named.answered = true
        named.name = "lamp"
        var waiting = track(CGRect(x: 0.42, y: 0.42, width: 0.15, height: 0.15))
        waiting.asked = true
        let near = track(CGRect(x: 0.2, y: 0.2, width: 0.2, height: 0.2))
        let far = track(CGRect(x: 0.0, y: 0.0, width: 0.2, height: 0.2))
        #expect(p.next(now: 0, tracks: [named, waiting, far, near], isStable: always)?.id == near.id)
        #expect(p.next(now: 0, tracks: [named, waiting], isStable: always) == nil)
    }

    @Test func anUnstableMiddleThingDoesNotBlockTheNearestStableOne() {
        var p = TeamAskPlanner()
        p.centerOnly = true
        var flicker = track(CGRect(x: 0.45, y: 0.45, width: 0.1, height: 0.1))
        flicker.hits = 1
        let stable = track(CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2))
        let tracker = UnknownTracker()
        #expect(p.next(now: 0, tracks: [flicker, stable], isStable: { tracker.isStable($0) })?.id == stable.id)
    }

    @Test func fastStillWaitsBetweenQuestions() {
        var p = TeamAskPlanner()
        p.centerOnly = true
        p.began(UUID())
        #expect(p.next(now: 0, tracks: [track(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))], isStable: always) == nil)
    }

    @Test func levelsStepOneAtATime() {
        #expect(PhoneLevel.quality.lower == .fast && PhoneLevel.fast.lower == .basic && PhoneLevel.basic.lower == .basic)
        #expect(PhoneLevel.basic.higher == .fast && PhoneLevel.fast.higher == .quality && PhoneLevel.quality.higher == .quality)
        #expect(PhoneLevel.basic < .fast && PhoneLevel.fast < .quality)
    }
}
