@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// QUALITY's outliner (Matt 12/19): YOLOE outlines every thing, the 12/19 photo test's trim combo keeps the real
/// things, the 601 names its own and the describer names the rest, nearest the middle first.
struct OutlineTrimTests {
    private let g = 160

    /// An outline whose mask fills its box on the 160 grid (box in normalised units of a square 640 input).
    private func outline(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, score: Float,
                         mask: OutlineMask? = nil) -> Outline {
        let m = mask ?? OutlineMask.block(width: g, height: g, x0: Int(x * 160), y0: Int(y * 160),
                                          x1: Int(((x + w) * 160).rounded()), y1: Int(((y + h) * 160).rounded()))
        return Outline(box: CGRect(x: x, y: y, width: w, height: h), score: score, mask: m)
    }

    // MARK: Selection (outline.py)

    @Test func theNumbersAreThePhotoTests() {
        #expect(OutlineRules.minScore == 0.3)
        #expect(OutlineRules.mergeContain == 0.6)
        #expect(OutlineRules.mergeIoU == 0.5)
        #expect(OutlineRules.spotterIoU == 0.5)
        #expect(OutlineRules.selectIoU == 0.6)
        #expect(OutlineRules.maxOutlines == 12)
        #expect(OutlineRules.minSidePixels == 12)
        #expect(OutlineRules.minCropPixels == 48)
    }

    @Test func selectionKeepsTwelveHighestAndDropsSlivers() {
        var raw: [Outline] = []
        for i in 0 ..< 20 {   // 20 apart boxes, scores 0.20...0.95
            raw.append(outline(CGFloat(i % 5) * 0.2, CGFloat(i / 5) * 0.25, 0.15, 0.2, score: 0.2 + Float(i) * 0.04))
        }
        raw.append(outline(0.5, 0.5, 0.01, 0.3, score: 0.99))   // 6 px wide on a 640 frame: under 12 px
        let kept = OutlineTrim.select(raw, frameWidth: 640, frameHeight: 640)
        #expect(kept.count == 12)
        #expect(kept.first?.score == raw[19].score)
        #expect(!kept.contains { $0.score == 0.99 })
        #expect(zip(kept, kept.dropFirst()).allSatisfy { $0.score >= $1.score })
    }

    @Test func selectionDropsALowerBoxOverlappingAtIoU06() {
        let a = outline(0.1, 0.1, 0.4, 0.4, score: 0.9)
        let b = outline(0.12, 0.12, 0.4, 0.4, score: 0.8)    // IoU ~0.82 with a
        let c = outline(0.3, 0.1, 0.4, 0.4, score: 0.7)      // IoU ~0.33 with a: stays
        let kept = OutlineTrim.select([b, c, a], frameWidth: 640, frameHeight: 640)
        #expect(kept.map(\.score) == [0.9, 0.7])
    }

    // MARK: T4 score cutoff

    @Test func outlinesUnder03Go() {
        let r = OutlineTrim.trim([outline(0.0, 0.0, 0.2, 0.2, score: 0.31), outline(0.5, 0.5, 0.2, 0.2, score: 0.29),
                                  outline(0.0, 0.6, 0.2, 0.2, score: 0.3)])
        #expect(r.kept.map(\.score) == [0.31, 0.3])
        #expect(r.lowScore == 1)
        #expect(r.merged == 0)
    }

    // MARK: T2 merge parts and near-doubles (on the masks)

    @Test func aPartMostlyInsideABiggerOutlineIsMerged() {
        let dresser = outline(0.1, 0.3, 0.6, 0.5, score: 0.8)
        let drawer = outline(0.2, 0.4, 0.2, 0.1, score: 0.9)   // all inside the dresser's mask
        let r = OutlineTrim.trim([drawer, dresser])
        #expect(r.kept == [dresser])
        #expect(r.merged == 1)
    }

    @Test func twoNearDoublesKeepTheBigger() {
        let a = outline(0.1, 0.1, 0.30, 0.30, score: 0.9)
        let b = outline(0.1, 0.1, 0.34, 0.34, score: 0.5)   // a lies inside b: IoU ~0.78
        let r = OutlineTrim.trim([a, b])
        #expect(r.kept == [b])
    }

    @Test func aFanOnADresserStaysItsOwnThing() {
        // The fan's box sits on the dresser's box, but the masks barely touch: both stay (masks, not boxes).
        let dresserMask = OutlineMask.block(width: g, height: g, x0: 16, y0: 80, x1: 112, y1: 144)
        let fanMask = OutlineMask.block(width: g, height: g, x0: 40, y0: 40, x1: 72, y1: 82)   // 2 rows overlap
        let dresser = Outline(box: CGRect(x: 0.1, y: 0.25, width: 0.6, height: 0.65), score: 0.8, mask: dresserMask)
        let fan = Outline(box: CGRect(x: 0.25, y: 0.25, width: 0.2, height: 0.27), score: 0.7, mask: fanMask)
        #expect(TeamGeometry.covered(fan.box, by: dresser.box) > 0.999)
        let r = OutlineTrim.trim([dresser, fan])
        #expect(r.kept.count == 2)
    }

