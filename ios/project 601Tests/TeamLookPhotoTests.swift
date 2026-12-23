@testable import RealTime_Ai_Cam
import CoreGraphics
import CoreImage
import CoreVideo
import Foundation
import ImageIO
import Testing

/// The name check on real photo crops (review 12/23): Apple's feature print must tell look-alike colours apart and
/// still match the same thing moved or a stop darker, and the camera path must crop the right part of the frame.
///
/// Photos (Wikimedia Commons, 480 px):
/// - TeamLook-toilet.jpg: "Flush toilet bowl 1.jpg", Sarang, public domain.
/// - TeamLook-hairbrush.jpg: "Hair brush.jpg", Philippe Alès, CC BY-SA 4.0.
/// - TeamLook-bedroom.jpg: "Bed linen presentation in bedroom.jpg", Anush Markosyan, CC BY 4.0.
/// - TeamLook-nightstand.jpg: "Bedside Table Lamp.jpg", PatongHarbor, CC BY-SA 4.0.
/// - TeamLook-wicker-lamp.jpg: "Electric table lamp.jpg", Kryesmin, CC0.
struct TeamLookPhotoTests {
    private final class Marker {}
    private let context = CIContext()

    private func photo(_ name: String) throws -> CIImage {
        let url = try #require(Bundle(for: Marker.self).url(forResource: name, withExtension: "jpg"))
        return try #require(CIImage(contentsOf: url))
    }

    /// `rect` top-left normalised, moved by `shift`, `ev` stops brighter or darker.
    private func look(_ name: String, _ rect: CGRect, shift: CGPoint = .zero, ev: Double = 0) throws -> Look {
        var image = try photo(name)
        if ev != 0 { image = image.applyingFilter("CIExposureAdjust", parameters: [kCIInputEVKey: ev]) }
        let r = rect.offsetBy(dx: shift.x, dy: shift.y)
        let crop = try #require(SpotterTeam.crop(image, rect: r, context: context, minSide: 24))
        return try #require(Look.of(crop))
    }

    static let toilet = CGRect(x: 0.15, y: 0.1, width: 0.8, height: 0.85)
    static let nightstand = CGRect(x: 0.0, y: 0.6, width: 1.0, height: 0.25)   // white, on a pale wall
    static let brush = CGRect(x: 0.35, y: 0.0, width: 0.33, height: 0.45)
    static let bed = CGRect(x: 0.58, y: 0.5, width: 0.38, height: 0.38)         // beige
    static let pillows = CGRect(x: 0.7, y: 0.12, width: 0.22, height: 0.3)      // beige, same room
    static let wicker = CGRect(x: 0.2, y: 0.12, width: 0.62, height: 0.7)       // beige lamp

    @Test func lookAlikeColoursAreDifferentThings() throws {
        let toilet = try look("TeamLook-toilet", Self.toilet)
        #expect(!toilet.matches(try look("TeamLook-nightstand", Self.nightstand)))   // white vs white
        #expect(!toilet.matches(try look("TeamLook-hairbrush", Self.brush)))
        let bed = try look("TeamLook-bedroom", Self.bed)
        #expect(!bed.matches(try look("TeamLook-bedroom", Self.pillows)))           // beige vs beige, same room
        #expect(!bed.matches(try look("TeamLook-wicker-lamp", Self.wicker)))        // beige bed vs beige lamp
    }

    @Test func theSameThingMovedOrReExposedStillMatches() throws {
        let toilet = try look("TeamLook-toilet", Self.toilet)
        #expect(toilet.matches(try look("TeamLook-toilet", Self.toilet, shift: CGPoint(x: -0.06, y: 0.03))))
        #expect(toilet.matches(try look("TeamLook-toilet", Self.toilet, ev: -0.8)))
        #expect(toilet.matches(try look("TeamLook-toilet", Self.toilet, ev: 0.6)))
        let bed = try look("TeamLook-bedroom", Self.bed)
        #expect(bed.matches(try look("TeamLook-bedroom", Self.bed, shift: CGPoint(x: 0.03, y: 0.04))))
        #expect(bed.matches(try look("TeamLook-bedroom", Self.bed, ev: -0.7)))
        let lamp = try look("TeamLook-wicker-lamp", Self.wicker)
        #expect(lamp.matches(try look("TeamLook-wicker-lamp", Self.wicker, shift: CGPoint(x: 0.05, y: -0.05))))
    }

    @Test func panningFromTheToiletToTheHairbrushOnRealCropsAsksAgain() throws {
        var t = UnknownTracker()
        t.stableHits = 2
        let box = CGRect(x: 0.3, y: 0.3, width: 0.4, height: 0.4)
        let toilet = try look("TeamLook-toilet", Self.toilet)
        for _ in 0 ..< 2 { t.update(with: [box], looks: [toilet]) }
        let id = t.tracks[0].id
        t.markAsked(id, look: toilet)
        #expect(t.land("toilet", for: id) == .landed)
        t.update(with: [box], looks: [try look("TeamLook-toilet", Self.toilet, ev: -0.5)])   // same, darker
        #expect(t.track(id)?.name == "toilet")
        t.update(with: [box], looks: [try look("TeamLook-hairbrush", Self.brush)])
        #expect(t.track(id)?.name == nil && t.track(id)?.asked == false)
    }

