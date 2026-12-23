@testable import RealTime_Ai_Cam
import CoreGraphics
import Foundation
import Testing

/// The team (Matt 12/18): the 601 spotter names what it knows, the describer names what it doesn't, and the
/// named pictures are kept only when the person turned saving on.
struct TeamGeometryTests {
    @Test func iouOfSameBoxIsOneAndOfApartBoxesIsZero() {
        let a = CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2)
        #expect(abs(TeamGeometry.iou(a, a) - 1) < 1e-9)
        #expect(TeamGeometry.iou(a, CGRect(x: 0.6, y: 0.6, width: 0.2, height: 0.2)) == 0)
    }

    @Test func aSalientBoxOnA601BoxIsKnown() {
        let chair = CGRect(x: 0.2, y: 0.3, width: 0.3, height: 0.4)
        let salient = CGRect(x: 0.22, y: 0.32, width: 0.3, height: 0.38)
        #expect(TeamGeometry.isKnown(salient, spotter: [chair]))
        #expect(TeamGeometry.unknownCandidates(salient: [salient], spotter: [chair]).isEmpty)
    }

    @Test func aSalientBoxMostlyInsideASimilarSized601BoxIsKnown() {
        let chair = CGRect(x: 0.2, y: 0.2, width: 0.4, height: 0.4)
        let seat = CGRect(x: 0.25, y: 0.35, width: 0.3, height: 0.15)   // IoU low, covered, chair only ~3.6x bigger
        #expect(TeamGeometry.iou(seat, chair) < 0.3)
        #expect(TeamGeometry.isKnown(seat, spotter: [chair]))
    }

    @Test func aTableDoesNotHideWhatIsOnIt() {
        let table = CGRect(x: 0, y: 0.4, width: 1, height: 0.5)
        let onTable = CGRect(x: 0.4, y: 0.5, width: 0.1, height: 0.1)   // fully covered, but the table is 50x bigger
        #expect(!TeamGeometry.isKnown(onTable, spotter: [table]))
        #expect(TeamGeometry.unknownCandidates(salient: [onTable], spotter: [table]) == [onTable])
    }

    @Test func aPersonDoesNotHideWhatIsInTheirHand() {
        let person = CGRect(x: 0.2, y: 0.05, width: 0.6, height: 0.9)
        let inHand = CGRect(x: 0.55, y: 0.5, width: 0.12, height: 0.12)
        #expect(!TeamGeometry.isKnown(inHand, spotter: [person]))
    }

    @Test func aSmall601BoxInsideABigUnknownDoesNotNameTheBigOne() {
        let appliance = CGRect(x: 0.3, y: 0.3, width: 0.4, height: 0.4)
        let cup = CGRect(x: 0.45, y: 0.45, width: 0.06, height: 0.06)
        #expect(!TeamGeometry.isKnown(appliance, spotter: [cup]))
        #expect(TeamGeometry.unknownCandidates(salient: [appliance], spotter: [cup]) == [appliance])
    }

    @Test func aBoxWithNoSpotterBoxNearIsUnknown() {
        let blender = CGRect(x: 0.6, y: 0.2, width: 0.2, height: 0.3)
        let chair = CGRect(x: 0.0, y: 0.5, width: 0.3, height: 0.4)
        #expect(TeamGeometry.unknownCandidates(salient: [blender], spotter: [chair]) == [blender])
    }

    @Test func tinyAndWholeSceneBoxesAreNotAsked() {
        let tiny = CGRect(x: 0.5, y: 0.5, width: 0.05, height: 0.05)       // 0.25% of the frame
        let wall = CGRect(x: 0.0, y: 0.0, width: 0.95, height: 0.9)        // the room itself
        #expect(TeamGeometry.unknownCandidates(salient: [tiny, wall], spotter: []).isEmpty)
    }

    @Test func biggerAndMoreCentralAsksFirst() {
        let centre = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        let corner = CGRect(x: 0.0, y: 0.0, width: 0.2, height: 0.2)
        let bigCentre = CGRect(x: 0.3, y: 0.3, width: 0.4, height: 0.4)
        #expect(TeamGeometry.priority(centre) > TeamGeometry.priority(corner))
        #expect(TeamGeometry.priority(bigCentre) > TeamGeometry.priority(centre))
    }

    @Test func cropKeepsAMarginAndStaysInTheFrame() {
        let r = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        let c = TeamGeometry.cropRect(r)
        #expect(c.contains(r) && c.width > r.width)
        let edge = TeamGeometry.cropRect(CGRect(x: 0, y: 0.9, width: 0.2, height: 0.1))
        #expect(edge.minX >= 0 && edge.maxY <= 1.0000001)
    }

    @Test func quarterTurnMatchesThe601Resizer() {
        #expect(TeamGeometry.needsQuarterTurn(width: 1920, height: 1080, isPortrait: true))
        #expect(!TeamGeometry.needsQuarterTurn(width: 1080, height: 1920, isPortrait: true))
        #expect(TeamGeometry.needsQuarterTurn(width: 1080, height: 1920, isPortrait: false))
        #expect(!TeamGeometry.needsQuarterTurn(width: 1920, height: 1080, isPortrait: false))
    }

    @Test func visionBoxesFlipToTopLeft() {
        let v = CGRect(x: 0.1, y: 0.7, width: 0.2, height: 0.2)   // near the top in Vision's bottom-left space
        let r = TeamGeometry.fromVision(v)
        #expect(abs(r.minY - 0.1) < 1e-9 && r.minX == 0.1 && r.width == 0.2)
    }
}