    @Test func aDroppedOutlineNoLongerDropsOthers() {
        // trim.py: a pair is skipped when either one is already dropped.
        let big = outline(0.0, 0.0, 0.6, 0.6, score: 0.9)
        let mid = outline(0.05, 0.05, 0.3, 0.3, score: 0.8)     // inside big: dropped
        let small = outline(0.06, 0.06, 0.1, 0.1, score: 0.7)   // inside mid and big: dropped by big
        let r = OutlineTrim.trim([big, mid, small])
        #expect(r.kept == [big])
        #expect(r.merged == 2)
    }

    @Test func theCutoffComesBeforeTheMerge() {
        // A low-score big outline must not swallow a good part: it is gone before the merge looks.
        let big = outline(0.0, 0.0, 0.6, 0.6, score: 0.2)
        let part = outline(0.1, 0.1, 0.2, 0.2, score: 0.6)
        let r = OutlineTrim.trim([big, part])
        #expect(r.kept == [part])
        #expect(r.lowScore == 1 && r.merged == 0)
    }

    // MARK: T3 the 601 names its own

    @Test func anOutlineOnA601BoxGoesToThe601() {
        let chair = CGRect(x: 0.2, y: 0.3, width: 0.3, height: 0.4)
        #expect(OutlineTrim.isSpotters(CGRect(x: 0.22, y: 0.31, width: 0.3, height: 0.4), spotter: [chair]))
        // IoU under 0.5 (a cup on a 601 table): the describer's.
        let table = CGRect(x: 0.0, y: 0.5, width: 1.0, height: 0.5)
        #expect(!OutlineTrim.isSpotters(CGRect(x: 0.4, y: 0.55, width: 0.1, height: 0.1), spotter: [table]))
    }

    @Test func theWholeRecipeOnOneFrame() {
        let spotterChair = CGRect(x: 0.05, y: 0.05, width: 0.3, height: 0.3)
        let raw = [
            outline(0.05, 0.05, 0.3, 0.3, score: 0.9),        // the 601's chair: T3
            outline(0.6, 0.6, 0.3, 0.3, score: 0.8),          // corner thing: describer
            outline(0.42, 0.42, 0.16, 0.16, score: 0.7),      // middle thing: describer, asked first
            outline(0.43, 0.43, 0.05, 0.05, score: 0.75),     // a part of the middle thing: T2
            outline(0.1, 0.6, 0.2, 0.2, score: 0.1),          // low score: T4
            outline(0.8, 0.05, 0.03, 0.03, score: 0.6),       // 19 px box, crop under 48 px: too small
        ]
        let r = OutlineTrim.run(raw, spotter: [spotterChair], frameWidth: 640, frameHeight: 640)
        #expect(r.raw == 6)
        #expect(r.selected == 6)
        #expect(r.lowScore == 1)
        #expect(r.merged == 1)
        #expect(r.by601 == 1)
        #expect(r.tooSmall == 1)
        #expect(r.knownTo601 == 0 && r.tooBig == 0)
        #expect(r.forDescriber == [CGRect(x: 0.42, y: 0.42, width: 0.16, height: 0.16),
                                   CGRect(x: 0.6, y: 0.6, width: 0.3, height: 0.3)])
    }

    @Test func anOutlineThe601AlreadyCoversIsNotAskedEvenUnder05() {
        // IoU about 0.4 with a 601 box of the same size: not the 601's by T3, but the team's usual rule says known,
        // so the describer is not asked and the thing is not said twice.
        let cup = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        let outlineBox = outline(0.48, 0.4, 0.2, 0.2, score: 0.8)
        #expect(!OutlineTrim.isSpotters(outlineBox.box, spotter: [cup]))
        let r = OutlineTrim.run([outlineBox], spotter: [cup], frameWidth: 640, frameHeight: 640)
        #expect(r.by601 == 0)
        #expect(r.knownTo601 == 1)
        #expect(r.forDescriber.isEmpty)
    }

    @Test func aSmallThingOnABig601BoxIsStillAsked() {
        // A cup on a 601 table: the table box is far bigger, so the cup stays the describer's.
        let table = CGRect(x: 0.0, y: 0.4, width: 1.0, height: 0.6)
        let r = OutlineTrim.run([outline(0.4, 0.5, 0.1, 0.1, score: 0.8)], spotter: [table], frameWidth: 640, frameHeight: 640)
        #expect(r.forDescriber.count == 1)
    }

    @Test func anOutlineOverSixTenthsOfTheFrameIsNotAsked() {
        #expect(OutlineRules.maxArea == 0.6)
        let wall = outline(0.0, 0.0, 0.9, 0.8, score: 0.9)      // 0.72 of the frame
        let shelf = outline(0.05, 0.05, 0.75, 0.75, score: 0.8) // 0.5625: asked
        let wallOnly = OutlineTrim.run([wall], spotter: [], frameWidth: 640, frameHeight: 640)
        #expect(wallOnly.tooBig == 1 && wallOnly.forDescriber.isEmpty)
        let shelfOnly = OutlineTrim.run([shelf], spotter: [], frameWidth: 640, frameHeight: 640)
        #expect(shelfOnly.tooBig == 0 && shelfOnly.forDescriber.count == 1)
    }

    // MARK: Crop size and order

    @Test func cropsUnder48PixelsAreNeverAsked() {
        // 0.03 of 640 = 19 px; + 15% each side = 25 px.
        #expect(!OutlineTrim.croppable(CGRect(x: 0.5, y: 0.5, width: 0.03, height: 0.03), frameWidth: 640, frameHeight: 640))
        // 0.06 of 1080 = 65 px + margin: big enough.
        #expect(OutlineTrim.croppable(CGRect(x: 0.5, y: 0.5, width: 0.06, height: 0.06), frameWidth: 1080, frameHeight: 1080))
    }

    @Test func centerFirstThenBigger() {
        let corner = CGRect(x: 0.0, y: 0.0, width: 0.2, height: 0.2)
        let middle = CGRect(x: 0.45, y: 0.45, width: 0.1, height: 0.1)
        let side = CGRect(x: 0.7, y: 0.4, width: 0.2, height: 0.2)
        #expect(OutlineTrim.centerFirst([corner, side, middle]) == [middle, side, corner])
        let smallMid = CGRect(x: 0.4375, y: 0.4375, width: 0.125, height: 0.125)
        let bigMid = CGRect(x: 0.25, y: 0.25, width: 0.5, height: 0.5)
        #expect(OutlineTrim.centerFirst([smallMid, bigMid]) == [bigMid, smallMid])
    }

    @Test func maskOverlapCountsSharedCells() {
        let a = OutlineMask.block(width: 10, height: 10, x0: 0, y0: 0, x1: 5, y1: 5)
        let b = OutlineMask.block(width: 10, height: 10, x0: 3, y0: 3, x1: 8, y1: 8)
        #expect(a.area == 25 && b.area == 25)
        #expect(a.overlap(b) == 4)
    }
}

