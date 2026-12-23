import Foundation
import Network

/// Where QUALITY's outliner (YOLOE-26s, see Outliner) lives on the phone, and how it gets there (Matt 12/20:
/// "Download on fast phones only").
///
/// The model is not in the app, so the App Store download does not grow by its ~24 MB. It is fetched the first time
/// the team needs it at QUALITY, which only a phone whose self-test picks QUALITY ever reaches (PhoneLevel); FAST and
/// BASIC phones never fetch it. It comes from our own server (ineedhemp.com, beside the describer models), one
/// compiled Core ML folder listed file by file in a manifest.json with each file's size and SHA-256, like
/// VisionModelStore. Saliency stands in until it is on the phone. Once it is, it is as offline as the rest.
enum OutlinerStore {
    /// A new model gets a new folder name (on the server and the phone), so an old copy is never mixed with a new one.
    static let version = "outliner-yoloe26s-v1"
    static let remoteBase = URL(string: "https://ineedhemp.com/models/rtcam/\(version)/")!
    /// The compiled model's folder name inside the version folder.
    static var modelFolderName: String { Outliner.modelName + ".mlmodelc" }

    /// `<Application Support>/Outliner`, holding one folder per version (and its `.partial` while it downloads).
    static var root: URL {
        let fm = FileManager.default
        let dir = (try? fm.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
            ?? fm.temporaryDirectory
        return dir.appendingPathComponent("Outliner", isDirectory: true)
    }

    static func installedURL(root: URL = root) -> URL { root.appendingPathComponent(version, isDirectory: true) }
    static func stagingURL(root: URL = root) -> URL { root.appendingPathComponent(version + ".partial", isDirectory: true) }

    /// True when every file in the installed folder's manifest is there at its size (hashes were checked at install).
    static func isInstalled(root: URL = root) -> Bool { VisionModelStore.isComplete(at: installedURL(root: root)) }

    /// The compiled model to load, or nil while it is not on the phone.
    static func modelURL(root: URL = root) -> URL? {
        guard isInstalled(root: root), isUsable() else { return nil }
        return installedURL(root: root).appendingPathComponent(modelFolderName, isDirectory: true)
    }

    // MARK: Won't load on this phone

    static let unusableKey = "outlinerUnusableForApp"
    static var appVersion: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "?") (\(info?["CFBundleVersion"] as? String ?? "?"))"
    }

    /// False when a checked-good copy would not load on this phone with this app version: saliency until the next
    /// app version (which may carry a model or a Core ML that loads it), never fetched again meanwhile.
    static func isUsable(defaults: UserDefaults = .standard, appVersion: String = appVersion) -> Bool {
        defaults.string(forKey: unusableKey) != appVersion
    }

    static func markUnusable(defaults: UserDefaults = .standard, appVersion: String = appVersion) {
        defaults.set(appVersion, forKey: unusableKey)
    }

    /// Every installed file still matches its manifest's size and SHA-256 (a slow check: only after a failed load).
    static func verifyInstalled(root: URL = root) -> Bool {
        let folder = installedURL(root: root)
        guard let manifest = VisionModelStore.readManifest(at: folder) else { return false }
        return manifest.files.allSatisfy { f in
            let url = folder.appendingPathComponent(f.name)
            guard VisionModelStore.fileSize(at: url) == f.size, let want = f.sha256,
                  let have = try? VisionModelStore.sha256Hex(of: url) else { return false }
            return have == want.lowercased()
        }
    }

    /// Throws away the installed copy (it would not load), so the next QUALITY need fetches it again.
    static func deleteInstalled(root: URL = root) {
        try? FileManager.default.removeItem(at: installedURL(root: root))
    }

    /// Throws away every other version (an older model left by an app update) and any half download of them.
    static func removeOtherVersions(root: URL = root) {
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: root.path) else { return }
        for name in names where name != version && name != version + ".partial" {
            try? fm.removeItem(at: root.appendingPathComponent(name))
        }
    }
}