struct UnknownTrackerTests {
    private let box = CGRect(x: 0.4, y: 0.3, width: 0.2, height: 0.25)

    @Test func keepsOneIDWhileTheThingStays() {
        var t = UnknownTracker()
        t.update(with: [box])
        let id = t.tracks[0].id
        t.update(with: [box.offsetBy(dx: 0.01, dy: 0)])
        t.update(with: [box.offsetBy(dx: 0.02, dy: 0.01)])
        #expect(t.tracks.count == 1 && t.tracks[0].id == id && t.tracks[0].hits == 3)
    }

    @Test func aFlickerIsNotStable() {
        var t = UnknownTracker()
        t.update(with: [box])
        t.update(with: [box])
        #expect(!t.isStable(t.tracks[0]))
        t.update(with: [box])
        #expect(t.isStable(t.tracks[0]))
    }

    @Test func goneAfterEnoughMisses() {
        var t = UnknownTracker()
        t.update(with: [box])
        for _ in 0 ..< t.maxMisses { t.update(with: []) }
        #expect(t.tracks.count == 1)
        t.update(with: [])
        #expect(t.tracks.isEmpty)
    }

    @Test func aSecondThingGetsItsOwnID() {
        var t = UnknownTracker()
        t.update(with: [box, CGRect(x: 0.0, y: 0.6, width: 0.2, height: 0.2)])
        #expect(t.tracks.count == 2 && t.tracks[0].id != t.tracks[1].id)
    }

    @Test func theAnswerStaysOnItsTrack() {
        var t = UnknownTracker()
        t.update(with: [box])
        let id = t.tracks[0].id
        let landed = t.setName("blender", for: id)
        #expect(landed)
        t.update(with: [box])
        #expect(t.track(id)?.name == "blender" && t.track(id)?.asked == true)
        let stray = t.setName("toaster", for: UUID())   // a track that's gone takes no answer
        #expect(!stray)
    }