/// The live step down counts the outliner's time at QUALITY.
struct OutlinerStepDownTests {
    @Test func theSelfTestCapsASlowOutlinerPhoneAtFast() {
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: 480) == .fast)
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: 250) == .quality)
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: 60) == .quality)
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: nil) == .quality)
        // Only QUALITY is capped: FAST and BASIC phones are unchanged.
        #expect(PhoneLevelRules.level(spotterFps: 30, describerSeconds: 2.5, outlinerMs: 480) == .fast)
        #expect(PhoneLevelRules.level(spotterFps: 10, describerSeconds: 0.25, outlinerMs: 480) == .basic)
    }

    @Test func anOldStoredResultWithoutTheOutlinerStillReads() throws {
        let old = #"{"level":"quality","spotterFps":29,"describerSeconds":0.25,"appVersion":"1.5 (10)","osVersion":"26.2","date":0}"#
        let r = try JSONDecoder().decode(PhoneSelfTestResult.self, from: Data(old.utf8))
        #expect(r.level == .quality)
        #expect(r.outlinerMs == nil)
    }

    private func run(_ g: inout PhoneLevelGovernor, seconds: Double, fps: Double, outlinerMs: Double?,
                     from: Double = 0) -> [PhoneLevelGovernor.Step] {
        var steps: [PhoneLevelGovernor.Step] = []
        for tenth in 0 ... Int(seconds * 10) {
            if let s = g.update(now: from + Double(tenth) / 10, spotterFps: fps, thermal: .nominal, outlinerMs: outlinerMs) {
                steps.append(s)
            }
        }
        return steps
    }

    @Test func aSlowOutlinerForFiveSecondsDropsQualityToFast() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        #expect(run(&g, seconds: 6, fps: 30, outlinerMs: 480) == [.down(.fast)])
        #expect(g.slowStepDowns == 1)
    }

    @Test func aQuickOutlinerKeepsQuality() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        #expect(run(&g, seconds: 30, fps: 30, outlinerMs: 60).isEmpty)
        #expect(g.level == .quality)
    }

    @Test func noOutlinerReadingIsNotSlow() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        #expect(run(&g, seconds: 30, fps: 30, outlinerMs: nil).isEmpty)
    }

    @Test func anOutlinerTimeOnlyCountsAtQuality() {
        var g = PhoneLevelGovernor(ceiling: .quality)
        _ = run(&g, seconds: 6, fps: 15, outlinerMs: nil)   // slow 601: down to FAST
        #expect(g.level == .fast)
        // A stale reading at FAST must not push it on to BASIC.
        #expect(run(&g, seconds: 10, fps: 30, outlinerMs: 480, from: 7).isEmpty)
        #expect(g.level == .fast)
    }
}
