@testable import RealTime_Ai_Cam
import CoreGraphics
import CoreImage
import CoreVideo
import Foundation
import Testing
import UIKit
import Vision

/// Sideways (Matt 12/18: "Yes fix sideways now"): the 601's boxes and the team's boxes must land in the same place
/// however the phone is held, and the describer must get its crop the right way up. These run the real Metal
/// resizer the 601 uses and the 601's own box arithmetic on a made-up frame with one white square in it.
struct FrameSpaceTests {
    // MARK: - The mapping itself

    @Test func uprightFramesAreLeftAlone() {
        let b = CGRect(x: 0.1, y: 0.2, width: 0.3, height: 0.4)
        #expect(FrameSpace.fromBuffer(b, turned: false) == b)
        #expect(FrameSpace.toBuffer(b, turned: false) == b)
    }

    @Test func aQuarterTurnClockwiseMovesTheTopEdgeToTheRight() {
        let topLeft = CGRect(x: 0, y: 0, width: 0.2, height: 0.1)
        let t = FrameSpace.fromBuffer(topLeft, turned: true)
        #expect(close(t, CGRect(x: 0.9, y: 0, width: 0.1, height: 0.2)))
    }

    @Test func turningThereAndBackIsTheSameBox() {
        let b = CGRect(x: 0.13, y: 0.27, width: 0.31, height: 0.22)
        #expect(close(FrameSpace.toBuffer(FrameSpace.fromBuffer(b, turned: true), turned: true), b))
    }

    /// The four ways to hold the phone. The camera hands over a frame already upright for each (portrait-shaped
    /// for portrait and upside down, landscape-shaped for both landscapes), so none is turned; a phone lying flat
    /// (face up counts as portrait) with a landscape frame is the case that turns.
    @Test func everyWayThePhoneIsHeld() {
        let cases: [(UIDeviceOrientation, Int, Int, Bool)] = [
            (.portrait, 1080, 1920, false),
            (.portraitUpsideDown, 1080, 1920, false),
            (.landscapeLeft, 1920, 1080, false),
            (.landscapeRight, 1920, 1080, false),
            (.faceUp, 1920, 1080, true),
            (.portrait, 1920, 1080, true),           // the two disagree for a moment while turning
            (.landscapeLeft, 1080, 1920, true),
        ]
        for (o, w, h, turned) in cases {
            #expect(FrameSpace.needsQuarterTurn(width: w, height: h, isPortrait: Self.appIsPortrait(o)) == turned, "\(o.rawValue) \(w)x\(h)")
            #expect(TeamGeometry.needsQuarterTurn(width: w, height: h, isPortrait: Self.appIsPortrait(o)) == turned)
        }
    }

    // MARK: - The 601 and the team agree, on real pixels

    /// The 601's path: the Metal resizer (turn + letterbox to 640) and its box arithmetic, for a white square.
    @Test(arguments: [
        (320, 180, false), (320, 180, true),     // landscape frame: upright / turned (phone says portrait)
        (180, 320, true), (180, 320, false),     // portrait frame: upright / turned (phone says landscape)
    ])
    func the601SeesTheSquareWhereTheTeamDoes(width: Int, height: Int, isPortrait: Bool) throws {
        let square = CGRect(x: 0.15, y: 0.25, width: 0.3, height: 0.2)    // top-left area of the frame
        let pb = try #require(Self.frame(width: width, height: height, white: square))
        let resizer = try #require(MetalImageResizer())
        let (out, info) = try #require(resizer.resize(pb, isPortrait: isPortrait))
        let px = try #require(Self.whiteBox(in: out))                       // pixels in the 640x640 letterbox
        let n = FrameSpace.normalized(
            x: (Float(px.minX) - Float(info.padX)) / info.scale, y: (Float(px.minY) - Float(info.padY)) / info.scale,
            w: Float(px.width) / info.scale, h: Float(px.height) / info.scale,
            bufferWidth: width, bufferHeight: height, turned: info.wasRotated)
        let the601 = CGRect(x: CGFloat(n.x), y: CGFloat(n.y), width: CGFloat(n.w), height: CGFloat(n.h))
        let turned = FrameSpace.needsQuarterTurn(width: width, height: height, isPortrait: isPortrait)
        #expect(info.wasRotated == turned)
        let team = FrameSpace.fromBuffer(square, turned: turned)
        #expect(close(the601, team, 0.03), "601 \(the601) team \(team)")
    }