    @Test func oneMissedCheckDoesNotHideAConfirmedThing() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [box]) }
        let id = t.tracks[0].id
        t.setName("kettle", for: id)
        t.update(with: [])                       // one saliency miss
        #expect(t.visible().map(\.id) == [id])
        t.update(with: [box])
        #expect(t.visible().first?.name == "kettle")
    }

    @Test func anUnsureThingIsNotLeftAsAQuestionMark() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [box]) }
        let id = t.tracks[0].id
        t.markAsked(id)
        #expect(t.visible().count == 1)          // waiting for the answer: "?" shows
        t.setName(nil, for: id)                  // the describer was unsure
        #expect(t.visible().isEmpty)
        #expect(t.tracks.count == 1)             // still tracked, so it is never asked again
    }

    /// A look of one flat colour (0...1 per channel).
    private func look(_ r: Float, _ g: Float, _ b: Float) -> Look {
        Look(values: (0 ..< Look.grid * Look.grid).flatMap { _ in [r, g, b] })
    }
    private var cabinet: Look { look(0.55, 0.40, 0.25) }

    @Test func aThingThatFlickersBackKeepsItsAnswerAndIsNotAskedAgain() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [box], looks: [cabinet]) }
        t.markAsked(t.tracks[0].id)
        t.setName("cabinet", for: t.tracks[0].id)
        for _ in 0 ..< 5 { t.update(with: []) }                 // gone long enough to be dropped
        #expect(t.tracks.isEmpty)
        let jittered = CGRect(x: 0.42, y: 0.31, width: 0.15, height: 0.22)
        let sameLook = look(0.57, 0.41, 0.27)                    // a little lighting change
        for _ in 0 ..< 3 { t.update(with: [jittered], looks: [sameLook]) }   // back, smaller box, new ID
        let back = try! #require(t.tracks.first)
        #expect(back.name == "cabinet" && back.asked && back.answered)
        let p = TeamAskPlanner()
        #expect(p.next(now: 100, tracks: t.tracks, isStable: { t.isStable($0) }) == nil)
    }

    @Test func anUnsureAnswerIsRememberedToo() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [box], looks: [cabinet]) }
        t.markAsked(t.tracks[0].id)
        t.setName(nil, for: t.tracks[0].id)
        for _ in 0 ..< 5 { t.update(with: []) }
        for _ in 0 ..< 3 { t.update(with: [box], looks: [cabinet]) }
        #expect(t.tracks.first?.answered == true && t.visible().isEmpty)
    }

    @Test func anAnswerIsForgottenAfterAboutFiveSeconds() {
        var t = UnknownTracker()
        #expect(t.rememberSeconds == 5)
        for i in 0 ..< 3 { t.update(with: [box], looks: [cabinet], now: Double(i) * 0.3) }
        t.markAsked(t.tracks[0].id)
        t.setName("cabinet", for: t.tracks[0].id)
        for i in 0 ..< 4 { t.update(with: [], now: 1 + Double(i) * 0.3) }   // dropped at about 1.9 s
        #expect(t.tracks.isEmpty && t.recent.count == 1)
        t.update(with: [], now: 7.5)
        t.update(with: [box], looks: [cabinet], now: 7.8)
        #expect(t.tracks.first?.asked == false)
    }

    @Test func somethingElseElsewhereIsStillAsked() {
        var t = UnknownTracker()
        for _ in 0 ..< 3 { t.update(with: [box]) }
        t.setName("cabinet", for: t.tracks[0].id)
        t.update(with: [box, CGRect(x: 0.0, y: 0.7, width: 0.2, height: 0.2)])
        #expect(t.tracks.last?.asked == false)
    }

    @Test func dropWhenThe601CanNameIt() {
        var t = UnknownTracker()
        t.update(with: [box])
        t.drop { TeamGeometry.isKnown($0, spotter: [self.box]) }
        #expect(t.tracks.isEmpty)
    }
}

struct TeamAskPlannerTests {
    private func stableTrack(_ r: CGRect) -> UnknownTracker.Track {
        UnknownTracker.Track(id: UUID(), rect: r, hits: 5, misses: 0)
    }

    private let always: (UnknownTracker.Track) -> Bool = { _ in true }

