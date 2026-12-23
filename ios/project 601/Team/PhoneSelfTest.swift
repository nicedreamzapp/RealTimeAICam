import CoreImage
import CoreML
import CoreVideo
import Foundation
import UIKit

/// The silent self-test (Matt 12/19): the first time Object Detection could use the team, and again after an app or
/// OS update, time this phone and pick its PhoneLevel. A few seconds; nothing on screen, nothing downloaded.
///
/// 1. The 601: the bundled speed-check photo as a camera-sized frame, through the same Metal resize and model the
///    camera uses, a few times; frames a second from the median.
/// 2. The describer: "what's this?" on a crop of the same photo (the display case), only when a vision model is
///    already on the phone; the first answer warms it up, the second is timed. Its answer time picks QUALITY, FAST or BASIC (PhoneLevelRules).
/// 3. The outliner (YOLOE): one warm frame, only when 1 and 2 say QUALITY and it is already on the phone; too slow
///    caps the phone at FAST. It is downloaded only after a QUALITY pick (OutlinerStore), so the first test runs
///    without it and the next launch after it arrives measures again with it.
/// The result is stored and written to the team log.
enum PhoneSelfTest {
    static let storeKey = "phoneSelfTest"
    /// The display case with the statue in SpeedCheckPhoto.jpg (top-left normalised).
    static let cropRect = CGRect(x: 0.64, y: 0.25, width: 0.32, height: 0.70)
    static let spotterRuns = 8