    /// The team's path: Core Image's `.right` (what the team uses for its crop and for Vision) is the same quarter
    /// turn, so the crop the describer gets shows the square where the 601 and the screen have it.
    @Test func theTeamsTurnedPictureMatches() throws {
        let square = CGRect(x: 0.15, y: 0.25, width: 0.3, height: 0.2)
        let pb = try #require(Self.frame(width: 320, height: 180, white: square))
        let img = CIImage(cvPixelBuffer: pb).oriented(.right)
        let moved = img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
        let cg = try #require(CIContext().createCGImage(moved, from: moved.extent))
        #expect(cg.width == 180 && cg.height == 320)
        let px = try #require(Self.whiteBox(in: cg))
        let n = CGRect(x: px.minX / 180, y: px.minY / 320, width: px.width / 180, height: px.height / 320)
        #expect(close(n, FrameSpace.fromBuffer(square, turned: true), 0.02), "\(n)")
    }

    /// Vision with `.right` reports the square in the same turned place (what the team's saliency uses).
    @Test func visionWithTheTurnReportsTheSamePlace() throws {
        let square = CGRect(x: 0.15, y: 0.25, width: 0.3, height: 0.4)
        let pb = try #require(Self.frame(width: 320, height: 180, white: square))
        let request = VNGenerateObjectnessBasedSaliencyImageRequest()
        try VNImageRequestHandler(cvPixelBuffer: pb, orientation: .right, options: [:]).perform([request])
        let box = try #require(request.results?.first?.salientObjects?.first).boundingBox
        let found = TeamGeometry.fromVision(box)
        let want = FrameSpace.fromBuffer(square, turned: true)
        #expect(abs(found.midX - want.midX) < 0.1 && abs(found.midY - want.midY) < 0.1, "found \(found) want \(want)")
    }

    // MARK: - Helpers

    /// CameraViewModel's own rule (its UIDeviceOrientation extension): flat or unknown counts as portrait.
    static func appIsPortrait(_ o: UIDeviceOrientation) -> Bool {
        o == .portrait || o == .portraitUpsideDown || !o.isValidInterfaceOrientation
    }

    private func close(_ a: CGRect, _ b: CGRect, _ tol: CGFloat = 1e-9) -> Bool {
        abs(a.minX - b.minX) <= tol && abs(a.minY - b.minY) <= tol && abs(a.width - b.width) <= tol && abs(a.height - b.height) <= tol
    }

    /// A black BGRA frame (IOSurface-backed, as the camera's are) with one white rectangle.
    static func frame(width: Int, height: Int, white r: CGRect) -> CVPixelBuffer? {
        var pb: CVPixelBuffer?
        let attrs: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [:],
                                    kCVPixelBufferMetalCompatibilityKey as String: true]
        guard CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pb) == kCVReturnSuccess,
              let pb else { return nil }
        CVPixelBufferLockBaseAddress(pb, [])
        defer { CVPixelBufferUnlockBaseAddress(pb, []) }
        let base = CVPixelBufferGetBaseAddress(pb)!.assumingMemoryBound(to: UInt8.self)
        let row = CVPixelBufferGetBytesPerRow(pb)
        let x0 = Int(r.minX * CGFloat(width)), x1 = Int(r.maxX * CGFloat(width))
        let y0 = Int(r.minY * CGFloat(height)), y1 = Int(r.maxY * CGFloat(height))
        for y in 0 ..< height {
            for x in 0 ..< width {
                let on: UInt8 = (x >= x0 && x < x1 && y >= y0 && y < y1) ? 255 : 0
                let p = base + y * row + x * 4
                p[0] = on; p[1] = on; p[2] = on; p[3] = 255
            }
        }
        return pb
    }

    /// Bounding box, in pixels, of the bright pixels of a BGRA buffer.
    static func whiteBox(in pb: CVPixelBuffer) -> CGRect? {
        CVPixelBufferLockBaseAddress(pb, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
        guard let raw = CVPixelBufferGetBaseAddress(pb) else { return nil }
        return box(raw.assumingMemoryBound(to: UInt8.self), CVPixelBufferGetWidth(pb), CVPixelBufferGetHeight(pb),
                   CVPixelBufferGetBytesPerRow(pb))
    }

    static func whiteBox(in cg: CGImage) -> CGRect? {
        let w = cg.width, h = cg.height
        var px = [UInt8](repeating: 0, count: w * h * 4)
        let ok: Bool = px.withUnsafeMutableBytes { buf in
            guard let c = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
            else { return false }
            c.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard ok else { return nil }
        return px.withUnsafeBufferPointer { box($0.baseAddress!, w, h, w * 4) }
    }

    private static func box(_ p: UnsafePointer<UInt8>, _ w: Int, _ h: Int, _ row: Int) -> CGRect? {
        var minX = Int.max, minY = Int.max, maxX = -1, maxY = -1
        for y in 0 ..< h {
            for x in 0 ..< w where p[y * row + x * 4 + 1] > 128 {
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
            }
        }
        guard maxX >= 0 else { return nil }
        return CGRect(x: minX, y: minY, width: maxX - minX + 1, height: maxY - minY + 1)
    }
}
