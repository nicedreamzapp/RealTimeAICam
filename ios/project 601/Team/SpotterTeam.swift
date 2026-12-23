import CoreImage
import CoreMotion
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
/// At QUALITY (PhoneLevel) step 1 is YOLOE instead (Outliner): it outlines every thing, the 12/19 photo test's trim
/// rules (OutlineTrim) drop low scores and parts, the 601 keeps what it already names, and the rest go to the
/// describer nearest the middle first. YOLOE loads only at QUALITY, runs on a throttled cadence on this queue (never
/// the spotter's), and is let go when the level steps down; saliency stands in while it loads.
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
    // QUALITY's outliner (YOLOE). Loaded on its own queue when wanted, nil otherwise.
    private var outliner: Outliner?
    private var outlinerWanted = false
    private var outlinerLoading = false
    private var outlinerFailed = false
    /// The outliner's time a frame, smoothed; nil until the second live frame (the first is not counted).
    private var outlinerSeconds: Double?
    private var outlinerFrames = 0
    /// Outliner frames in a row that gave nothing; at `maxOutlineFailures` it is let go for the session.
    private var outlineFailures = 0
    static let maxOutlineFailures = 3
    private var level: PhoneLevel = .basic
    private var generation = 0
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let store: TeachingExamples

    init(checksPerSecond: Double = 3, store: TeachingExamples = .shared) {
        self.checksPerSecond = checksPerSecond
        self.store = store
        arrival = NotificationCenter.default.addObserver(forName: OutlinerDownloader.readyNotification, object: nil,
                                                         queue: nil) { [weak self] _ in self?.outlinerArrived() }
    }

    deinit { if let arrival { NotificationCenter.default.removeObserver(arrival) } }

    private var arrival: NSObjectProtocol?

    /// The outliner finished downloading: load it now if the team is still at QUALITY.
    private func outlinerArrived() {
        lock.lock(); let level = self.level; let run = running; lock.unlock()
        if run && level == .quality { setLevel(level) }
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
        // QUALITY on a cool phone: up to 5 checks a second, the outliner at most half the time (TeamPace).
        let interval = level == .quality
            ? TeamPace.checkInterval(level: level, outlinerSeconds: outliner != nil ? (outlinerSeconds ?? 0) : nil,
                                     thermal: ProcessInfo.processInfo.thermalState)
            : 1 / checksPerSecond
        guard running, !busy, t - lastCheck >= interval else { lock.unlock(); return }
        if ProcessInfo.processInfo.thermalState == .critical { lock.unlock(); return }   // rest when very hot
        busy = true
        lastCheck = t
        let gen = generation
        let outliner = outliner
        lock.unlock()
        let box = PixelBox(buffer: pixelBuffer)
        queue.async { [self] in
            check(box.buffer, isPortrait: isPortrait, generation: gen, outliner: outliner)
            lock.lock(); busy = false; lock.unlock()
        }
    }

    /// The phone's level now (PhoneLevels). FAST asks about the unknown nearest the middle first; QUALITY loads the
    /// outliner (and asks nearest the middle first too); anything below QUALITY lets the outliner go. Any thread.
    func setLevel(_ level: PhoneLevel) {
        #if DEBUG
        let off = ProcessInfo.processInfo.arguments.contains("-outlinerOff")   // QUALITY with saliency, to compare
        #else
        let off = false
        #endif
        let available = Outliner.isAvailable
        // Not on the phone yet: QUALITY fetches it from our server (OutlinerStore); saliency stands in meanwhile and
        // `outlinerArrived` loads it the moment it is installed. FAST and BASIC never fetch it.
        if level == .quality && !available && !off { OutlinerDownloader.shared.request(level: level, outlinerOff: off) }
        lock.lock()
        let want = level == .quality && running && !outlinerFailed && available && !off
        self.level = level
        outlinerWanted = want
        let load = want && outliner == nil && !outlinerLoading
        if load { outlinerLoading = true }
        let release = !want && outliner != nil
        if release { outliner = nil; outlinerSeconds = nil }
        applyAskPace()
        let wantsMotion = running && level != .basic   // the team runs only at FAST and QUALITY
        lock.unlock()
        setMotion(wantsMotion)
        if release { TeamLog.log(["event": "outliner_release", "level": level.rawValue]) }
        if load { loadOutliner() }
    }

    /// Center first and the short describer gap only once the outliner is really running (not while it loads).
    /// Call with the lock held.
    private func applyAskPace() {
        let outlining = outliner != nil
        planner.centerOnly = level == .fast || outlining
        planner.newestNearMiddleFirst = level == .quality
        planner.minGap = TeamPace.minGap(level: level, outlining: outlining, thermal: ProcessInfo.processInfo.thermalState)
        tracker.stableHits = TeamPace.stableHits(level: level)
    }

    // MARK: - Which way the phone points (all on the team's queue)

    private let motion = CMMotionManager()
    private var motionOn = false

    /// Device motion runs while the team runs (pull mode: no callbacks, just the latest reading). Started, stopped and
    /// read only on the team's queue.
    private func setMotion(_ on: Bool) {
        queue.async { [self] in
            guard on != motionOn, motion.isDeviceMotionAvailable else { return }
            motionOn = on
            if on { motion.deviceMotionUpdateInterval = 0.05; motion.startDeviceMotionUpdates() }
            else { motion.stopDeviceMotionUpdates() }
        }
    }

    /// Where the phone points and how fast it turns (rad/s) now; nil with no reading. Team queue only.
    private func motionNow() -> (heading: Heading, rate: Double)? {
        guard motionOn, let m = motion.deviceMotion else { return nil }
        let q = m.attitude.quaternion, r = m.rotationRate
        return (Heading(x: q.x, y: q.y, z: q.z, w: q.w), (r.x * r.x + r.y * r.y + r.z * r.z).squareRoot())
    }

    /// The outliner's time a frame in ms while it runs (for the live step down), else nil. Any thread.
    var outlinerMs: Double? {
        lock.lock(); defer { lock.unlock() }
        guard outliner != nil, let s = outlinerSeconds else { return nil }
        return s * 1000
    }

    /// Loads YOLOE off every camera queue, with one warm-up frame so the first live frame isn't timed cold (the
    /// first load on a phone can take over a minute while Core ML prepares the model).
    private func loadOutliner() {
        DispatchQueue.global(qos: .utility).async { [weak self] in
            let started = Self.now()
            let made = Outliner()
            let loaded = Self.now()
            // Warm up on a frame in the camera's own format, through the outliner's own context, as live frames run.
            if let made, let pb = Outliner.cameraFormatBuffer() { _ = made.timeFrame(pb) }
            let warm = Self.now() - loaded
            guard let self else { return }
            lock.lock()
            outlinerLoading = false
            let keep = made != nil && outlinerWanted && running
            if keep { outliner = made; outlinerSeconds = nil; outlinerFrames = 0; outlineFailures = 0 }
            if made == nil {
                // The model would not load: saliency for the session. A downloaded copy that fails its SHA-256 again is
                // thrown away (fetched clean next time); one that checks out is left alone and the outliner is marked
                // unusable on this phone until the next app version, so it is never fetched over and over.
                outlinerFailed = true
                if OutlinerStore.modelURL() != nil, Bundle.main.url(forResource: Outliner.modelName, withExtension: "mlmodelc") == nil {
                    DispatchQueue.global(qos: .utility).async {
                        if OutlinerStore.verifyInstalled() { OutlinerStore.markUnusable() } else { OutlinerStore.deleteInstalled() }
                    }
                }
            }
            applyAskPace()
            lock.unlock()
            TeamLog.log(["event": "outliner_load", "ok": made != nil, "kept": keep,
                         "load_s": ((loaded - started) * 100).rounded() / 100, "warm_ms": Int((warm * 1000).rounded())])
        }
    }

    /// Leaving Object Detection or the camera paused: forget every unknown and any answer still on its way.
    func reset() {
        lock.lock()
        generation += 1
        tracker.reset()
        planner.reset()
        lock.unlock()
        setMotion(false)   // paused or left: back on with the next frame's level
        DispatchQueue.main.async { [weak self] in self?.onUpdate?([]) }
    }

    func stop() {
        lock.lock(); running = false; outlinerWanted = false; outliner = nil; outlinerSeconds = nil; lock.unlock()
        setMotion(false)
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

    private func check(_ pb: CVPixelBuffer, isPortrait: Bool, generation gen: Int, outliner: Outliner?) {
        let started = Self.now()
        // Every way the phone is held: look at the same picture the 601 looks at (FrameSpace). When the 601 turns
        // the frame a quarter clockwise, so do we (`.right`), so both sets of boxes share one space and the crop
        // the describer sees is the right way up.
        let turned = FrameSpace.needsQuarterTurn(width: CVPixelBufferGetWidth(pb), height: CVPixelBufferGetHeight(pb),
                                                 isPortrait: isPortrait)
        let orientation: CGImagePropertyOrientation = turned ? .right : .up

        // QUALITY: YOLOE outlines every thing, then the photo test's trims. Otherwise Apple's saliency.
        var outlined: (selected: [Outline], raw: Int, width: Int, height: Int)?
        var salient: [CGRect] = []
        if let outliner {
            let img = Self.oriented(pb, orientation)
            if let got = outliner.outline(img) {
                outlined = (got.selected, got.raw, Int(img.extent.width), Int(img.extent.height))
                lock.lock(); outlineFailures = 0; lock.unlock()
            } else {
                // Three empty frames in a row: let YOLOE go for the session; saliency from this frame on.
                lock.lock()
                outlineFailures += 1
                let failures = outlineFailures
                let giveUp = failures >= Self.maxOutlineFailures && self.outliner != nil
                if giveUp {
                    self.outliner = nil; outlinerSeconds = nil; outlinerFailed = true; outlinerWanted = false
                    applyAskPace()
                }
                lock.unlock()
                TeamLog.log(["event": "outline_failed", "in_a_row": failures, "gave_up": giveUp])
                if !giveUp { return }
            }
        }
        if outlined == nil {
            let request = VNGenerateObjectnessBasedSaliencyImageRequest()
            let handler = VNImageRequestHandler(cvPixelBuffer: pb, orientation: orientation, options: [:])
            guard (try? handler.perform([request])) != nil,
                  let observation = request.results?.first else { return }
            salient = (observation.salientObjects ?? []).map { TeamGeometry.fromVision($0.boundingBox) }
        }
        let elapsed = Self.now() - started
        let saliencyMs = elapsed * 1000

        lock.lock()
        guard gen == generation else { lock.unlock(); return }
        let spotter = spotterBoxes
        let candidates: [CGRect]
        var trimmed: OutlineTrim.Result?
        if let outlined {
            if self.outliner != nil {
                // The first live frame is not counted (it can still be slow after the warm-up).
                outlinerFrames += 1
                if outlinerFrames > 1 { outlinerSeconds = outlinerSeconds.map { $0 * 0.7 + elapsed * 0.3 } ?? elapsed }
            }
            var r = OutlineTrim.run(outlined.selected, spotter: spotter, frameWidth: outlined.width, frameHeight: outlined.height)
            r.raw = outlined.raw
            trimmed = r
            candidates = r.forDescriber
            // An unknown the 601 now sits on is the 601's: forget it (same rule as the saliency path).
            tracker.drop { TeamGeometry.isKnown($0, spotter: spotter) }
        } else {
            candidates = TeamGeometry.unknownCandidates(salient: salient, spotter: spotter)
            tracker.drop { TeamGeometry.isKnown($0, spotter: spotter) }
        }
        // Which boxes need a look (feature print): ones on a thing with an answer or a question out, or where an
        // answer just left; at most a few, biggest and most central first.
        let wants = tracker.wantsLook(candidates)
        let lookAt = Set(candidates.indices.filter { wants[$0] }
            .sorted { TeamGeometry.priority(candidates[$0]) > TeamGeometry.priority(candidates[$1]) }
            .prefix(TeamPace.maxLooksPerCheck))
        lock.unlock()

        // Looks are taken off the lock: a few ms each. The crops come out of the same picture, turned the same way, as
        // the describer's crop (Self.crop), so a look and a question always see the same thing.
        let lookStarted = Self.now()
        var looks = [Look?](repeating: nil, count: candidates.count)
        let image = Self.oriented(pb, orientation)
        for i in lookAt {
            if let c = Self.crop(image, rect: candidates[i], context: ciContext, minSide: 24) { looks[i] = Look.of(c) }
        }
        let lookMs = (Self.now() - lookStarted) * 1000
        let m = motionNow()

        lock.lock()
        guard gen == generation else { lock.unlock(); return }
        applyAskPace()   // the gap follows the phone's heat
        // A quick turn: names that left are forgotten, names on screen are checked again, and the next question may
        // go at once, about what is in front of it now. A slow pan is caught per name (Heading, about 17 degrees).
        var moved = false
        if let m, m.rate > TeamPace.turningRotation {
            moved = true
            tracker.sceneChanged()
            planner.sceneChanged(now: Self.now())
        }
        tracker.update(with: candidates, looks: looks, now: Self.now(), heading: m?.heading)
        let forgotten = tracker.lastForgotten
        let tracks = tracker.tracks
        let stable = tracker.visible()
        let isStable = { [tracker] (t: UnknownTracker.Track) in tracker.isStable(t) }
        let ask = planner.next(now: Self.now(), tracks: tracks, isStable: isStable)
        if let ask { planner.began(ask.id); usedDescriber = true }
        lock.unlock()

        if let r = trimmed {
            TeamLog.log(["event": "outline", "turned": turned, "ms": Int(saliencyMs.rounded()), "raw": r.raw,
                         "selected": r.selected, "low_score": r.lowScore, "merged": r.merged, "by_601": r.by601,
                         "too_small": r.tooSmall, "known_to_601": r.knownTo601, "too_big": r.tooBig,
                         "for_describer": r.forDescriber.count,
                         "boxes": r.forDescriber.prefix(12).map { TeamLog.box($0) }, "tracks": tracks.count,
                         "stable": stable.count, "spotter": spotter.count, "moved": moved, "forgotten": forgotten,
                         "looks": lookAt.count, "look_ms": Int(lookMs.rounded())])
        } else {
            TeamLog.log(["event": "check", "turned": turned, "salient": salient.count, "unknown": candidates.count, "tracks": tracks.count,
                         "stable": stable.count, "spotter": spotter.count, "ms": Int(saliencyMs.rounded()),
                         "moved": moved, "forgotten": forgotten, "looks": lookAt.count, "look_ms": Int(lookMs.rounded())])
        }
        publish(stable, generation: gen)

        if let ask {
            // The crop is copied out of the camera's buffer now; the buffer goes back to the camera at once.
            guard let crop = Self.crop(image, rect: TeamGeometry.cropRect(ask.rect), context: ciContext, minSide: 48) else {
                // Too small to ask about: settled as unsure (never shown, never takes a look slot) until it grows.
                lock.lock(); tracker.markTooSmall(ask.id); planner.finishedStale(); lock.unlock()
                return
            }
            // The answer is for what this box shows. Its look is taken from the bare box, the same cut every later
            // check uses (the describer's crop has a margin, which would never compare fairly).
            let askedLook = Self.crop(image, rect: ask.rect, context: ciContext, minSide: 24).flatMap { Look.of($0) }
            lock.lock(); tracker.markAsked(ask.id, look: askedLook, heading: m?.heading); lock.unlock()
            let proof = TeamLog.proofWanted ? fullImage(pb, orientation: orientation) : nil
            askDescriber(about: ask, crop: crop, proofFrame: proof, spotter: spotter, generation: gen,
                         via: trimmed != nil ? "outline" : "saliency")
        }
    }

    private func askDescriber(about track: UnknownTracker.Track, crop: CGImage, proofFrame: CGImage?,
                              spotter: [CGRect], generation gen: Int, via: String) {
        TeamLog.log(["event": "ask", "via": via, "track": String(track.id.uuidString.prefix(8)),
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
                let heading = motionNow()?.heading
                let landing = tracker.land(name, for: track.id, heading: heading)
                let stillThere = landing == .landed
                let current = tracker.track(track.id)
                let stable = tracker.visible()
                lock.unlock()

                var saved: String?
                if let name, store.isEnabled, let jpeg = Self.jpeg(crop) {
                    saved = store.save(jpeg: jpeg, name: name, box: track.rect, level: reply.level)?.lastPathComponent
                }
                TeamLog.log(["event": "answer", "via": via, "track": String(track.id.uuidString.prefix(8)), "raw": reply.answer,
                             "name": name ?? NSNull(), "seconds": (reply.seconds * 100).rounded() / 100,
                             "level": reply.level, "still_there": stillThere, "thing_changed": landing == .thingChanged, "save_on": store.isEnabled,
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

    /// The frame turned the way the 601 sees it, origin at 0,0.
    static func oriented(_ pb: CVPixelBuffer, _ o: CGImagePropertyOrientation) -> CIImage {
        let img = CIImage(cvPixelBuffer: pb).oriented(o)
        return img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
    }

    /// `rect` (top-left normalised, the boxes' space) cut out of `image`; Core Image's origin is the bottom left.
    /// Nil when the crop is under `minSide` pixels a side.
    static func crop(_ image: CIImage, rect: CGRect, context: CIContext, minSide: CGFloat) -> CGImage? {
        let e = image.extent
        let r = CGRect(x: rect.minX * e.width, y: (1 - rect.maxY) * e.height,
                       width: rect.width * e.width, height: rect.height * e.height).integral.intersection(e)
        guard !r.isNull, r.width >= minSide, r.height >= minSide else { return nil }
        return context.createCGImage(image.cropped(to: r), from: r)
    }

    private func fullImage(_ pb: CVPixelBuffer, orientation: CGImagePropertyOrientation) -> CGImage? {
        let img = Self.oriented(pb, orientation)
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
