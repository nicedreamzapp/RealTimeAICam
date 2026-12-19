import CoreImage
import CoreVideo
import Foundation
import ImageIO
import UIKit
import Vision

/// The team in Object Detection (Matt 12/18): the 601 spotter keeps running every frame exactly as before; this
/// runs beside it, a few times a second, and never on the spotter's thread.
///
/// 1. Apple's built-in objectness saliency (part of iOS, nothing downloaded) finds "things" in the frame.
/// 2. A thing no 601 box covers, seen on a few checks in a row, becomes an unknown with its own ID.
/// 3. The describer (the vision model the person already has, see ModelLevel) is shown a crop of the biggest,
///    most central unknown and asked for its name. One question at a time, never twice for the same thing.
/// 4. The name rides on that box from then on and is announced like a 601 object (SpeechManager: position and
///    LiDAR distance, each name once per cooldown). "Unsure" means silence.
/// 5. With "Save new objects to teach the camera" on (off by default), the crop and its name are kept on the
///    phone (TeachingExamples).
///
/// No vision model or a language other than English for object names: the team stays out of the way and Object
/// Detection is exactly the spotter it was. A model that fails is tried again after a pause.
final class SpotterTeam: @unchecked Sendable {
    /// Whether the team may run at all on this phone right now.
    static var isAvailable: Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-teamOff") { return false }
        #endif
        // The describer answers in English; a name in an English word inside a Spanish line would be read in
        // the wrong voice (review rule: Your language), so the team waits for English object names.
        guard SpeechManager.objectLineLanguage == YourLanguageRules.english else { return false }
        return OnDeviceVisionNarrator.isBundled
    }

    /// Saliency checks per second.
    let checksPerSecond: Double
    /// Called on the main thread with the team's boxes to draw and announce (unknowns and named ones).
    var onUpdate: (([YOLODetection]) -> Void)?

    private let queue = DispatchQueue(label: "rtcam.team", qos: .utility)
    private let lock = NSLock()
    private var running = true
    private var busy = false
    private var lastCheck: TimeInterval = 0
    private var spotterBoxes: [CGRect] = []
    private var tracker = UnknownTracker()
    private var planner = TeamAskPlanner()
    private var usedDescriber = false
    private var generation = 0
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let store: TeachingExamples

    init(checksPerSecond: Double = 3, store: TeachingExamples = .shared) {
        self.checksPerSecond = checksPerSecond
        self.store = store
    }

    private static func now() -> TimeInterval { CACurrentMediaTime() }

    // MARK: - Inputs

    /// The 601's current (tracked) boxes. Any thread.
    func setSpotter(_ detections: [YOLODetection]) {
        let boxes = detections.filter { $0.source == .spotter }.map(\.rect)
        lock.lock(); spotterBoxes = boxes; lock.unlock()
    }

    /// A camera frame, offered by the capture callback. Takes it only when a check is due and none is running,
    /// so it costs the spotter's thread nothing else.
    func offer(_ pixelBuffer: CVPixelBuffer, isPortrait: Bool) {
        let t = Self.now()
        lock.lock()
        guard running, !busy, t - lastCheck >= 1 / checksPerSecond else { lock.unlock(); return }
        if ProcessInfo.processInfo.thermalState == .critical { lock.unlock(); return }   // rest when very hot
        busy = true
        lastCheck = t
        let gen = generation
        lock.unlock()
        let box = PixelBox(buffer: pixelBuffer)
        queue.async { [self] in
            check(box.buffer, isPortrait: isPortrait, generation: gen)
            lock.lock(); busy = false; lock.unlock()
        }
    }

    /// PhoneLevel.fast: ask only about the unknown nearest the middle of the screen. Any thread.
    func setCenterOnly(_ on: Bool) {
        lock.lock(); planner.centerOnly = on; lock.unlock()
    }

    /// Leaving Object Detection or the camera paused: forget every unknown and any answer still on its way.
    func reset() {
        lock.lock()
        generation += 1
        tracker.reset()
        planner.reset()
        lock.unlock()
        DispatchQueue.main.async { [weak self] in self?.onUpdate?([]) }
    }

    func stop() {
        lock.lock(); running = false; lock.unlock()
        reset()
        releaseDescriber()
    }

    /// Leaving Object Detection: let the vision model go, so it doesn't sit in memory beside the 601 (Sharp is
    /// about 2 GB). Only if the team loaded or used it; an answer still running keeps its own copy until done.
    func releaseDescriber() {
        lock.lock(); let used = usedDescriber; usedDescriber = false; lock.unlock()
        guard used else { return }
        Task.detached(priority: .utility) { await OnDeviceVisionNarrator.shared.releaseEngine() }
    }

    // MARK: - One check

    private struct PixelBox: @unchecked Sendable { let buffer: CVPixelBuffer }

    private func check(_ pb: CVPixelBuffer, isPortrait: Bool, generation gen: Int) {
        let started = Self.now()
        // Every way the phone is held: look at the same picture the 601 looks at (FrameSpace). When the 601 turns
        // the frame a quarter clockwise, so do we (`.right`), so both sets of boxes share one space and the crop
        // the describer sees is the right way up.
        let turned = FrameSpace.needsQuarterTurn(width: CVPixelBufferGetWidth(pb), height: CVPixelBufferGetHeight(pb),
                                                 isPortrait: isPortrait)
        let orientation: CGImagePropertyOrientation = turned ? .right : .up
        let request = VNGenerateObjectnessBasedSaliencyImageRequest()
        let handler = VNImageRequestHandler(cvPixelBuffer: pb, orientation: orientation, options: [:])
        guard (try? handler.perform([request])) != nil,
              let observation = request.results?.first else { return }
        let salient = (observation.salientObjects ?? []).map { TeamGeometry.fromVision($0.boundingBox) }
        let saliencyMs = (Self.now() - started) * 1000

        lock.lock()
        guard gen == generation else { lock.unlock(); return }
        let spotter = spotterBoxes
        let candidates = TeamGeometry.unknownCandidates(salient: salient, spotter: spotter)
        tracker.drop { TeamGeometry.isKnown($0, spotter: spotter) }
        tracker.update(with: candidates)
        let tracks = tracker.tracks
        let stable = tracker.visible()
        let isStable = { [tracker] (t: UnknownTracker.Track) in tracker.isStable(t) }
        let ask = planner.next(now: Self.now(), tracks: tracks, isStable: isStable)
        if let ask { planner.began(ask.id); tracker.markAsked(ask.id); usedDescriber = true }
        lock.unlock()

        TeamLog.log(["event": "check", "turned": turned, "salient": salient.count, "unknown": candidates.count, "tracks": tracks.count,
                     "stable": stable.count, "spotter": spotter.count, "ms": Int(saliencyMs.rounded())])
        publish(stable, generation: gen)

        if let ask {
            // The crop is copied out of the camera's buffer now; the buffer goes back to the camera at once.
            guard let crop = cropImage(pb, orientation: orientation, rect: TeamGeometry.cropRect(ask.rect)) else {
                lock.lock(); planner.finished(now: Self.now(), seconds: 0, hot: false); lock.unlock()
                return
            }
            let proof = TeamLog.proofWanted ? fullImage(pb, orientation: orientation) : nil
            askDescriber(about: ask, crop: crop, proofFrame: proof, spotter: spotter, generation: gen)
        }
    }

    private func askDescriber(about track: UnknownTracker.Track, crop: CGImage, proofFrame: CGImage?,
                              spotter: [CGRect], generation gen: Int) {
        TeamLog.log(["event": "ask", "track": String(track.id.uuidString.prefix(8)),
                     "box": TeamLog.box(track.rect), "crop": "\(crop.width)x\(crop.height)"])
        Task.detached(priority: .utility) { [self] in
            let reply = await OnDeviceVisionNarrator.shared.nameObject(crop)
            queue.async { [self] in
                let hot = ProcessInfo.processInfo.thermalState == .serious
                    || ProcessInfo.processInfo.thermalState == .critical
                lock.lock()
                // Asked before a reset: the question is over, but its answer belongs to things that are gone.
                guard gen == generation else { planner.finishedStale(); lock.unlock(); return }
                guard let reply else {
                    // No model, or it failed: the spotter carries on alone and the describer is tried again
                    // after a pause (30 s, doubling up to 5 min), never written off for the session.
                    planner.failed(now: Self.now())
                    let failures = planner.failures
                    lock.unlock()
                    TeamLog.log(["event": "describer_unavailable", "failures": failures])
                    return
                }
                planner.finished(now: Self.now(), seconds: reply.seconds, hot: hot)
                let name = DescriberAnswer.name(from: reply.answer)
                let stillThere = tracker.setName(name, for: track.id)
                let current = tracker.track(track.id)
                let stable = tracker.visible()
                lock.unlock()

                var saved: String?
                if let name, store.isEnabled, let jpeg = Self.jpeg(crop) {
                    saved = store.save(jpeg: jpeg, name: name, box: track.rect, level: reply.level)?.lastPathComponent
                }
                TeamLog.log(["event": "answer", "track": String(track.id.uuidString.prefix(8)), "raw": reply.answer,
                             "name": name ?? NSNull(), "seconds": (reply.seconds * 100).rounded() / 100,
                             "level": reply.level, "still_there": stillThere, "save_on": store.isEnabled,
                             "saved": saved ?? NSNull()])
                if let proofFrame {
                    TeamLog.proof(frame: proofFrame, crop: crop, spotter: spotter, asked: current?.rect ?? track.rect,
                                  name: name, raw: reply.answer)
                }
                publish(stable, generation: gen)
            }
        }
    }

    /// Unknown boxes still waiting for a name, and named ones, for the overlay and the voice.
    private func publish(_ tracks: [UnknownTracker.Track], generation gen: Int) {
        let out: [YOLODetection] = tracks.map { t in
            if let name = t.name {
                return YOLODetection(id: t.id, classIndex: -1, className: name, score: 1, rect: t.rect, source: .describer)
            }
            return YOLODetection(id: t.id, classIndex: -1, className: "", score: 0, rect: t.rect, source: .unknown)
        }
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            lock.lock(); let current = gen == generation && running; lock.unlock()
            if current { onUpdate?(out) }   // never put back boxes from before a reset
        }
    }

    // MARK: - Pictures

    private func oriented(_ pb: CVPixelBuffer, _ o: CGImagePropertyOrientation) -> CIImage {
        let img = CIImage(cvPixelBuffer: pb).oriented(o)
        return img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
    }

    /// `rect` is top-left normalised; Core Image's origin is the bottom left.
    private func cropImage(_ pb: CVPixelBuffer, orientation: CGImagePropertyOrientation, rect: CGRect) -> CGImage? {
        let img = oriented(pb, orientation)
        let e = img.extent
        let r = CGRect(x: rect.minX * e.width, y: (1 - rect.maxY) * e.height,
                       width: rect.width * e.width, height: rect.height * e.height).integral
        guard r.width >= 48, r.height >= 48 else { return nil }
        return ciContext.createCGImage(img.cropped(to: r), from: r)
    }

    private func fullImage(_ pb: CVPixelBuffer, orientation: CGImagePropertyOrientation) -> CGImage? {
        let img = oriented(pb, orientation)
        let scale = min(1, 720 / max(img.extent.width, img.extent.height))
        let small = img.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        return ciContext.createCGImage(small, from: small.extent)
    }

    static func jpeg(_ image: CGImage, quality: CGFloat = 0.85) -> Data? {
        UIImage(cgImage: image).jpegData(compressionQuality: quality)
    }
}

