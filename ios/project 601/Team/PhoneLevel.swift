import Foundation

// How much the team does on this phone (Matt 12/19): "it's androids too so we need to really make the app smart
// and know what to do with any particular phone", and "especially on slower phones we need to make hybrids and
// quality ones".
//
// The phone is measured, never looked up by name: a short silent self-test times the 601 and one describer answer,
// and the numbers pick the level. The same rules port to Android as they are. Everything in this file is plain
// logic with no camera, model or clock of its own, so it is unit tested (PhoneLevelTests). The self-test that feeds
// it is PhoneSelfTest.

/// What the team does beside the 601.
enum PhoneLevel: String, Codable, CaseIterable, Comparable {
    /// The 601 only; the team is off.
    case basic
    /// The 601 at full speed; the describer is asked only about the ONE unknown nearest the middle of the screen.
    case fast
    /// The whole team: YOLOE outlines every thing (Outliner, OutlineTrim), the 601 names its own, and the describer
    /// names the rest, nearest the middle first. Saliency stands in while YOLOE loads.
    case quality

    private var rank: Int {
        switch self {
        case .basic: 0
        case .fast: 1
        case .quality: 2
        }
    }

    static func < (a: PhoneLevel, b: PhoneLevel) -> Bool { a.rank < b.rank }

    var lower: PhoneLevel {
        switch self {
        case .quality: .fast
        case .fast, .basic: .basic
        }
    }

    var higher: PhoneLevel {
        switch self {
        case .basic: .fast
        case .fast, .quality: .quality
        }
    }
}

/// The cutoffs. Measured 12/18-12/19 on our two test phones:
/// - iPhone 18 Pro Max: 601 about 29 fps live, describer about 0.25 s per name.
/// - iPhone 12 Pro Max: 601 about 30 fps live, describer about 2.5 s per name.
/// So the 18 lands on QUALITY and the 12 on FAST; a phone whose describer takes over 5 s, or whose 601 can't reach
/// 20 fps, runs the 601 alone.
enum PhoneLevelRules {
    /// A describer answer this quick or quicker: the whole team (QUALITY).
    static let qualityMaxDescriberSeconds = 0.8
    /// Up to this: FAST (one ask, the thing in the middle). Slower: BASIC.
    static let fastMaxDescriberSeconds = 5.0
    /// The 601 under this many frames a second has no room for anything beside it: BASIC.
    static let minSpotterFps = 20.0

    /// Live: the spotter under this for `stepDownAfter` seconds (or the phone hot that long): one level down.
    static let stepDownFps = 20.0
    static let stepDownAfter: TimeInterval = 5
    /// Live: cool (nominal or fair) and the spotter over this for `stepUpAfter` seconds (longer after slow step downs,
    /// see `maxStepUpAfter`): one level up, never above what the self-test picked.
    static let stepUpFps = 25.0
    static let stepUpAfter: TimeInterval = 60
    /// Each step down for a slow 601 (not heat) this session doubles the wait before stepping back up, up to this:
    /// when the team itself is what slows the 601, the level must not flip every minute and lose every name.
    static let maxStepUpAfter: TimeInterval = 960
    /// QUALITY's outliner (YOLOE, see Outliner) taking longer than this a frame counts as slow, like the 601 under
    /// 20 fps: for `stepDownAfter` seconds and the level drops to FAST, which never loads it. The iPhone 12 takes
    /// about 480 ms (it never reaches QUALITY anyway); new phones a small fraction of this.
    static let maxOutlinerMs = 250.0

    /// The level for the self-test's numbers. `describerSeconds` nil = no describer could be timed (no model on the
    /// phone, or it failed): the 601 alone. `outlinerMs`: one YOLOE frame, timed only when the rest says QUALITY;
    /// over `maxOutlinerMs` caps the phone at FAST, so it doesn't step up to QUALITY and straight back down forever.
    /// Nil = not timed (the outliner is not downloaded yet): QUALITY, which fetches it; saliency stands in meanwhile.
    static func level(spotterFps: Double, describerSeconds: Double?, outlinerMs: Double? = nil) -> PhoneLevel {
        guard spotterFps >= minSpotterFps, let s = describerSeconds, s > 0 else { return .basic }
        if s <= qualityMaxDescriberSeconds { return PhoneLevelGovernor.outlinerSlow(outlinerMs) ? .fast : .quality }
        if s <= fastMaxDescriberSeconds { return .fast }
        return .basic
    }

