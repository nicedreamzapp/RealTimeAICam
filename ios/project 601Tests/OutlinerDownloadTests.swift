@testable import RealTime_Ai_Cam
import CryptoKit
import Foundation
import Testing

/// QUALITY's outliner downloads from our server on QUALITY phones only (Matt 12/20: "Download on fast phones only"):
/// the rules, the checksum, resume and clean retry, against a stand-in server (no network).
struct OutlinerFetchRulesTests {
    @Test func onlyAQualityPhoneWithoutTheOutlinerFetches() {
        let now = Date()
        #expect(OutlinerFetchRules.shouldFetch(level: .quality, installed: false, outlinerOff: false, now: now, retryAfter: nil))
        #expect(!OutlinerFetchRules.shouldFetch(level: .fast, installed: false, outlinerOff: false, now: now, retryAfter: nil))
        #expect(!OutlinerFetchRules.shouldFetch(level: .basic, installed: false, outlinerOff: false, now: now, retryAfter: nil))
        #expect(!OutlinerFetchRules.shouldFetch(level: .quality, installed: true, outlinerOff: false, now: now, retryAfter: nil))
        #expect(!OutlinerFetchRules.shouldFetch(level: .quality, installed: false, outlinerOff: true, now: now, retryAfter: nil))
    }

    @Test func waitsOutThePauseAfterAFailure() {
        let now = Date()
        #expect(!OutlinerFetchRules.shouldFetch(level: .quality, installed: false, outlinerOff: false, now: now,
                                                retryAfter: now.addingTimeInterval(10)))
        #expect(OutlinerFetchRules.shouldFetch(level: .quality, installed: false, outlinerOff: false, now: now,
                                               retryAfter: now.addingTimeInterval(-1)))
    }

    @Test func pauseDoublesFrom30SecondsTo30Minutes() {
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 0) == 0)
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 1) == 30)
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 2) == 60)
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 3) == 120)
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 7) == 1800)
        #expect(OutlinerFetchRules.retryDelay(afterFailures: 40) == 1800)
    }

    @Test func manifestNamesStayInsideTheFolder() {
        #expect(OutlinerDownloader.isSafe("yoloe26s_pf.mlmodelc/weights/weight.bin"))
        #expect(OutlinerDownloader.isSafe("model.mil"))
        #expect(!OutlinerDownloader.isSafe("../evil"))
        #expect(!OutlinerDownloader.isSafe("a/../../evil"))
        #expect(!OutlinerDownloader.isSafe("/etc/passwd"))
        #expect(!OutlinerDownloader.isSafe("a//b"))
        #expect(!OutlinerDownloader.isSafe(""))
    }

    @Test func aQualityPickMadeBeforeTheDownloadIsMeasuredAgainOnceItArrives() {
        var r = PhoneSelfTestResult(level: .quality, spotterFps: 29, describerSeconds: 0.25, describerLevel: nil,
                                    describerLoadSeconds: nil, appVersion: "1.4.5 (55)", osVersion: "26.2", date: Date())
        #expect(!PhoneLevelRules.needsTest(stored: r, appVersion: "1.4.5 (55)", osVersion: "26.2", describerAvailable: true,
                                           outlinerAvailable: false))
        #expect(PhoneLevelRules.needsTest(stored: r, appVersion: "1.4.5 (55)", osVersion: "26.2", describerAvailable: true,
                                          outlinerAvailable: true))
        r.outlinerMs = 40
        #expect(!PhoneLevelRules.needsTest(stored: r, appVersion: "1.4.5 (55)", osVersion: "26.2", describerAvailable: true,
                                           outlinerAvailable: true))
        // A FAST phone never gets the outliner, and never measures again for it.
        r.level = .fast; r.outlinerMs = nil
        #expect(!PhoneLevelRules.needsTest(stored: r, appVersion: "1.4.5 (55)", osVersion: "26.2", describerAvailable: true,
                                           outlinerAvailable: true))
    }

    @Test func notDownloadedYetMeansQualityRunsAndFetches() {
        // No outliner timing (not on the phone yet) keeps a fast phone at QUALITY, which is what fetches it.
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: nil) == .quality)
        #expect(PhoneLevelRules.level(spotterFps: 29, describerSeconds: 0.25, outlinerMs: 300) == .fast)
    }
}