/// Debug builds only: what the team did, for on-phone testing (Documents/team/log.jsonl). With `-teamProof` it
/// also keeps each asked frame with the boxes drawn on it (Documents/team/proof-N.jpg). Release builds keep nothing.
enum TeamLog {
    #if DEBUG
    private static let lock = NSLock()
    private static let start = Date()
    private static var proofCount = 0
    static var folder: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("team", isDirectory: true)
    }
    /// On by default in Debug builds (so a dev build opened from its icon still records), off with `-teamLogOff`.
    /// Release builds have no log at all.
    static let enabled: Bool = !ProcessInfo.processInfo.arguments.contains("-teamLogOff")
    /// The log is started over (the old one kept as log.1.jsonl) when it passes this size.
    static let maxBytes: UInt64 = 5_000_000
    static var proofWanted: Bool { ProcessInfo.processInfo.arguments.contains("-teamProof") }

    static func log(_ o: [String: Any]) {
        guard enabled else { return }
        var o = o
        o["t"] = (Date().timeIntervalSince(start) * 1000).rounded() / 1000
        guard let d = try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys]),
              let line = String(data: d, encoding: .utf8) else { return }
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent("log.jsonl")
        if let size = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? UInt64, size > maxBytes {
            let old = folder.appendingPathComponent("log.1.jsonl")
            try? FileManager.default.removeItem(at: old)
            try? FileManager.default.moveItem(at: url, to: old)
        }
        let bytes = Data((line + "\n").utf8)
        if let h = try? FileHandle(forWritingTo: url) { h.seekToEndOfFile(); h.write(bytes); try? h.close() } else { try? bytes.write(to: url) }
    }

    static func box(_ r: CGRect) -> [Double] { [r.minX, r.minY, r.width, r.height].map { (Double($0) * 1000).rounded() / 1000 } }

    /// The asked frame: 601 boxes green, the asked box yellow, the answer written on it; the crop in a corner.
    static func proof(frame: CGImage, crop: CGImage, spotter: [CGRect], asked: CGRect, name: String?, raw: String) {
        lock.lock(); proofCount += 1; let n = proofCount; lock.unlock()
        guard n <= 60 else { return }
        let size = CGSize(width: frame.width, height: frame.height)
        let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1
        let img = UIGraphicsImageRenderer(size: size, format: fmt).image { ctx in
            UIImage(cgImage: frame).draw(in: CGRect(origin: .zero, size: size))
            let c = ctx.cgContext
            func r(_ n: CGRect) -> CGRect { CGRect(x: n.minX * size.width, y: n.minY * size.height, width: n.width * size.width, height: n.height * size.height) }
            c.setLineWidth(3)
            c.setStrokeColor(UIColor.green.cgColor); spotter.forEach { c.stroke(r($0)) }
            c.setStrokeColor(UIColor.yellow.cgColor); c.stroke(r(asked))
            let text = "\(name ?? "(silent)")  raw: \(raw)" as NSString
            text.draw(at: CGPoint(x: 8, y: 8), withAttributes: [.font: UIFont.boldSystemFont(ofSize: 22),
                                                               .foregroundColor: UIColor.yellow,
                                                               .backgroundColor: UIColor.black.withAlphaComponent(0.6)])
            let cw = min(CGFloat(crop.width), size.width / 3)
            let ch = cw * CGFloat(crop.height) / CGFloat(max(crop.width, 1))
            UIImage(cgImage: crop).draw(in: CGRect(x: size.width - cw - 8, y: size.height - ch - 8, width: cw, height: ch))
        }
        if let data = img.jpegData(compressionQuality: 0.7) {
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try? data.write(to: folder.appendingPathComponent(String(format: "proof-%02d.jpg", n)))
        }
    }
    #else
    static let proofWanted = false
    static func log(_: [String: Any]) {}
    static func box(_: CGRect) -> [Double] { [] }
    static func proof(frame _: CGImage, crop _: CGImage, spotter _: [CGRect], asked _: CGRect, name _: String?, raw _: String) {}
    #endif
}
