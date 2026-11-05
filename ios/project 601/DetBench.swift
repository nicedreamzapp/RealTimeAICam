import Foundation
import UIKit

/// Dev-only detector speed bench (branch exp/detector-speed-m, never shipped).
/// Off unless the app is launched with `-detModel n|m` (devicectl / Xcode).
///   -detModel n|m   which bundled detector to load (default n = yolov8n_oiv7)
///   -detFPS N       optional camera frame-rate override (default: the tier's)
/// Writes one JSON line per detector step to Documents/detbench.jsonl:
///   predict_ms (the Core ML call alone), step_ms (resize + predict + decode),
///   n (detections), thermal (0 nominal .. 3 critical), t (seconds since start).
/// Plus a "sec" line every second with completed steps in that second (live fps).
enum DetBench {
    static let args = ProcessInfo.processInfo.arguments

    static func value(_ flag: String) -> String? {
        guard let i = args.firstIndex(of: flag), i + 1 < args.count else { return nil }
        return args[i + 1]
    }

    /// Logging is on only when a -detModel argument was passed.
    static let enabled: Bool = value("-detModel") != nil

    static let modelKey: String = (value("-detModel") ?? "n").lowercased()

    static var modelResource: String {
        switch modelKey {
        case "m": "yolov8m_oiv7"
        default: "yolov8n_oiv7"
        }
    }

    static let fpsOverride: Int? = value("-detFPS").flatMap { Int($0) }

    private static let queue = DispatchQueue(label: "detbench.log")
    private static var handle: FileHandle?
    private static let start = CFAbsoluteTimeGetCurrent()
    private static var secCount = 0
    private static var secStart = CFAbsoluteTimeGetCurrent()
    private static var timer: DispatchSourceTimer?

    /// Called from the app's first .task: keep the screen awake and open the live
    /// detector screen without a tap (the processor is lazy, it loads there).
    @MainActor static func autoOpen() async {
        guard enabled else { return }
        UIApplication.shared.isIdleTimerDisabled = true
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        ShortcutRouter.shared.open(.objectDetection)
    }

    static func begin() {
        guard enabled else { return }
        queue.sync {
            guard handle == nil,
                  let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return }
            let url = docs.appendingPathComponent("detbench.jsonl")
            if !FileManager.default.fileExists(atPath: url.path) {
                FileManager.default.createFile(atPath: url.path, contents: nil)
            }
            handle = try? FileHandle(forWritingTo: url)
            handle?.seekToEndOfFile()
            let t = DispatchSource.makeTimerSource(queue: queue)
            t.schedule(deadline: .now() + 1, repeating: 1)
            t.setEventHandler { tick() }
            t.resume()
            timer = t
        }
        write(["type": "start", "model": modelResource, "fps_override": fpsOverride ?? 0,
               "device": deviceModel(), "os": UIDevice.current.systemVersion,
               "thermal": thermal(), "wall": Date().timeIntervalSince1970])
    }

    static func thermal() -> Int {
        ProcessInfo.processInfo.thermalState.rawValue
    }

    static func frame(predictMs: Double, stepMs: Double, count: Int) {
        guard enabled else { return }
        let now = CFAbsoluteTimeGetCurrent()
        queue.async {
            secCount += 1
            writeLocked(["type": "frame", "t": round3(now - start), "predict_ms": round3(predictMs),
                         "step_ms": round3(stepMs), "n": count, "thermal": thermal()])
        }
    }

    private static func tick() {
        let now = CFAbsoluteTimeGetCurrent()
        let fps = Double(secCount) / max(now - secStart, 0.001)
        writeLocked(["type": "sec", "t": round3(now - start), "fps": round3(fps), "thermal": thermal()])
        secCount = 0
        secStart = now
    }

    private static func write(_ obj: [String: Any]) {
        queue.async { writeLocked(obj) }
    }

    private static func writeLocked(_ obj: [String: Any]) {
        guard let handle, let data = try? JSONSerialization.data(withJSONObject: obj) else { return }
        handle.write(data)
        handle.write(Data([0x0A]))
    }

    private static func round3(_ v: Double) -> Double { (v * 1000).rounded() / 1000 }

    private static func deviceModel() -> String {
        var sys = utsname()
        uname(&sys)
        return withUnsafeBytes(of: &sys.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
    }
}