    @Test func asksTheBiggestMostCentralStableThing() {
        let p = TeamAskPlanner()
        let small = stableTrack(CGRect(x: 0.0, y: 0.0, width: 0.1, height: 0.1))
        let big = stableTrack(CGRect(x: 0.35, y: 0.35, width: 0.3, height: 0.3))
        #expect(p.next(now: 0, tracks: [small, big], isStable: always)?.id == big.id)
    }

    @Test func neverAsksAnUnstableThing() {
        let p = TeamAskPlanner()
        var t = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        t.hits = 1
        let tracker = UnknownTracker()
        #expect(p.next(now: 0, tracks: [t], isStable: { tracker.isStable($0) }) == nil)
    }

    @Test func oneQuestionAtATime() {
        var p = TeamAskPlanner()
        let a = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        let b = stableTrack(CGRect(x: 0.0, y: 0.0, width: 0.2, height: 0.2))
        p.began(a.id)
        #expect(p.next(now: 100, tracks: [b], isStable: always) == nil)
    }

    @Test func waitsAsLongAsTheLastAnswerTookAtLeastTheMinimum() {
        var p = TeamAskPlanner()
        let a = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        p.began(UUID())
        p.finished(now: 10, seconds: 0.4, hot: false)            // fast phone: still waits minGap
        #expect(p.next(now: 10 + p.minGap - 0.01, tracks: [a], isStable: always) == nil)
        #expect(p.next(now: 10 + p.minGap, tracks: [a], isStable: always) != nil)

        p.began(UUID())
        p.finished(now: 20, seconds: 4, hot: false)              // slow phone (iPhone 12 class): asks less often
        #expect(p.next(now: 23.9, tracks: [a], isStable: always) == nil)
        #expect(p.next(now: 24, tracks: [a], isStable: always) != nil)
    }

    @Test func aResetWhileAskingNeverLetsTwoQuestionsOverlap() {
        var p = TeamAskPlanner()
        let a = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        let b = stableTrack(CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2))
        p.began(a.id)
        p.reset()                                                     // camera paused and resumed mid-question
        #expect(p.next(now: 100, tracks: [b], isStable: always) == nil)
        p.finishedStale()                                             // the old answer lands and is ignored
        #expect(p.next(now: 100, tracks: [b], isStable: always)?.id == b.id)
    }

    @Test func aFailedDescriberIsTriedAgainLaterNotWrittenOff() {
        var p = TeamAskPlanner()
        let a = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        p.began(UUID())
        p.failed(now: 0)
        #expect(p.next(now: 29, tracks: [a], isStable: always) == nil)
        #expect(p.next(now: 30, tracks: [a], isStable: always) != nil)
        p.began(UUID())
        p.failed(now: 30)                                             // second failure in a row: 60 s
        #expect(p.next(now: 89, tracks: [a], isStable: always) == nil)
        #expect(p.next(now: 90, tracks: [a], isStable: always) != nil)
        for i in 0 ..< 10 { p.began(UUID()); p.failed(now: Double(i)) }
        #expect(p.nextAllowed - 9 == p.maxBackoff)                    // capped
        p.reset()                                                     // leaving and coming back: right away
        #expect(p.next(now: 0, tracks: [a], isStable: always) != nil)
        p.began(UUID()); p.finished(now: 0, seconds: 1, hot: false)
        #expect(p.failures == 0)
    }

    @Test func gapIsCappedAndDoubledWhenHot() {
        let p = TeamAskPlanner()
        #expect(p.gap(afterAnswerTaking: 30, hot: false) == p.maxGap)
        #expect(p.gap(afterAnswerTaking: 2, hot: true) == 4)
    }

    @Test func neverAsksTwiceAboutTheSameThing() {
        let p = TeamAskPlanner()
        var asked = stableTrack(CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2))
        asked.asked = true
        var named = stableTrack(CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2))
        named.name = "kettle"
        #expect(p.next(now: 100, tracks: [asked, named], isStable: always) == nil)
    }

    @Test func cachedAnswerSurvivesTheNextChecks() {
        var tracker = UnknownTracker()
        var p = TeamAskPlanner()
        let r = CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2)
        for _ in 0 ..< 3 { tracker.update(with: [r]) }
        let first = p.next(now: 0, tracks: tracker.tracks, isStable: { tracker.isStable($0) })
        #expect(first != nil)
        p.began(first!.id); tracker.markAsked(first!.id)
        tracker.setName("air fryer", for: first!.id)
        p.finished(now: 1, seconds: 1, hot: false)
        for _ in 0 ..< 5 { tracker.update(with: [r]) }
        #expect(p.next(now: 100, tracks: tracker.tracks, isStable: { tracker.isStable($0) }) == nil)
        #expect(tracker.tracks.first?.name == "air fryer")
    }
}