    /// Whether the self-test may run now: a hot phone, Low Power Mode or the app in the background would time
    /// the moment, not the phone. Not now = no result saved, tried again on the next launch.
    static func canTest(thermal: ProcessInfo.ThermalState, lowPower: Bool, active: Bool) -> Bool {
        active && !lowPower && thermal != .serious && thermal != .critical
    }

    /// Whether a result is kept until the next update. A BASIC that came only from the describer's time (the 601 was
    /// quick and the describer did answer) is used for this session but measured again on the next launch: one slow
    /// moment must not leave a working phone silent on unknown things for months.
    static func shouldSave(_ r: PhoneSelfTestResult) -> Bool {
        !(r.level == .basic && r.spotterFps >= minSpotterFps && r.describerSeconds != nil)
    }

    /// Whether the self-test must run (again): never run, the app or the OS changed, last time there was no
    /// describer to time and now there is one (so the level can rise once a model arrives), or a QUALITY pick made
    /// before the outliner was downloaded and it is on the phone now (so a phone too slow for it is capped at FAST).
    static func needsTest(stored: PhoneSelfTestResult?, appVersion: String, osVersion: String,
                          describerAvailable: Bool, outlinerAvailable: Bool = false) -> Bool {
        guard let stored else { return true }
        if stored.appVersion != appVersion || stored.osVersion != osVersion { return true }
        if stored.level == .quality && stored.outlinerMs == nil && outlinerAvailable { return true }
        return stored.describerSeconds == nil && describerAvailable
    }
}

/// What the self-test measured, kept on the phone (UserDefaults) until the app or the OS changes.
struct PhoneSelfTestResult: Codable, Equatable {
    var level: PhoneLevel
    /// The 601 on a bundled still: frames a second (resize + model), the median of a few.
    var spotterFps: Double
    /// One warm describer answer on a bundled crop, in seconds (not loading the model or the cold first answer). Nil = not timed.
    var describerSeconds: Double?
    /// Which model level answered (sharp, balanced...), and how long loading it took.
    var describerLevel: String?
    var describerLoadSeconds: Double?
    /// One warm YOLOE frame in ms, timed only when the phone otherwise qualifies for QUALITY. Nil = not timed.
    var outlinerMs: Double? = nil
    var appVersion: String
    var osVersion: String
    var date: Date
}

/// Live, while the camera runs: steps the level down when the phone is hot or the 601 falls behind, and back up
/// when it has been cool and quick for a minute, never above the self-test's level (`ceiling`).
struct PhoneLevelGovernor {
    private(set) var ceiling: PhoneLevel
    private(set) var level: PhoneLevel
    /// Since when the phone has been hot or slow without a break (nil = it isn't).
    private(set) var badSince: TimeInterval?
    /// Since when it has been cool and quick without a break.
    private(set) var goodSince: TimeInterval?
    private var lastFeed: TimeInterval?
    /// Step downs this session for a slow 601 (not heat); each one doubles `stepUpWait`.
    private(set) var slowStepDowns = 0

    /// How long cool and quick must last before the next step up.
    var stepUpWait: TimeInterval {
        min(PhoneLevelRules.maxStepUpAfter, PhoneLevelRules.stepUpAfter * pow(2, Double(slowStepDowns)))
    }
    /// A gap this long between readings (camera paused, another screen) starts both clocks over.
    var maxFeedGap: TimeInterval = 1.5

    init(ceiling: PhoneLevel) {
        self.ceiling = ceiling
        level = ceiling
    }

    /// A new self-test result: the level starts over at it.
    mutating func setCeiling(_ c: PhoneLevel) {
        ceiling = c
        level = c
        badSince = nil
        goodSince = nil
    }

    enum Step: Equatable { case down(PhoneLevel), up(PhoneLevel) }

    static func isHot(_ t: ProcessInfo.ThermalState) -> Bool { t == .serious || t == .critical }