    static var appVersion: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "?") (\(info?["CFBundleVersion"] as? String ?? "?"))"
    }

    static var osVersion: String { ProcessInfo.processInfo.operatingSystemVersionString }

    static var stored: PhoneSelfTestResult? {
        get {
            UserDefaults.standard.data(forKey: storeKey).flatMap { try? JSONDecoder().decode(PhoneSelfTestResult.self, from: $0) }
        }
        set {
            if let newValue, let d = try? JSONEncoder().encode(newValue) { UserDefaults.standard.set(d, forKey: storeKey) }
            else { UserDefaults.standard.removeObject(forKey: storeKey) }
        }
    }

    static var describerAvailable: Bool {
        guard #available(iOS 17.0, *) else { return false }
        return OnDeviceVisionNarrator.isBundled
    }

    private static let lock = NSLock()
    private static var startedThisLaunch = false

    /// Called by the camera each time Object Detection could use the team (every few seconds); does something only
    /// the first time per launch. A still-good stored result is used at once; otherwise the team stays off while
    /// the phone is measured in the background. Never at app launch, so people who never open Object Detection
    /// never wait behind it.
    static func startIfNeeded() {
        lock.lock()
        guard !startedThisLaunch else { lock.unlock(); return }
        startedThisLaunch = true
        lock.unlock()

        let levels = PhoneLevels.shared
        if let forced = levels.forcedLevel {
            TeamLog.log(["event": "phone_level", "level": forced.rawValue, "source": "forced (-phoneLevel)"])
        }
        let saved = stored
        var old = saved
        #if DEBUG
        // `-phoneSelfTestAgain`: measure again now even if nothing changed (on-phone testing).
        if ProcessInfo.processInfo.arguments.contains("-phoneSelfTestAgain") { old = nil }
        #endif
        if !PhoneLevelRules.needsTest(stored: old, appVersion: appVersion, osVersion: osVersion,
                                      describerAvailable: describerAvailable,
                                      outlinerAvailable: Outliner.isAvailable), let old {
            levels.adopt(old)
            log(old, source: "stored")
            return
        }
        levels.setTesting(true)
        Task.detached(priority: .utility) {
            let result = await measure()
            if let result {
                levels.adopt(result)
            } else if let saved {
                // Not measured this time: the last result (from before the update) serves until the next launch.
                levels.adopt(saved)
            }
            levels.setTesting(false)
        }
    }

    /// Whether this is a fair moment to time the phone (PhoneLevelRules.canTest).
    private static func fairMoment() async -> Bool {
        let active = await MainActor.run { UIApplication.shared.applicationState == .active }
        let info = ProcessInfo.processInfo
        return PhoneLevelRules.canTest(thermal: info.thermalState, lowPower: info.isLowPowerModeEnabled, active: active)
    }

    private static func skipped(_ why: String) -> PhoneSelfTestResult? {
        TeamLog.log(["event": "phone_self_test_skipped", "why": why, "thermal": ProcessInfo.processInfo.thermalState.rawValue,
                     "low_power": ProcessInfo.processInfo.isLowPowerModeEnabled])
        return nil
    }

    /// Measures and, when the result is worth keeping, stores it. Nil when the moment was not fair (hot, Low Power
    /// Mode, in the background, the describer busy): nothing stored, measured again on the next launch.
    private static func measure() async -> PhoneSelfTestResult? {
        guard await fairMoment() else { return skipped("not a fair moment") }
        let started = Date()
        let fps = await Task.detached(priority: .userInitiated) { measureSpotter() }.value ?? 0
        var describer: (seconds: Double, level: String, load: Double)?
        if #available(iOS 17.0, *), describerAvailable {
            switch await measureDescriber() {
            case .busy: return skipped("describer busy")
            case .none: break
            case let .timed(seconds, level, load): describer = (seconds, level, load)
            }
        }
        // 3. The outliner, only when the phone otherwise qualifies for QUALITY: one warm frame on the same photo.
        var outlinerMs: Double?
        if PhoneLevelRules.level(spotterFps: fps, describerSeconds: describer?.seconds) == .quality {
            outlinerMs = await Task.detached(priority: .userInitiated) { measureOutliner() }.value
        }
        guard await fairMoment() else { return skipped("not a fair moment by the end") }
        var result = PhoneSelfTestResult(
            level: PhoneLevelRules.level(spotterFps: fps, describerSeconds: describer?.seconds, outlinerMs: outlinerMs),
            spotterFps: (fps * 10).rounded() / 10,
            describerSeconds: describer.map { ($0.seconds * 100).rounded() / 100 },
            describerLevel: describer?.level,
            describerLoadSeconds: describer.map { ($0.load * 100).rounded() / 100 },
            appVersion: appVersion, osVersion: osVersion, date: Date())
        result.outlinerMs = outlinerMs.map { $0.rounded() }
        let save = PhoneLevelRules.shouldSave(result)
        if save { stored = result }
        log(result, source: save ? "self-test" : "self-test (this session only, measured again next launch)",
            tookSeconds: Date().timeIntervalSince(started))
        return result
    }

    private static func log(_ r: PhoneSelfTestResult, source: String, tookSeconds: Double? = nil) {
        var o: [String: Any] = ["event": "phone_level", "level": r.level.rawValue, "source": source,
                                "spotter_fps": r.spotterFps, "describer_s": r.describerSeconds ?? NSNull(),
                                "describer_level": r.describerLevel ?? NSNull(),
                                "describer_load_s": r.describerLoadSeconds ?? NSNull(),
                                "outliner_ms": r.outlinerMs ?? NSNull(),
                                "app": r.appVersion, "os": r.osVersion,
                                "forced": PhoneLevels.shared.forcedLevel?.rawValue ?? NSNull()]
        if let tookSeconds { o["test_s"] = (tookSeconds * 100).rounded() / 100 }
        TeamLog.log(o)
    }

    // MARK: - The 601

    /// Frames a second of the 601 on the bundled photo (Metal resize + model, as the camera runs it), or nil.
    static func measureSpotter() -> Double? {
        guard let photo = photo(), let frame = cameraSizedFrame(photo), let resizer = MetalImageResizer() else { return nil }
        let config = MLModelConfiguration()
        config.computeUnits = .cpuAndNeuralEngine   // as YOLOv8Processor on current iOS
        guard let model = try? yolov8n_oiv7(configuration: config) else { return nil }
        var times: [Double] = []
        for i in 0 ... spotterRuns {   // the first run warms the model up and is not counted
            let t = CACurrentMediaTime()
            let ok: Bool = autoreleasepool {
                guard let resized = resizer.resize(frame, isPortrait: true) else { return false }
                defer { CVPixelBufferUnlockBaseAddress(resized.buffer, .readOnly) }
                return (try? model.prediction(image: resized.buffer)) != nil
            }
            guard ok else { return nil }
            if i > 0 { times.append(CACurrentMediaTime() - t) }
        }
        let median = times.sorted()[times.count / 2]
        return median > 0 ? 1 / median : nil
    }

    // MARK: - The outliner

    /// One warm YOLOE frame (Outliner) on the bundled photo as a camera-sized frame, in ms; the first frame warms
    /// it up and is not counted. Nil when the outliner is not on the phone (yet). The model is let go afterwards.
    static func measureOutliner() -> Double? {
        guard Outliner.isAvailable, let photo = photo(), let frame = cameraSizedFrame(photo),
              let outliner = Outliner() else { return nil }
        _ = outliner.timeFrame(frame)
        return outliner.timeFrame(frame)
    }

    private static func photo() -> CIImage? {
        guard let url = Bundle.main.url(forResource: "SpeedCheckPhoto", withExtension: "jpg") else { return nil }
        return CIImage(contentsOf: url)
    }

    /// The photo stretched onto an upright 1080x1920 BGRA frame, like the camera hands over in portrait.
    private static func cameraSizedFrame(_ image: CIImage) -> CVPixelBuffer? {
        let w = 1080, h = 1920
        var pb: CVPixelBuffer?
        let attrs: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [:],
                                    kCVPixelBufferMetalCompatibilityKey as String: true]
        CVPixelBufferCreate(kCFAllocatorDefault, w, h, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pb)
        guard let pb else { return nil }
        let e = image.extent
        let scaled = image.transformed(by: CGAffineTransform(scaleX: CGFloat(w) / e.width, y: CGFloat(h) / e.height))
        CIContext().render(scaled, to: pb)
        return pb
    }

    // MARK: - The describer

    enum DescriberTiming { case timed(seconds: Double, level: String, load: Double), none, busy }

    /// A warm answer on the bundled crop with the model the team would use, timed by the engine's own clock (time
    /// waiting in the background or behind another answer is not counted). Never downloads: the narrator loads only
    /// what is on the phone. Never starts beside another answer (`busy`). The model is let go afterwards, so it
    /// doesn't sit in memory until the team needs it.
    @available(iOS 17.0, *)
    private static func measureDescriber() async -> DescriberTiming {
        guard let photo = photo() else { return .none }
        let e = photo.extent
        let r = CGRect(x: cropRect.minX * e.width, y: (1 - cropRect.maxY) * e.height,
                       width: cropRect.width * e.width, height: cropRect.height * e.height).integral
        guard let crop = CIContext().createCGImage(photo.cropped(to: r), from: r) else { return .none }
        let narrator = OnDeviceVisionNarrator.shared
        // The first answer after loading only warms the model up; the second is the one timed, as the team's
        // answers run warm. A first answer already far past FAST's cutoff is not repeated.
        guard await narrator.answering == 0 else { return .busy }
        let started = Date()
        guard let cold = await narrator.nameObject(crop) else {
            await narrator.releaseEngine()
            return .none
        }
        let load = max(0, Date().timeIntervalSince(started) - cold.seconds)
        var warm = cold
        if cold.seconds <= PhoneLevelRules.fastMaxDescriberSeconds * 3 {
            guard await narrator.answering == 0 else { await narrator.releaseEngine(); return .busy }
            if let again = await narrator.nameObject(crop) { warm = again }
        }
        await narrator.releaseEngine()
        TeamLog.log(["event": "phone_self_test_answer", "raw": warm.answer, "cold_s": (cold.seconds * 100).rounded() / 100,
                     "warm_s": (warm.seconds * 100).rounded() / 100])
        return .timed(seconds: warm.seconds, level: warm.level, load: load)
    }
}
