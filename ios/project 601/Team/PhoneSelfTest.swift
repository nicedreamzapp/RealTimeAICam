import CoreImage
import CoreML
import CoreVideo
import Foundation
import UIKit

/// The silent self-test (Matt 12/19): on first launch, and again after an app or OS update, time this phone and
/// pick its PhoneLevel. About 3 s on a quick phone; nothing on screen, nothing downloaded.
///
/// 1. The 601: the bundled speed-check photo as a camera-sized frame, through the same Metal resize and model the
///    camera uses, a few times; frames a second from the median.
/// 2. The describer: "what's this?" on a crop of the same photo (the display case), only when a vision model is
///    already on the phone; the first answer warms it up, the second is timed. Its answer time picks QUALITY, FAST or BASIC (PhoneLevelRules).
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

    /// Called once at launch. Uses the stored result when it is still good, otherwise measures.
    static func runIfNeeded() async {
        let levels = PhoneLevels.shared
        if let forced = levels.forcedLevel {
            TeamLog.log(["event": "phone_level", "level": forced.rawValue, "source": "forced (-phoneLevel)"])
        }
        var old = stored
        #if DEBUG
        // `-phoneSelfTestAgain`: measure again now even if nothing changed (on-phone testing).
        if ProcessInfo.processInfo.arguments.contains("-phoneSelfTestAgain") { old = nil }
        #endif
        if !PhoneLevelRules.needsTest(stored: old, appVersion: appVersion, osVersion: osVersion,
                                      describerAvailable: describerAvailable), let old {
            levels.adopt(old)
            log(old, source: "stored")
            return
        }
        levels.setTesting(true)
        defer { levels.setTesting(false) }
        // Let the first screen settle before the GPU gets busy.
        try? await Task.sleep(nanoseconds: 1_500_000_000)
        let started = Date()
        let fps = await Task.detached(priority: .userInitiated) { measureSpotter() }.value ?? 0
        var describer: (seconds: Double, level: String, load: Double)?
        if #available(iOS 17.0, *), describerAvailable {
            describer = await measureDescriber()
        }
        let result = PhoneSelfTestResult(
            level: PhoneLevelRules.level(spotterFps: fps, describerSeconds: describer?.seconds),
            spotterFps: (fps * 10).rounded() / 10,
            describerSeconds: describer.map { ($0.seconds * 100).rounded() / 100 },
            describerLevel: describer?.level,
            describerLoadSeconds: describer.map { ($0.load * 100).rounded() / 100 },
            appVersion: appVersion, osVersion: osVersion, date: Date())
        stored = result
        levels.adopt(result)
        log(result, source: "self-test", tookSeconds: Date().timeIntervalSince(started))
    }

    private static func log(_ r: PhoneSelfTestResult, source: String, tookSeconds: Double? = nil) {
        var o: [String: Any] = ["event": "phone_level", "level": r.level.rawValue, "source": source,
                                "spotter_fps": r.spotterFps, "describer_s": r.describerSeconds ?? NSNull(),
                                "describer_level": r.describerLevel ?? NSNull(),
                                "describer_load_s": r.describerLoadSeconds ?? NSNull(),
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

    /// A warm answer on the bundled crop with the model the team would use. Never downloads: the narrator loads only
    /// what is on the phone. The model is let go afterwards, so it doesn't sit in memory until the team needs it.
    @available(iOS 17.0, *)
    private static func measureDescriber() async -> (seconds: Double, level: String, load: Double)? {
        guard let photo = photo() else { return nil }
        let e = photo.extent
        let r = CGRect(x: cropRect.minX * e.width, y: (1 - cropRect.maxY) * e.height,
                       width: cropRect.width * e.width, height: cropRect.height * e.height).integral
        guard let crop = CIContext().createCGImage(photo.cropped(to: r), from: r) else { return nil }
        // The first answer after loading is a cold one (found on the iPhone 12, 12/19: 7 s cold, about 2 s warm
        // live), so it only warms the model up; the second is the one timed, as the team's answers run warm. A
        // first answer already far past FAST's cutoff is not repeated.
        let started = Date()
        guard let cold = await OnDeviceVisionNarrator.shared.nameObject(crop) else {
            await OnDeviceVisionNarrator.shared.releaseEngine()
            return nil
        }
        let load = max(0, Date().timeIntervalSince(started) - cold.seconds)
        var warm = cold
        if cold.seconds <= PhoneLevelRules.fastMaxDescriberSeconds * 3,
           let again = await OnDeviceVisionNarrator.shared.nameObject(crop) { warm = again }
        await OnDeviceVisionNarrator.shared.releaseEngine()
        TeamLog.log(["event": "phone_self_test_answer", "raw": warm.answer, "cold_s": (cold.seconds * 100).rounded() / 100,
                     "warm_s": (warm.seconds * 100).rounded() / 100])
        return (warm.seconds, warm.level, load)
    }
}