// MARK: - Stand-in server

/// Answers requests to one made-up host per test from a table, and counts what was asked for.
final class FakeModelServer: URLProtocol {
    struct Site { var files: [String: Data] = [:]; var status: [String: Int] = [:]; var asked: [String] = [] }
    private static let lock = NSLock()
    private static var sites: [String: Site] = [:]

    static func host() -> String { "t\(UUID().uuidString.prefix(8).lowercased()).test" }

    static func set(_ host: String, _ change: (inout Site) -> Void) {
        lock.lock(); var s = sites[host] ?? Site(); change(&s); sites[host] = s; lock.unlock()
    }

    static func asked(_ host: String) -> [String] { lock.lock(); defer { lock.unlock() }; return sites[host]?.asked ?? [] }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.host?.hasSuffix(".test") == true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, let host = url.host else { return }
        // Path after "/m/": the file's name in the folder.
        let name = url.path.components(separatedBy: "/m/").last ?? ""
        Self.lock.lock()
        Self.sites[host]?.asked.append(name)
        let site = Self.sites[host] ?? Site()
        Self.lock.unlock()
        let data = site.files[name]
        let code = site.status[name] ?? (data == nil ? 404 : 200)
        let response = HTTPURLResponse(url: url, statusCode: code, httpVersion: "HTTP/1.1", headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if code == 200, let data { client?.urlProtocol(self, didLoad: data) }
        client?.urlProtocolDidFinishLoading(self)
    }
}

struct OutlinerDownloadTests {
    let host = FakeModelServer.host()
    let root = FileManager.default.temporaryDirectory.appendingPathComponent("outliner-test-\(UUID().uuidString)")
    static let weights = Data((0 ..< 50_000).map { UInt8($0 % 251) })
    static let mil = Data("program(1.0)".utf8)
    static let weightsName = "yoloe26s_pf.mlmodelc/weights/weight.bin"
    static let milName = "yoloe26s_pf.mlmodelc/model.mil"

    var base: URL { URL(string: "https://\(host)/m/")! }

    static func hex(_ d: Data) -> String { SHA256.hash(data: d).map { String(format: "%02x", $0) }.joined() }

    /// Serves a two-file model; `badWeights` serves bytes that don't match the manifest's checksum.
    func serve(badWeights: Bool = false) {
        let manifest = VisionModelStore.Manifest(version: OutlinerStore.version, files: [
            .init(name: Self.milName, size: Int64(Self.mil.count), sha256: Self.hex(Self.mil)),
            .init(name: Self.weightsName, size: Int64(Self.weights.count), sha256: Self.hex(Self.weights)),
        ])
        var served = Self.weights
        if badWeights { served[10] ^= 0xFF }
        let json = try! JSONEncoder().encode(manifest)
        FakeModelServer.set(host) {
            $0.files = ["manifest.json": json, Self.milName: Self.mil, Self.weightsName: served]
            $0.status = [:]
        }
    }