struct DescriberAnswerTests {
    @Test func plainNamesComeThrough() {
        #expect(DescriberAnswer.name(from: "Blender") == "blender")
        #expect(DescriberAnswer.name(from: "A blender.") == "blender")
        #expect(DescriberAnswer.name(from: "It is an air fryer.") == "air fryer")
        #expect(DescriberAnswer.name(from: "**Coffee grinder**") == "coffee grinder")
        #expect(DescriberAnswer.name(from: "Answer: the stand mixer") == "stand mixer")
        #expect(DescriberAnswer.name(from: "<think></think>Kettle") == "kettle")
        #expect(DescriberAnswer.name(from: "Answer: \"It's a blender.\"") == "blender")
        #expect(DescriberAnswer.name(from: "\"A toaster\"") == "toaster")
        #expect(DescriberAnswer.name(from: "Answer: It is a rice cooker") == "rice cooker")
        #expect(DescriberAnswer.name(from: "“Stand mixer”") == "stand mixer")
        // Garbled or vague names stay silent (12/18 photo replay).
        #expect(DescriberAnswer.name(from: "l阔窗") == nil)
        #expect(DescriberAnswer.name(from: "White object") == nil)
        #expect(DescriberAnswer.name(from: "Metal cylinder") == nil)
        #expect(DescriberAnswer.name(from: "Small black thing") == nil)
        // Real things with a color or material still get said.
        #expect(DescriberAnswer.name(from: "Black chair") == "black chair")
        #expect(DescriberAnswer.name(from: "Glass jar") == "glass jar")
        #expect(DescriberAnswer.name(from: "Artwork") == "artwork")
        #expect(DescriberAnswer.name(from: "Watch") == "watch")
        #expect(DescriberAnswer.name(from: "Moka pot") == "moka pot")
        #expect(DescriberAnswer.name(from: "Wooden block") == "wooden block")
        #expect(DescriberAnswer.name(from: "Rubik's cube") == "rubik's cube")
        // Review round 1: real one-word things stay said, more vague endings go quiet, accents are fine.
        for word in ["Glass", "Paper", "Stone", "Cloth", "Gold", "Rubber", "Silver", "Black light"] {
            #expect(DescriberAnswer.name(from: word) == word.lowercased())
        }
        for vague in ["Rectangular object", "Cylindrical object", "Colorful object", "Blurry object",
                      "Multicolored thing", "Black and white", "White"] {
            #expect(DescriberAnswer.name(from: vague) == nil)
        }
        #expect(DescriberAnswer.name(from: "Café table") == "café table")
        #expect(DescriberAnswer.name(from: "Jalapeño") == "jalapeño")
        #expect(DescriberAnswer.name(from: "Ice cube") == "ice cube")
        #expect(DescriberAnswer.name(from: "Chess piece") == "chess piece")
        #expect(DescriberAnswer.name(from: "T-shirt") == "t-shirt")
        #expect(DescriberAnswer.name(from: "3D printer") == "3d printer")
    }

    @Test func unsureMeansSilence() {
        for s in ["unsure", "Unsure.", "I'm not sure.", "I can't tell what this is.", "Unknown object", "", "  ",
                  "Sorry, the image is too blurry"] {
            #expect(DescriberAnswer.name(from: s) == nil, "\(s)")
        }
    }