    /// Whether the outliner's time a frame is too slow for QUALITY (nil = it isn't running).
    static func outlinerSlow(_ ms: Double?) -> Bool { (ms ?? 0) > PhoneLevelRules.maxOutlinerMs }

    /// One reading: the spotter's frames a second, the thermal state, and at QUALITY the outliner's time a frame
    /// (nil when it isn't running). Returns the step taken, if any.
    mutating func update(now: TimeInterval, spotterFps fps: Double, thermal: ProcessInfo.ThermalState,
                         outlinerMs: Double? = nil) -> Step? {
        if let last = lastFeed, now - last > maxFeedGap { badSince = nil; goodSince = nil }
        lastFeed = now

        let slowOutliner = level == .quality && Self.outlinerSlow(outlinerMs)
        let bad = Self.isHot(thermal) || fps < PhoneLevelRules.stepDownFps || slowOutliner
        let good = !Self.isHot(thermal) && fps > PhoneLevelRules.stepUpFps && !slowOutliner
        if bad { badSince = badSince ?? now } else { badSince = nil }
        if good { goodSince = goodSince ?? now } else { goodSince = nil }

        if let since = badSince, now - since >= PhoneLevelRules.stepDownAfter - 1e-6, level > .basic {
            level = level.lower
            if !Self.isHot(thermal) { slowStepDowns += 1 }
            badSince = now   // another step needs another full stretch
            goodSince = nil
            return .down(level)
        }
        if let since = goodSince, now - since >= stepUpWait - 1e-6, level < ceiling {
            level = level.higher
            goodSince = now
            return .up(level)
        }
        return nil
    }
}

/// The level the camera uses right now, for every screen (one per app). The self-test sets the ceiling; the camera
/// feeds readings while it runs. Any thread.
final class PhoneLevels: @unchecked Sendable {
    static let shared = PhoneLevels()

    private let lock = NSLock()
    private var governor: PhoneLevelGovernor?
    private var forced: PhoneLevel?
    private var testing = false

    init() {
        #if DEBUG
        // `-phoneLevel quality|fast|basic`: this level, fixed (no self-test pick, no live steps).
        let args = ProcessInfo.processInfo.arguments
        if let i = args.firstIndex(of: "-phoneLevel"), i + 1 < args.count {
            forced = PhoneLevel(rawValue: args[i + 1].lowercased())
        }
        #endif
    }

    var forcedLevel: PhoneLevel? { lock.lock(); defer { lock.unlock() }; return forced }

    /// What the team may do now. BASIC while the self-test runs (it uses the describer itself) and until a first
    /// result exists.
    var level: PhoneLevel {
        lock.lock(); defer { lock.unlock() }
        if let forced { return forced }
        if testing { return .basic }
        return governor?.level ?? .basic
    }

    func setTesting(_ on: Bool) { lock.lock(); testing = on; lock.unlock() }

    func adopt(_ result: PhoneSelfTestResult) {
        lock.lock()
        if governor == nil { governor = PhoneLevelGovernor(ceiling: result.level) } else { governor?.setCeiling(result.level) }
        lock.unlock()
    }

    /// One reading from the camera (and, at QUALITY, the outliner's time a frame). Steps are written to the team log.
    func feed(spotterFps: Double, thermal: ProcessInfo.ThermalState, now: TimeInterval, outlinerMs: Double? = nil) {
        lock.lock()
        guard forced == nil, !testing, var g = governor else { lock.unlock(); return }
        let step = g.update(now: now, spotterFps: spotterFps, thermal: thermal, outlinerMs: outlinerMs)
        governor = g
        let ceiling = g.ceiling
        lock.unlock()
        guard let step else { return }
        let (dir, to): (String, PhoneLevel) = switch step {
        case let .down(l): ("down", l)
        case let .up(l): ("up", l)
        }
        TeamLog.log(["event": "phone_level_step", "dir": dir, "level": to.rawValue, "ceiling": ceiling.rawValue,
                     "spotter_fps": (spotterFps * 10).rounded() / 10, "thermal": thermal.rawValue,
                     "outliner_ms": outlinerMs.map { $0.rounded() as Any } ?? NSNull()])
    }
}