/// When to fetch and when to try again: plain logic, unit tested (OutlinerDownloadTests).
enum OutlinerFetchRules {
    /// Only a phone at QUALITY right now (never above its self-test's pick), with no outliner on it yet, and not
    /// waiting out a pause after a failed try.
    static func shouldFetch(level: PhoneLevel, installed: Bool, outlinerOff: Bool, now: Date, retryAfter: Date?) -> Bool {
        guard level == .quality, !installed, !outlinerOff else { return false }
        if let retryAfter, now < retryAfter { return false }
        return true
    }

    /// Pause after the n-th failure in a row: 30 s, doubling, at most 30 min. Clean retries; saliency meanwhile.
    static func retryDelay(afterFailures n: Int) -> TimeInterval {
        guard n > 0 else { return 0 }
        return min(30 * pow(2, Double(n - 1)), 1800)
    }
}

/// Fetches the outliner once, in the background, never more than one at a time. Files already complete in the
/// staging folder from a cut-off try are kept (a resume, file by file); a file of the wrong size is fetched again
/// whole; every file must match its SHA-256 before the folder is moved into place in one step, and a file that fails
/// its check is thrown away so the next try fetches it clean. Wi-Fi only (Matt 12/23, "Yes, all of it"): never
/// cellular, a personal hotspot or Low Data Mode, since nobody pressed a button for this one; it waits for Wi-Fi.
/// Nothing about the person is sent.
actor OutlinerDownloader {
    static let shared = OutlinerDownloader()
    /// Posted (on any thread) once the outliner is installed and can be loaded.
    nonisolated static let readyNotification = Notification.Name("rtcam.outlinerReady")

    enum Outcome: Equatable { case installed, alreadyInstalled, failed(String), waitingForWiFi }

    private let base: URL
    private let root: URL
    private let session: URLSession
    private var running = false
    private var failures = 0
    private var retryAfter: Date?

    /// Whether the phone is on Wi-Fi now (not cellular, a hotspot or Low Data Mode). Tests pass their own.
    private let onWiFi: @Sendable () -> Bool
    /// The last request, fetched again by itself when Wi-Fi comes back.
    private var waiting: (level: PhoneLevel, outlinerOff: Bool)?

    init(base: URL = OutlinerStore.remoteBase, root: URL = OutlinerStore.root, session: URLSession? = nil,
         onWiFi: (@Sendable () -> Bool)? = nil) {
        self.base = base
        self.root = root
        self.onWiFi = onWiFi ?? { WiFiWatch.shared.onWiFi }
        if let session {
            self.session = session
        } else {
            let config = URLSessionConfiguration.default
            config.allowsCellularAccess = false
            config.allowsExpensiveNetworkAccess = false
            config.allowsConstrainedNetworkAccess = false
            config.waitsForConnectivity = false   // it is only started on Wi-Fi (WiFiWatch)
            config.timeoutIntervalForRequest = 60
            config.timeoutIntervalForResource = 30 * 60
            self.session = URLSession(configuration: config)
        }
    }

    /// The team at `level` would use the outliner: start fetching it if the rules say so. Returns at once.
    nonisolated func request(level: PhoneLevel, outlinerOff: Bool) {
        Task { await self.fetchIfWanted(level: level, outlinerOff: outlinerOff) }
    }

    /// Fetches when the rules say so; nil when it did nothing (not wanted, pausing, or already running).
    @discardableResult
    func fetchIfWanted(level: PhoneLevel, outlinerOff: Bool, now: Date = Date()) async -> Outcome? {
        let installed = OutlinerStore.isInstalled(root: root)
        guard !running, OutlinerFetchRules.shouldFetch(level: level, installed: installed, outlinerOff: outlinerOff,
                                                        now: now, retryAfter: retryAfter) else { return nil }
        // Not on Wi-Fi: no try, no failure, no pause; it starts by itself the moment Wi-Fi comes back.
        guard onWiFi() else {
            waiting = (level, outlinerOff)
            WiFiWatch.shared.onNextWiFi { [weak self] in
                Task { await self?.wifiCameBack() }
            }
            return .waitingForWiFi
        }
        waiting = nil
        running = true
        defer { running = false }
        TeamLog.log(["event": "outliner_download", "state": "start", "try": failures + 1])
        let started = Date()
        var outcome = await fetch()
        // A dropped network while the phone still says Wi-Fi is a real failure (pause as usual), so it can't loop.
        if outcome == .waitingForWiFi && onWiFi() { outcome = .failed("network dropped on Wi-Fi") }
        switch outcome {
        case .installed, .alreadyInstalled:
            failures = 0
            retryAfter = nil
            TeamLog.log(["event": "outliner_download", "state": "installed",
                         "s": (Date().timeIntervalSince(started) * 10).rounded() / 10])
            NotificationCenter.default.post(name: Self.readyNotification, object: nil)
        case .waitingForWiFi:
            // The network went away mid-download: not the server's fault, no pause; on with the next Wi-Fi.
            waiting = (level, outlinerOff)
            WiFiWatch.shared.onNextWiFi { [weak self] in Task { await self?.wifiCameBack() } }
        case .failed(let why):
            failures += 1
            // The pause counts from when the try failed, not from when it started.
            let failedAt = now.addingTimeInterval(Date().timeIntervalSince(started))
            retryAfter = failedAt.addingTimeInterval(OutlinerFetchRules.retryDelay(afterFailures: failures))
            TeamLog.log(["event": "outliner_download", "state": "failed", "why": why, "failures": failures,
                         "retry_s": OutlinerFetchRules.retryDelay(afterFailures: failures)])
        }
        return outcome
    }

    /// The session's settings (tests check it is Wi-Fi only).
    var sessionConfiguration: URLSessionConfiguration { session.configuration }

    /// Wi-Fi is back: fetch what was waiting for it.
    func wifiCameBack() async {
        guard let w = waiting else { return }
        await fetchIfWanted(level: w.level, outlinerOff: w.outlinerOff)
    }

    /// Something is waiting for Wi-Fi (tests).
    var isWaitingForWiFi: Bool { waiting != nil }

    /// Failures in a row so far and when the next try may start (for tests and the log).
    var pause: (failures: Int, retryAfter: Date?) { (failures, retryAfter) }

    private func fetch() async -> Outcome {
        if OutlinerStore.isInstalled(root: root) { return .alreadyInstalled }
        let fm = FileManager.default
        let staging = OutlinerStore.stagingURL(root: root)
        let final = OutlinerStore.installedURL(root: root)
        do {
            OutlinerStore.removeOtherVersions(root: root)
            let manifestData = try await data(base.appendingPathComponent(VisionModelStore.manifestName))
            let manifest = try JSONDecoder().decode(VisionModelStore.Manifest.self, from: manifestData)
            guard !manifest.files.isEmpty, manifest.files.allSatisfy({ ($0.sha256 ?? "").count == 64 && Self.isSafe($0.name) })
            else { throw Failure("bad manifest") }
            try fm.createDirectory(at: staging, withIntermediateDirectories: true)
            Self.excludeFromBackup(root)   // the half download and the model never go into iCloud backups
            for file in manifest.files {
                let dest = staging.appendingPathComponent(file.name)
                if VisionModelStore.fileSize(at: dest) == file.size { continue }   // kept from a cut-off try
                try? fm.removeItem(at: dest)
                let temp = try await download(base.appendingPathComponent(file.name))
                defer { try? fm.removeItem(at: temp) }   // gone whether or not the move worked
                try fm.createDirectory(at: dest.deletingLastPathComponent(), withIntermediateDirectories: true)
                try fm.moveItem(at: temp, to: dest)
            }
            for file in manifest.files {
                let url = staging.appendingPathComponent(file.name)
                guard VisionModelStore.fileSize(at: url) == file.size else {
                    try? fm.removeItem(at: url)
                    throw Failure("\(file.name) wrong size")
                }
                let hash = try VisionModelStore.sha256Hex(of: url)
                guard hash == file.sha256?.lowercased() else {
                    try? fm.removeItem(at: url)   // never trusted next time: fetched clean
                    throw Failure("\(file.name) failed its check")
                }
            }
            try manifestData.write(to: staging.appendingPathComponent(VisionModelStore.manifestName), options: .atomic)
            if fm.fileExists(atPath: final.path) { try fm.removeItem(at: final) }
            try fm.moveItem(at: staging, to: final)
            Self.excludeFromBackup(final)   // fetched again on a restored phone if it needs it
            return OutlinerStore.isInstalled(root: root) ? .installed : .failed("not complete after install")
        } catch let f as Failure {
            return .failed(f.why)
        } catch let e as URLError where Self.connectivityCodes.contains(e.code) {
            return .waitingForWiFi
        } catch {
            return .failed(error.localizedDescription)
        }
    }

    static func excludeFromBackup(_ url: URL) {
        var u = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? u.setResourceValues(values)
    }

    /// Errors that mean "no usable network right now", not a broken server or file.
    static let connectivityCodes: Set<URLError.Code> = [.notConnectedToInternet, .networkConnectionLost, .dataNotAllowed,
                                                        .internationalRoamingOff, .callIsActive]

    /// A manifest name stays inside the folder: relative, no "..", no empty parts.
    static func isSafe(_ name: String) -> Bool {
        let parts = name.split(separator: "/", omittingEmptySubsequences: false)
        return !name.hasPrefix("/") && !parts.isEmpty && parts.allSatisfy { !$0.isEmpty && $0 != "." && $0 != ".." }
    }

    private struct Failure: Error { let why: String; init(_ why: String) { self.why = why } }

    private func data(_ url: URL) async throws -> Data {
        let (d, response) = try await session.data(from: url)
        try Self.checkStatus(response, url)
        return d
    }

    /// Downloads to a temporary file of our own (the session's is deleted when the call returns).
    private func download(_ url: URL) async throws -> URL {
        let (temp, response) = try await session.download(from: url)
        let mine = FileManager.default.temporaryDirectory.appendingPathComponent("outliner-" + UUID().uuidString)
        try FileManager.default.moveItem(at: temp, to: mine)
        do { try Self.checkStatus(response, url) } catch { try? FileManager.default.removeItem(at: mine); throw error }
        return mine
    }

    private static func checkStatus(_ response: URLResponse, _ url: URL) throws {
        if let http = response as? HTTPURLResponse, !(200 ..< 300).contains(http.statusCode) {
            throw Failure("server answered \(http.statusCode) for \(url.lastPathComponent)")
        }
    }
}

/// Watches the network path: Wi-Fi (or wired) that is neither expensive (cellular, a hotspot) nor constrained (Low
/// Data Mode). Calls waiting jobs once when that comes back.
final class WiFiWatch: @unchecked Sendable {
    static let shared = WiFiWatch()
    private let monitor = NWPathMonitor()
    private let lock = NSLock()
    private var ok = false
    private var waiters: [() -> Void] = []

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let good = path.status == .satisfied && !path.isExpensive && !path.isConstrained
            guard let self else { return }
            lock.lock()
            ok = good
            let run = good ? waiters : []
            if good { waiters = [] }
            lock.unlock()
            run.forEach { $0() }
        }
        monitor.start(queue: DispatchQueue(label: "rtcam.wifiwatch", qos: .utility))
    }

    var onWiFi: Bool { lock.lock(); defer { lock.unlock() }; return ok }

    /// Runs `job` once, the next time Wi-Fi is there (at once if it is now). Only one waiter is kept.
    func onNextWiFi(_ job: @escaping () -> Void) {
        lock.lock()
        if ok { lock.unlock(); job(); return }
        waiters = [job]
        lock.unlock()
    }
}