    @Test func emptyOrRoomWordsMeanSilence() {
        for s in ["object", "Something", "a wall", "The floor", "background", "Shadow"] {
            #expect(DescriberAnswer.name(from: s) == nil, "\(s)")
        }
    }

    @Test func longSentencesAreNotNames() {
        #expect(DescriberAnswer.name(from: "This appears to be a kitchen appliance on a counter") == nil)
        #expect(DescriberAnswer.name(from: "Toaster, next to a mug") == "toaster")   // first item only
    }
}

struct TeachingExamplesTests {
    private func freshStore() -> (TeachingExamples, URL, UserDefaults) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("team-test-\(UUID().uuidString)")
        let suite = "team-test-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        return (TeachingExamples(folder: dir, defaults: defaults), dir, defaults)
    }

    private let jpeg = Data([0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0xFF, 0xD9])

    @Test func savingIsOffByDefault() {
        let (store, _, _) = freshStore()
        #expect(store.isEnabled == false)
        #expect(UserDefaults(suiteName: "never-set-\(UUID().uuidString)")!.bool(forKey: TeachingExamples.enabledKey) == false)
    }

    @Test func nothingIsSavedWhileOff() {
        let (store, dir, _) = freshStore()
        #expect(store.save(jpeg: jpeg, name: "blender", box: .init(x: 0, y: 0, width: 0.2, height: 0.2), level: "balanced") == nil)
        #expect(!FileManager.default.fileExists(atPath: dir.path))
        #expect(store.count == 0)
        #expect(store.exportZip() == nil)
    }

    @Test func savesPictureAndNameWhenOn() throws {
        let (store, dir, _) = freshStore()
        store.isEnabled = true
        let file = try #require(store.save(jpeg: jpeg, name: "Air fryer", box: .init(x: 0.1, y: 0.2, width: 0.3, height: 0.4),
                                           level: "balanced", date: Date(timeIntervalSince1970: 1_800_000_000)))
        #expect(FileManager.default.fileExists(atPath: file.path))
        #expect(file.lastPathComponent.hasSuffix("air-fryer.jpg"))
        let labels = try String(contentsOf: store.labelsFile, encoding: .utf8)
        #expect(labels.contains("\"name\":\"Air fryer\"") && labels.contains(file.lastPathComponent))
        #expect(store.count == 1)
        let backup = try dir.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup
        #expect(backup == true)
        store.deleteAll()
        #expect(store.count == 0)
    }

    @Test func turningItOffStopsSaving() {
        let (store, _, _) = freshStore()
        store.isEnabled = true
        _ = store.save(jpeg: jpeg, name: "kettle", box: .zero, level: "balanced")
        store.isEnabled = false
        #expect(store.save(jpeg: jpeg, name: "toaster", box: .zero, level: "balanced") == nil)
        #expect(store.count == 1)
    }

    @Test func exportMakesAZip() throws {
        let (store, _, _) = freshStore()
        store.isEnabled = true
        _ = store.save(jpeg: jpeg, name: "kettle", box: .zero, level: "balanced")
        let zip = try #require(store.exportZip())
        let head = try Data(contentsOf: zip).prefix(2)
        #expect(head == Data([0x50, 0x4B]))   // "PK"
        store.deleteAll()                     // the shared zip goes with the pictures
        #expect(!FileManager.default.fileExists(atPath: zip.path))
    }

    @Test func closingTheShareSheetRemovesTheZip() throws {
        let (store, _, _) = freshStore()
        store.isEnabled = true
        _ = store.save(jpeg: jpeg, name: "kettle", box: .zero, level: "balanced")
        let zip = try #require(store.exportZip())
        store.removeExport()
        #expect(!FileManager.default.fileExists(atPath: zip.path))
        #expect(store.count == 1)
    }
}
