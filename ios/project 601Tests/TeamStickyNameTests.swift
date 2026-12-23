@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// Matt 12/22: "pointing it toward a hairbrush and different things, and it's still saying it's a toilet", "it saw a
/// pink Barbie shampoo thing and it wanted to call other objects that same thing". A name stays only with the thing
/// it was given to. Plain-logic stand-in looks here; TeamLookPhotoTests does the same on real photo crops.
struct TeamStickyNameTests {
    private let middle = CGRect(x: 0.35, y: 0.35, width: 0.3, height: 0.3)

    private func look(_ r: Float, _ g: Float, _ b: Float) -> Look {
        Look(values: (0 ..< 16).flatMap { _ in [r, g, b] })
    }
    private var toilet: Look { look(0.92, 0.92, 0.90) }      // white porcelain
    private var hairbrush: Look { look(0.15, 0.12, 0.14) }   // black bristles
    private var shampoo: Look { look(0.95, 0.45, 0.70) }     // the pink bottle

    /// A stable track in the middle, named `name` while it looked like `l`.
    private func named(_ name: String, _ l: Look) -> UnknownTracker {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [l]) }
        t.markAsked(t.tracks[0].id)
        #expect(t.land(name, for: t.tracks[0].id) == .landed)
        return t
    }

    @Test func panningFromAToiletToAHairbrushDoesNotSayToilet() {
        var t = named("toilet", toilet)
        let id = t.tracks[0].id
        // The phone pans; the box slides a little and now sits on the hairbrush.
        t.update(with: [middle.offsetBy(dx: 0.03, dy: 0)], looks: [hairbrush])
        let now = try! #require(t.track(id))
        #expect(now.name == nil && !now.asked && !now.answered)
        #expect(t.lastForgotten == 1)
        #expect(!t.visible().contains { $0.name == "toilet" })
        // And it is the next thing asked about.
        #expect(TeamAskPlanner().next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) })?.id == id)
    }

    @Test func aDifferentThingInTheSameSpotIsAskedFresh() {
        var t = named("shampoo bottle", shampoo)
        for _ in 0 ..< 5 { t.update(with: []) }                       // the bottle leaves the frame
        #expect(t.tracks.isEmpty && t.recent.count == 1)
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [hairbrush]) }   // something else, same spot
        let fresh = try! #require(t.tracks.first)
        #expect(fresh.name == nil && !fresh.asked)
        #expect(TeamAskPlanner().next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) })?.id == fresh.id)
    }

    @Test func theSameThingFlickeringKeepsItsName() {
        var t = named("ceiling panel", look(0.80, 0.80, 0.78))
        for _ in 0 ..< 5 { t.update(with: []) }
        for _ in 0 ..< 3 { t.update(with: [middle.offsetBy(dx: 0.01, dy: 0.01)], looks: [look(0.78, 0.79, 0.76)]) }
        #expect(t.tracks.first?.name == "ceiling panel" && t.tracks.first?.asked == true)
        // Seen again and again: never asked twice.
        for _ in 0 ..< 10 { t.update(with: [middle], looks: [look(0.81, 0.80, 0.79)]) }
        #expect(t.tracks.count == 1 && t.tracks[0].name == "ceiling panel")
    }

    @Test func aSecondBoxOnTheSameSpotOnlyTakesTheNameIfItLooksTheSame() {
        var t = named("toilet", toilet)
        let beside = middle.insetBy(dx: 0.05, dy: 0.05)
        t.update(with: [middle, beside.offsetBy(dx: 0.0, dy: 0.0)], looks: [toilet, hairbrush])
        let second = try! #require(t.tracks.last)
        #expect(second.name == nil && !second.asked)
    }

    @Test func anAnswerForAThingThatLeftWhileTheDescriberThoughtIsNotUsed() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [toilet]) }
        let id = t.tracks[0].id
        t.markAsked(id)
        t.update(with: [middle], looks: [hairbrush])   // camera moved before the answer came back
        #expect(t.land("toilet", for: id) == .thingChanged)
        #expect(t.track(id)?.name == nil && t.track(id)?.asked == false)
    }

    @Test func turningToANewViewForgetsWhatLeftAndChecksWhatIsOnScreen() {
        var t = named("toilet", toilet)
        var gone = named("shampoo bottle", shampoo)
        for _ in 0 ..< 5 { gone.update(with: []) }
        #expect(gone.recent.count == 1)
        gone.sceneChanged()
        #expect(gone.recent.isEmpty)

        t.sceneChanged()
        #expect(t.visible().first?.name == nil)   // not spoken until checked
        t.update(with: [middle], looks: [toilet])  // still the toilet: name back
        #expect(t.visible().first?.name == "toilet")

        t.sceneChanged()
        for _ in 0 ..< 4 { t.update(with: [middle], looks: [nil]) }   // nothing to check it against: asked again
        #expect(t.tracks.first?.name == nil && t.tracks.first?.asked == false)
    }

    @Test func withNoLookABigMoveLosesTheName() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle]) }
        t.setName("toilet", for: t.tracks[0].id)
        t.update(with: [middle.offsetBy(dx: 0.02, dy: 0)])
        #expect(t.tracks[0].name == "toilet")      // small move: same thing
        // The smoothed box creeps far from where it was named.
        for i in 1 ... 20 { t.update(with: [middle.offsetBy(dx: 0.02 * Double(i) + 0.02, dy: 0)]) }
        #expect(t.tracks[0].name == nil)
    }

    @Test func movedFarIsHalfItsSizeOrTwiceTheArea() {
        let r = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        #expect(!UnknownTracker.movedFar(from: r, to: r.offsetBy(dx: 0.09, dy: 0)))
        #expect(UnknownTracker.movedFar(from: r, to: r.offsetBy(dx: 0.11, dy: 0)))
        #expect(UnknownTracker.movedFar(from: r, to: r.insetBy(dx: -0.08, dy: -0.08)))
        #expect(!UnknownTracker.movedFar(from: r, to: r.insetBy(dx: -0.02, dy: -0.02)))
    }

    @Test func looksTellThingsApartAndForgiveSmallChanges() {
        #expect(!toilet.matches(hairbrush))
        #expect(!shampoo.matches(toilet))
        #expect(toilet.matches(look(0.88, 0.90, 0.86)))
        #expect(Look.distance(toilet, toilet) == 0)
        #expect(Look.distance(Look(values: []), toilet).isInfinite)
    }

    @Test func aSlowPanStopsAnAnswerBeingReusedForATwinAcrossTheRoom() {
        // Two ceiling panels that look the same: the phone turned 30 degrees, so the second is asked about.
        var t = UnknownTracker()
        let h0 = Heading(x: 0, y: 0, z: 0, w: 1)
        let h30 = Heading(x: 0, y: sin(0.26), z: 0, w: cos(0.26))
        let panel = look(0.80, 0.80, 0.78)
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [panel], heading: h0) }
        t.markAsked(t.tracks[0].id, heading: h0)
        #expect(t.land("ceiling panel", for: t.tracks[0].id, heading: h0) == .landed)
        for _ in 0 ..< 5 { t.update(with: [], heading: h0) }
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [panel], heading: h30) }
        #expect(t.tracks.first?.asked == false)
        #expect(Heading.angle(h0, h30) > 0.5)
    }

    @Test func aNameWithNoLookIsDroppedAfterTheRoomTurnsAround() {
        var t = UnknownTracker()
        let h0 = Heading(x: 0, y: 0, z: 0, w: 1)
        let h20 = Heading(x: 0, y: sin(0.18), z: 0, w: cos(0.18))   // about 20 degrees
        for _ in 0 ..< 3 { t.update(with: [middle], heading: h0) }
        t.setName("toilet", for: t.tracks[0].id)
        t.update(with: [middle], heading: h0)
        #expect(t.visible().first?.name == "toilet")
        t.update(with: [middle], heading: h20)
        #expect(t.visible().first?.name == nil)   // held back until a look checks it
        for _ in 0 ..< 3 { t.update(with: [middle], heading: h20) }
        #expect(t.tracks[0].name == nil && !t.tracks[0].asked)
    }

    @Test func aMissedCheckWhileTheDescriberThinksIsFineIfItStillLooksTheSame() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [toilet]) }
        let id = t.tracks[0].id
        t.markAsked(id, look: toilet)
        t.update(with: [])                               // saliency flickered
        t.update(with: [middle], looks: [look(0.9, 0.9, 0.88)])
        #expect(t.land("toilet", for: id) == .landed)
    }

    @Test func aLookThatStoppedMatchingAtAnyPointKeepsTheAnswerOff() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle], looks: [toilet]) }
        let id = t.tracks[0].id
        t.markAsked(id, look: toilet)
        t.update(with: [middle], looks: [hairbrush])     // the box slid onto the brush
        t.update(with: [middle], looks: [nil])           // then a check with no look
        #expect(t.land("toilet", for: id) == .thingChanged)
    }

    @Test func anAnswerForAThingTurnedAwayFromIsNotUsed() {
        var u = UnknownTracker()
        let h0 = Heading(x: 0, y: 0, z: 0, w: 1), h40 = Heading(x: 0, y: sin(0.35), z: 0, w: cos(0.35))
        for _ in 0 ..< 3 { u.update(with: [middle], looks: [toilet], heading: h0) }
        u.markAsked(u.tracks[0].id, look: toilet, heading: h0)
        #expect(u.land("toilet", for: u.tracks[0].id, heading: h40) == .thingChanged)
    }

    @Test func aBoxTooSmallToAskIsSettledAndTakesNoLookUntilItGrows() {
        var t = UnknownTracker()
        let tiny = CGRect(x: 0.45, y: 0.45, width: 0.03, height: 0.03)
        for _ in 0 ..< 3 { t.update(with: [tiny]) }
        let id = t.tracks[0].id
        t.markTooSmall(id)
        #expect(t.visible().isEmpty)
        #expect(t.wantsLook([tiny]) == [false])
        #expect(TeamAskPlanner().next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) }) == nil)
        // It grows (walked up to it): asked again after a few checks.
        for i in 1 ... 12 {
            let g = 0.03 + 0.02 * Double(i)
            t.update(with: [CGRect(x: 0.5 - g / 2, y: 0.5 - g / 2, width: g, height: g)])
        }
        #expect(t.tracks.first?.asked == false)
    }

    @Test func onlyBoxesOnAnAnswerOrAQuestionWantALook() {
        var t = named("toilet", toilet)
        let far = CGRect(x: 0.0, y: 0.0, width: 0.15, height: 0.15)
        #expect(t.wantsLook([middle, far]) == [true, false])
        for _ in 0 ..< 5 { t.update(with: []) }       // left: its place still wants a look (it may come back)
        #expect(t.wantsLook([middle, far]) == [true, false])
    }

    @Test func aNewViewLetsTheNextQuestionGoAtOnce() {
        var p = TeamAskPlanner()
        let id = UUID()
        p.began(id)
        p.finished(now: 10, seconds: 4, hot: false)   // next allowed at 14
        #expect(p.nextAllowed == 14)
        p.sceneChanged(now: 11)
        #expect(p.nextAllowed == 11)
    }
}