    func downloader() -> OutlinerDownloader {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FakeModelServer.self]
        return OutlinerDownloader(base: base, root: root, session: URLSession(configuration: config), onWiFi: { true })
    }

    @Test func installsAVerifiedCopyInOneMove() async throws {
        serve()
        let d = downloader()
        let outcome = await d.fetchIfWanted(level: .quality, outlinerOff: false)
        #expect(outcome == .installed)
        #expect(OutlinerStore.isInstalled(root: root))
        let model = try #require(OutlinerStore.modelURL(root: root))
        #expect(model.lastPathComponent == "yoloe26s_pf.mlmodelc")
        #expect(try Data(contentsOf: model.appendingPathComponent("weights/weight.bin")) == Self.weights)
        #expect(!FileManager.default.fileExists(atPath: OutlinerStore.stagingURL(root: root).path))
        let backup = try OutlinerStore.installedURL(root: root).resourceValues(forKeys: [.isExcludedFromBackupKey])
        #expect(backup.isExcludedFromBackup == true)
        // Installed: asking again fetches nothing.
        let before = FakeModelServer.asked(host).count
        #expect(await d.fetchIfWanted(level: .quality, outlinerOff: false) == nil)
        #expect(FakeModelServer.asked(host).count == before)
    }

    @Test func fastAndBasicPhonesNeverDownloadIt() async {
        serve()
        let d = downloader()
        #expect(await d.fetchIfWanted(level: .fast, outlinerOff: false) == nil)
        #expect(await d.fetchIfWanted(level: .basic, outlinerOff: false) == nil)
        #expect(FakeModelServer.asked(host).isEmpty)
        #expect(!OutlinerStore.isInstalled(root: root))
    }

    @Test func aBadChecksumIsNeverInstalledAndIsFetchedCleanAfterThePause() async throws {
        serve(badWeights: true)
        let d = downloader()
        let t0 = Date()
        let outcome = await d.fetchIfWanted(level: .quality, outlinerOff: false, now: t0)
        guard case .failed(let why) = outcome else { Issue.record("expected a failure, got \(String(describing: outcome))"); return }
        #expect(why.contains("check"))
        #expect(!OutlinerStore.isInstalled(root: root))
        #expect(OutlinerStore.modelURL(root: root) == nil)
        // The bad file is thrown away; the good one waits in staging for the next try.
        let staging = OutlinerStore.stagingURL(root: root)
        #expect(!FileManager.default.fileExists(atPath: staging.appendingPathComponent(Self.weightsName).path))
        #expect(FileManager.default.fileExists(atPath: staging.appendingPathComponent(Self.milName).path))
        let pause = await d.pause
        #expect(pause.failures == 1)
        // 30 s from when the try failed (a moment after it started).
        let after = try #require(pause.retryAfter).timeIntervalSince(t0)
        #expect(after >= 30 && after < 35)
        // Within the pause: nothing is asked for.
        let asked = FakeModelServer.asked(host).count
        #expect(await d.fetchIfWanted(level: .quality, outlinerOff: false, now: t0.addingTimeInterval(10)) == nil)
        #expect(FakeModelServer.asked(host).count == asked)
        // After it, with the server fixed: only the missing file is fetched again, and it installs.
        serve()
        let next = await d.fetchIfWanted(level: .quality, outlinerOff: false, now: t0.addingTimeInterval(36))
        #expect(next == .installed)
        let retried = Array(FakeModelServer.asked(host).dropFirst(asked))
        #expect(retried == ["manifest.json", Self.weightsName])
        #expect(await d.pause.failures == 0)
    }

    @Test func aCutOffDownloadKeepsTheFilesItAlreadyHas() async throws {
        serve()
        let staging = OutlinerStore.stagingURL(root: root)
        let weights = staging.appendingPathComponent(Self.weightsName)
        try FileManager.default.createDirectory(at: weights.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Self.weights.write(to: weights)
        // A half file of the other one is fetched again whole.
        try Data("prog".utf8).write(to: staging.appendingPathComponent(Self.milName))
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == .installed)
        #expect(FakeModelServer.asked(host) == ["manifest.json", Self.milName])
    }

    @Test func aServerErrorFailsCleanly() async {
        serve()
        FakeModelServer.set(host) { $0.status["manifest.json"] = 503 }
        let outcome = await downloader().fetchIfWanted(level: .quality, outlinerOff: false)
        guard case .failed(let why) = outcome else { Issue.record("expected a failure"); return }
        #expect(why.contains("503"))
        #expect(!OutlinerStore.isInstalled(root: root))
    }

    @Test func aManifestThatPointsOutsideTheFolderIsRefused() async throws {
        let bad = VisionModelStore.Manifest(version: "x", files: [.init(name: "../escape.bin", size: 4, sha256: String(repeating: "a", count: 64))])
        FakeModelServer.set(host) { $0.files = ["manifest.json": try! JSONEncoder().encode(bad)] }
        let outcome = await downloader().fetchIfWanted(level: .quality, outlinerOff: false)
        #expect(outcome == .failed("bad manifest"))
        #expect(FakeModelServer.asked(host) == ["manifest.json"])
    }

    @Test func anOlderModelVersionIsThrownAway() async throws {
        serve()
        let old = root.appendingPathComponent("outliner-yoloe26s-v0", isDirectory: true)
        try FileManager.default.createDirectory(at: old, withIntermediateDirectories: true)
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == .installed)
        #expect(!FileManager.default.fileExists(atPath: old.path))
    }

    @Test func theRealDownloadIsWiFiOnly() async {
        let config = await OutlinerDownloader.shared.sessionConfiguration
        #expect(!config.allowsCellularAccess)
        #expect(!config.allowsExpensiveNetworkAccess)
        #expect(!config.allowsConstrainedNetworkAccess)
    }

    @Test func aModelThatWontLoadIsThrownAwayToBeFetchedAgain() async {
        serve()
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == .installed)
        OutlinerStore.deleteInstalled(root: root)
        #expect(!OutlinerStore.isInstalled(root: root))
    }

    @Test func offWiFiItWaitsWithoutFailingAndStartsWhenWiFiComesBack() async {
        serve()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FakeModelServer.self]
        let wifi = WiFiFlag()
        let d = OutlinerDownloader(base: base, root: root, session: URLSession(configuration: config), onWiFi: { wifi.on })
        #expect(await d.fetchIfWanted(level: .quality, outlinerOff: false) == .waitingForWiFi)
        #expect(FakeModelServer.asked(host).isEmpty)
        let p = await d.pause
        #expect(p.failures == 0 && p.retryAfter == nil)
        #expect(await d.isWaitingForWiFi)
        wifi.on = true
        await d.wifiCameBack()
        #expect(OutlinerStore.isInstalled(root: root))
        #expect(await !d.isWaitingForWiFi)
    }

    @Test func aCopyThatChecksOutButWontLoadIsKeptAndNotFetchedAgainThisVersion() async throws {
        serve()
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == .installed)
        #expect(OutlinerStore.verifyInstalled(root: root))
        let defaults = try #require(UserDefaults(suiteName: "outliner-test-\(UUID().uuidString)"))
        #expect(OutlinerStore.isUsable(defaults: defaults, appVersion: "1.4.5 (57)"))
        OutlinerStore.markUnusable(defaults: defaults, appVersion: "1.4.5 (57)")
        #expect(!OutlinerStore.isUsable(defaults: defaults, appVersion: "1.4.5 (57)"))
        #expect(OutlinerStore.isUsable(defaults: defaults, appVersion: "1.4.6 (58)"))   // a new app version tries again
        // Installed (so never fetched again), just not used.
        let before = FakeModelServer.asked(host).count
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == nil)
        #expect(FakeModelServer.asked(host).count == before)
    }

    @Test func aDamagedCopyFailsTheRecheck() async throws {
        serve()
        #expect(await downloader().fetchIfWanted(level: .quality, outlinerOff: false) == .installed)
        let w = OutlinerStore.installedURL(root: root).appendingPathComponent(Self.weightsName)
        var bytes = try Data(contentsOf: w); bytes[5] ^= 0xFF; try bytes.write(to: w)
        #expect(!OutlinerStore.verifyInstalled(root: root))
    }

    @Test func theAppPointsAtOurOwnServer() {
        #expect(OutlinerStore.remoteBase.absoluteString == "https://ineedhemp.com/models/rtcam/outliner-yoloe26s-v1/")
    }
}

final class WiFiFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false
    var on: Bool {
        get { lock.lock(); defer { lock.unlock() }; return value }
        set { lock.lock(); value = newValue; lock.unlock() }
    }
}
