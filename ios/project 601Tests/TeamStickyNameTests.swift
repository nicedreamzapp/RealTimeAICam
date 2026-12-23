@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// Matt 12/22: "pointing it toward a hairbrush and different things, and it's still saying it's a toilet", "it saw a
/// pink Barbie shampoo thing and it wanted to call other objects that same thing". A name stays only with the thing
/// it was given to.
struct TeamStickyNameTests {
    private let middle = CGRect(x: 0.35, y: 0.35, width: 0.3, height: 0.3)

    private func look(_ r: Float, _ g: Float, _ b: Float) -> Look {
        Look(values: (0 ..< Look.grid * Look.grid).flatMap { _ in [r, g, b] })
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
        t.update(with: [middle], looks: [nil])     // nothing to check it against: asked again
        #expect(t.tracks.first?.name == nil && t.tracks.first?.asked == false)
    }

    @Test func withNoLookABigMoveLosesTheName() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [middle]) }
        t.setName("toilet", for: t.tracks[0].id)
        t.update(with: [middle.offsetBy(dx: 0.02, dy: 0)])
        #expect(t.tracks[0].name == "toilet")      // small move: same thing
        // The smoothed box creeps far from where it was named.
        for i in 1 ... 12 { t.update(with: [middle.offsetBy(dx: 0.02 * Double(i) + 0.02, dy: 0)]) }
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
        #expect(Look.distance(Look(values: []), toilet) == 1)
    }

    @Test func aThumbReadsEachBoxsOwnColours() {
        // 8 x 8: left half red, right half blue, top row first.
        let w = 8, h = 8
        var px = [UInt8](repeating: 0, count: w * h * 4)
        for y in 0 ..< h { for x in 0 ..< w {
            let i = (y * w + x) * 4
            if x < 4 { px[i] = 255 } else { px[i + 2] = 255 }
            px[i + 3] = 255
        } }
        let thumb = Thumb(width: w, height: h, rgba: px)
        let left = try! #require(thumb.look(CGRect(x: 0, y: 0, width: 0.5, height: 1)))
        let right = try! #require(thumb.look(CGRect(x: 0.5, y: 0, width: 0.5, height: 1)))
        #expect(left.values[0] == 1 && left.values[2] == 0)
        #expect(right.values[0] == 0 && right.values[2] == 1)
        #expect(!left.matches(right))
        #expect(thumb.look(CGRect(x: 0, y: 0, width: 0.1, height: 0.1)) == nil)   // under a pixel a cell
        #expect(thumb.sceneLook?.values.count == 8 * 8 * 3)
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