    @Test func theSavedLookIsTheBareBoxNotTheDescribersCropWithItsMargin() throws {
        // The describer's crop has a 15% margin (TeamGeometry.cropRect); later checks look at the bare box. The saved
        // look must be the bare box, or a busy background could push the two apart and every answer be thrown away.
        let bare = try look("TeamLook-bedroom", Self.bed)
        let margin = try look("TeamLook-bedroom", TeamGeometry.cropRect(Self.bed))
        let nextCheck = try look("TeamLook-bedroom", Self.bed, shift: CGPoint(x: 0.01, y: 0.01))
        #expect(Look.distance(bare, nextCheck) <= Look.distance(margin, nextCheck))
        #expect(bare.matches(nextCheck))
    }

    @Test func anAnswerLandsForAThingThatHoldsStill() throws {
        var t = UnknownTracker()
        t.stableHits = 2
        let box = CGRect(x: 0.3, y: 0.3, width: 0.4, height: 0.4)
        let seen = [try look("TeamLook-bedroom", Self.bed), try look("TeamLook-bedroom", Self.bed, shift: CGPoint(x: 0.01, y: 0)),
                    try look("TeamLook-bedroom", Self.bed, ev: -0.2), try look("TeamLook-bedroom", Self.bed, shift: CGPoint(x: 0, y: 0.01))]
        t.update(with: [box], looks: [seen[0]]); t.update(with: [box], looks: [seen[1]])
        let id = t.tracks[0].id
        t.markAsked(id, look: seen[1])      // the bare box, as SpotterTeam takes it
        t.update(with: [box], looks: [seen[2]])
        t.update(with: [box], looks: [seen[3]])
        #expect(t.land("bed", for: id) == .landed)
        t.update(with: [box], looks: [seen[0]])
        #expect(t.track(id)?.name == "bed")
    }

    // MARK: - The camera path

    /// A BGRA, IOSurface-backed frame holding `image`, like the camera hands over.
    private func frame(_ image: CIImage) throws -> CVPixelBuffer {
        let w = Int(image.extent.width), h = Int(image.extent.height)
        var pb: CVPixelBuffer?
        let attrs: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [:]]
        CVPixelBufferCreate(kCFAllocatorDefault, w, h, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pb)
        let buffer = try #require(pb)
        context.render(image.transformed(by: CGAffineTransform(translationX: -image.extent.minX, y: -image.extent.minY)),
                       to: buffer)
        return buffer
    }

    @Test func theCameraPathCropsTheBoxThatWasMeantUpright() throws {
        let upright = try photo("TeamLook-toilet")
        let direct = try look("TeamLook-toilet", Self.toilet)
        let pb = try frame(upright)
        let viaCamera = try #require(SpotterTeam.crop(SpotterTeam.oriented(pb, .up), rect: Self.toilet, context: context, minSide: 24))
        let cameraLook = try #require(Look.of(viaCamera))
        #expect(Look.distance(direct, cameraLook) < 0.1)
        // The top band and the bottom band are different things: the crop is not upside down.
        let top = CGRect(x: 0, y: 0, width: 1, height: 0.3), bottom = CGRect(x: 0, y: 0.7, width: 1, height: 0.3)
        let topCrop = try #require(SpotterTeam.crop(SpotterTeam.oriented(pb, .up), rect: top, context: context, minSide: 24))
        let camTop = try #require(Look.of(topCrop))
        let photoTop = try look("TeamLook-toilet", top), photoBottom = try look("TeamLook-toilet", bottom)
        #expect(Look.distance(camTop, photoTop) < Look.distance(camTop, photoBottom))
    }

    @Test func theCameraPathCropsTheBoxThatWasMeantTurned() throws {
        // A frame the 601 turns a quarter clockwise (`.right`) holds the scene turned a quarter the other way.
        let upright = try photo("TeamLook-toilet")
        let pb = try frame(upright.oriented(.left))
        let turned = SpotterTeam.oriented(pb, .right)
        #expect(turned.extent.width == upright.extent.width && turned.extent.height == upright.extent.height)
        let viaCamera = try #require(SpotterTeam.crop(turned, rect: Self.toilet, context: context, minSide: 24))
        let cameraLook = try #require(Look.of(viaCamera))
        #expect(Look.distance(try look("TeamLook-toilet", Self.toilet), cameraLook) < 0.1)
    }

    @Test func aFeaturePrintCostsAFewMilliseconds() throws {
        let image = try photo("TeamLook-bedroom")
        let crop = try #require(SpotterTeam.crop(image, rect: Self.bed, context: context, minSide: 24))
        _ = Look.of(crop)   // warm up
        var times: [Double] = []
        for _ in 0 ..< 10 {
            let t = Date()
            _ = Look.of(crop)
            times.append(Date().timeIntervalSince(t) * 1000)
        }
        let median = times.sorted()[times.count / 2]
        print("TEAM_LOOK_MS median \(median)")
        #expect(median < 50)
    }
}
