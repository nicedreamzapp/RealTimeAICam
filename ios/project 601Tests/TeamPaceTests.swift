@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// Matt 12/22: "It needs to send the picture to the other model faster." QUALITY goes faster on a cool phone;
/// FAST and BASIC keep the 12/19 pace.
struct TeamPaceTests {
    @Test func qualityAsksAgainAlmostAtOnceWhenCool() {
        #expect(TeamPace.minGap(level: .quality, outlining: true, thermal: .nominal) == 0.1)
        #expect(TeamPace.minGap(level: .quality, outlining: true, thermal: .fair) == 0.6)   // backs off at the first warmth
        #expect(TeamPace.minGap(level: .quality, outlining: true, thermal: .serious) == 0.6)
        // While the outliner loads or downloads (saliency), and at FAST and BASIC: the old 1.5 s.
        #expect(TeamPace.minGap(level: .quality, outlining: false, thermal: .nominal) == 1.5)
        #expect(TeamPace.minGap(level: .fast, outlining: false, thermal: .nominal) == 1.5)
        #expect(TeamPace.minGap(level: .basic, outlining: false, thermal: .nominal) == 1.5)
    }

    @Test func qualityChecksUpToFiveTimesASecondFastKeepsThree() {
        #expect(abs(TeamPace.checkInterval(level: .quality, outlinerSeconds: nil, thermal: .nominal) - 0.2) < 1e-9)
        // iPhone 18: the outliner about 110 ms a frame, at most half the time: a check every 0.22 s.
        #expect(abs(TeamPace.checkInterval(level: .quality, outlinerSeconds: 0.11, thermal: .nominal) - 0.22) < 1e-9)
        // Warm: back to three a second and a third of the time.
        #expect(abs(TeamPace.checkInterval(level: .quality, outlinerSeconds: 0.11, thermal: .fair) - 1.0 / 3) < 1e-9)
        #expect(abs(TeamPace.checkInterval(level: .quality, outlinerSeconds: 0.11, thermal: .serious) - 1.0 / 3) < 1e-9)
        #expect(abs(TeamPace.checkInterval(level: .quality, outlinerSeconds: 0.2, thermal: .serious) - 0.6) < 1e-9)
        #expect(abs(TeamPace.checkInterval(level: .fast, outlinerSeconds: nil, thermal: .nominal) - 1.0 / 3) < 1e-9)
    }

    @Test func qualityNeedsTwoChecksAndNeverOne() {
        #expect(TeamPace.stableHits(level: .quality) == 2)
        #expect(TeamPace.stableHits(level: .fast) == 3)
        #expect(TeamPace.stableHits(level: .basic) == 3)
        var t = UnknownTracker()
        t.stableHits = TeamPace.stableHits(level: .quality)
        let middle = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        t.update(with: [middle])
        #expect(!t.isStable(t.tracks[0]))   // a one-check blip in the middle is not asked about
        t.update(with: [middle])
        #expect(t.isStable(t.tracks[0]))
    }

    @Test func fastStillNeedsThreeChecks() {
        var t = UnknownTracker()
        t.stableHits = TeamPace.stableHits(level: .fast)
        let middle = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        t.update(with: [middle]); t.update(with: [middle])
        #expect(!t.isStable(t.tracks[0]))
        t.update(with: [middle])
        #expect(t.isStable(t.tracks[0]))
    }

    @Test func theNewestThingInTheMiddleGoesBeforeOlderOutlines() {
        var t = UnknownTracker()
        t.stableHits = 2
        let big = CGRect(x: 0.05, y: 0.05, width: 0.5, height: 0.5)       // older, bigger, off centre
        let olderMiddle = CGRect(x: 0.32, y: 0.55, width: 0.15, height: 0.15)
        for _ in 0 ..< 3 { t.update(with: [big, olderMiddle]) }
        let pointedAt = CGRect(x: 0.45, y: 0.4, width: 0.12, height: 0.12)   // just pointed at
        for _ in 0 ..< 2 { t.update(with: [big, olderMiddle, pointedAt]) }
        var p = TeamAskPlanner()
        p.newestNearMiddleFirst = true
        let ask = p.next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) })
        #expect(ask?.rect.midX ?? 0 > 0.45 && ask?.rect.midX ?? 0 < 0.55)
        // Without it (FAST, BASIC), the old rule picks the biggest most central one.
        let old = TeamAskPlanner().next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) })
        #expect(old?.rect.width ?? 0 > 0.4)
    }

    @Test func aThingThatLeftTheFrameIsNotAsked() {
        var t = UnknownTracker()
        let a = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        for _ in 0 ..< 3 { t.update(with: [a]) }
        t.update(with: [])   // gone from this check (still tracked for a moment)
        #expect(t.tracks.count == 1)
        var p = TeamAskPlanner()
        p.newestNearMiddleFirst = true
        #expect(p.next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) }) == nil)
        t.update(with: [a])
        #expect(p.next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) }) != nil)
    }

    @Test func theGovernorAndSelfTestThresholdsAreUnchanged() {
        #expect(PhoneLevelRules.maxOutlinerMs == 250)
        #expect(PhoneLevelRules.qualityMaxDescriberSeconds == 0.8)
        #expect(PhoneLevelRules.stepDownFps == 20)
    }
}
