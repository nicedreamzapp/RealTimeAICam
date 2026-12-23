import CoreGraphics
import Foundation
import Vision

// The team (Matt 12/18, approved plan): "1. The spotter watches constantly and calls out what it knows,
// instantly: 'chair, on your left.' 2. When the spotter sees something it doesn't have a name for, it points
// at it and asks the describer, 'what's this?' A second later the describer answers: 'a blender.' 3. Every
// time the describer names something new, we save that picture and the name. Later we use those saved
// pictures to teach the spotter."
//
// Everything in this file is plain logic with no camera, model or clock of its own, so every rule here has a
// unit test (TeamLogicTests). Boxes are normalised 0...1 with the origin at the top left, the same space as
// YOLODetection.rect.

enum TeamGeometry {
    static func area(_ r: CGRect) -> CGFloat { max(0, r.width) * max(0, r.height) }

    static func iou(_ a: CGRect, _ b: CGRect) -> CGFloat {
        let i = a.intersection(b)
        guard !i.isNull else { return 0 }
        let inter = area(i)
        let union = area(a) + area(b) - inter
        return union > 0 ? inter / union : 0
    }

    /// How much of `a` is covered by `b` (0...1).
    static func covered(_ a: CGRect, by b: CGRect) -> CGFloat {
        let i = a.intersection(b)
        guard !i.isNull, area(a) > 0 else { return 0 }
        return area(i) / area(a)
    }

    /// A salient box is "already known" when the 601 has a box on the same thing: they overlap (IoU >= 0.3),
    /// or a 601 box of about the same size covers most of it. A 601 box much bigger than the salient one (a
    /// Table, a Countertop, a Person) does NOT hide what sits on the table or in the hand: that is the main
    /// thing the team is for. And a small 601 box inside a big salient one (a cup on an unknown appliance)
    /// does not make the big one known either.
    static func isKnown(_ salient: CGRect, spotter: [CGRect], iouLimit: CGFloat = 0.3, coverLimit: CGFloat = 0.6,
                        maxAreaRatio: CGFloat = 4) -> Bool {
        let a = area(salient)
        return spotter.contains { s in
            iou(salient, s) >= iouLimit
                || (covered(salient, by: s) >= coverLimit && area(s) <= a * maxAreaRatio)
        }
    }

    /// Salient boxes worth asking about: not too small to see, not so big they are the whole scene (a wall,
    /// the floor), and not something the 601 already named.
    static func unknownCandidates(salient: [CGRect], spotter: [CGRect],
                                  minArea: CGFloat = 0.01, maxArea: CGFloat = 0.6) -> [CGRect] {
        salient.filter { r in
            let a = area(r)
            return a >= minArea && a <= maxArea && !isKnown(r, spotter: spotter)
        }
    }

    /// Bigger and nearer the middle asks first: area times how central it is.
    static func priority(_ r: CGRect) -> CGFloat {
        let d = hypot(r.midX - 0.5, r.midY - 0.5) / hypot(0.5, 0.5)   // 0 centre ... 1 corner
        return area(r) * (1 - 0.7 * min(1, d))
    }

    /// The track whose box centre is nearest the middle of the frame.
    static func nearestCenter(_ tracks: [UnknownTracker.Track]) -> UnknownTracker.Track? {
        tracks.min { hypot($0.rect.midX - 0.5, $0.rect.midY - 0.5) < hypot($1.rect.midX - 0.5, $1.rect.midY - 0.5) }
    }

    /// The crop handed to the describer: the box plus a margin of context on every side, kept inside the frame.
    static func cropRect(_ r: CGRect, margin: CGFloat = 0.15) -> CGRect {
        let dx = r.width * margin, dy = r.height * margin
        return r.insetBy(dx: -dx, dy: -dy).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
    }

    /// See FrameSpace.needsQuarterTurn.
    static func needsQuarterTurn(width: Int, height: Int, isPortrait: Bool) -> Bool {
        FrameSpace.needsQuarterTurn(width: width, height: height, isPortrait: isPortrait)
    }

    /// Vision's boxes have their origin at the bottom left; ours at the top left.
    static func fromVision(_ r: CGRect) -> CGRect {
        CGRect(x: r.minX, y: 1 - r.maxY, width: r.width, height: r.height)
    }
}

/// How a thing looks (Matt 12/22: names stuck to the wrong things as the camera moved, "it's still saying it's a
/// toilet" while pointed at a hairbrush). A name is kept or reused only while the thing under the box still looks
/// like the thing that was named.
///
/// The real look is Apple's Vision feature print of the box's crop (VNGenerateImageFeaturePrintRequest, part of
/// iOS, nothing downloaded). Measured on real photo crops (TeamLookPhotoTests, 12/23): the same thing shifted or a
/// stop darker or brighter is 0.13 to 0.44 apart; different things, even look-alike colours (a white toilet and a
/// white nightstand, a beige bed and beige pillows), are 0.90 to 1.17 apart. `sameThing` sits between. About 3 ms a
/// crop warm on the Mac. `vector` is a stand-in for plain unit tests.
struct Look: Equatable {
    enum Kind: Equatable {
        case print(VNFeaturePrintObservation)
        case vector([Float])
    }
    let kind: Kind

    static let sameThing: Float = 0.6

    init(print: VNFeaturePrintObservation) { kind = .print(print) }
    /// Tests: values 0...1; their mean difference times 5 is the distance.
    init(values: [Float]) { kind = .vector(values) }

    static func distance(_ a: Look, _ b: Look) -> Float {
        switch (a.kind, b.kind) {
        case let (.print(x), .print(y)):
            var d: Float = 0
            return (try? x.computeDistance(&d, to: y)) != nil ? d : .infinity
        case let (.vector(x), .vector(y)):
            guard x.count == y.count, !x.isEmpty else { return .infinity }
            var sum: Float = 0
            for i in x.indices { sum += abs(x[i] - y[i]) }
            return sum / Float(x.count) * 5
        default:
            return .infinity
        }
    }

    func matches(_ other: Look) -> Bool { Look.distance(self, other) <= Look.sameThing }

    /// The feature print of a crop, or nil if Vision could not make one.
    static func of(_ crop: CGImage) -> Look? {
        let request = VNGenerateImageFeaturePrintRequest()
        guard (try? VNImageRequestHandler(cgImage: crop, options: [:]).perform([request])) != nil,
              let print = request.results?.first else { return nil }
        return Look(print: print)
    }
}

/// Which way the phone points (CMAttitude's quaternion), to notice a slow pan that no single check would.
struct Heading: Equatable {
    var x, y, z, w: Double
    /// The angle between two headings, in radians.
    static func angle(_ a: Heading, _ b: Heading) -> Double {
        let dot = abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w)
        return 2 * acos(min(1, dot))
    }
}

/// Keeps an ID on each unknown thing across the low-rate checks, so a thing is asked about once and its answer
/// stays on it, but only while it is the same thing: each answer keeps the look of what was named (Look) and where
/// the phone pointed (Heading). A box that now shows something else (the phone panned, the box slid onto a
/// neighbour, a new thing took the old one's place) loses the name and is asked about fresh, and a name is never
/// reused without a look to check it against. (ObjectTracker is the spotter's: it matches by class name, which an
/// unknown thing does not have yet. This one also carries the question and the answer.)
struct UnknownTracker {
    struct Track: Equatable {
        let id: UUID
        var rect: CGRect
        var hits: Int          // checks in a row it was seen
        var misses: Int        // checks in a row it was not
        var asked = false      // the describer was asked about what is in this box now
        var answered = false   // the describer's answer came back
        var name: String?      // the describer's answer; nil while unknown or when it was unsure
        var confirmed = false  // reached `stableHits` once; a missed check or two no longer hides it
        /// How the thing looked when it was named (or last checked), and where the phone pointed then.
        var look: Look? = nil
        var namedRect: CGRect? = nil
        var namedHeading: Heading? = nil
        /// How the box looked on the last check it was seen (nil when no look was taken that check), and where the
        /// phone pointed then.
        var lastLook: Look? = nil
        var lastHeading: Heading? = nil
        /// The look of the crop actually sent to the describer, and where the phone pointed then.
        var askedLook: Look? = nil
        var askedRect: CGRect? = nil
        var askedHeading: Heading? = nil
        /// A look taken since it was asked about did not match the crop that was sent: the answer is for something
        /// else, whatever later checks show.
        var lookChangedSinceAsk = false
        /// Too small to crop for the describer: settled as unsure until the box moves or grows (TeamGeometry).
        var tooSmall = false
        /// The name must be checked against the thing's look before it is shown or kept.
        var needsRecheck = false
        /// Checks spent waiting for a look while `needsRecheck`.
        var recheckWaits = 0
        /// The check it first appeared on (bigger = newer).
        var born = 0
    }

    /// What became of an answer when it came back.
    enum Landing: Equatable {
        case landed
        case gone
        /// The box shows something else now, it went missing, or the phone turned while the describer thought: not
        /// used, asked again.
        case thingChanged
    }

    var matchIoU: CGFloat = 0.3
    /// Seen on this many checks in a row before it is a real thing (not a flicker) and may be shown or asked about.
    var stableHits = 3
    /// Dropped after this many checks in a row without it.
    var maxMisses = 3
    var smoothing: CGFloat = 0.5
    /// How long an answer is remembered after its thing left the frame, in seconds (was about a minute until 12/22).
    var rememberSeconds: TimeInterval = 5
    /// The phone turned this far (radians, about 17 degrees) since a name was given: check it again.
    var maxTurn = 0.3
    /// Checks a name may wait for a look while it needs checking before it is dropped and asked again.
    var maxRecheckWaits = 3

    private(set) var tracks: [Track] = []
    /// Answers for things that just left: a thing that drops out for a moment comes back as a new track and takes the
    /// old answer (a name or "unsure") instead of being asked again, if it is in the same place, looks the same and
    /// the phone hasn't turned away (the 12/18 ceiling panel asked 11 times in 2 minutes).
    private(set) var recent: [(rect: CGRect, name: String?, look: Look, heading: Heading?, time: TimeInterval)] = []
    /// Names taken off boxes on the last update because the thing under them changed (for the team log).
    private(set) var lastForgotten = 0
    private var checkCount = 0

    mutating func reset() { tracks = []; recent = []; checkCount = 0; lastForgotten = 0 }

    static func samePlace(_ r: CGRect, _ b: CGRect) -> Bool {
        TeamGeometry.iou(r, b) >= 0.2 || TeamGeometry.covered(b, by: r) >= 0.5 || TeamGeometry.covered(r, by: b) >= 0.5
    }

    /// The box moved more than half its size or grew or shrank more than twice since `from`.
    static func movedFar(from a: CGRect, to b: CGRect) -> Bool {
        let size = max(a.width, a.height, 0.0001)
        let moved = hypot(a.midX - b.midX, a.midY - b.midY) / size
        let areaA = TeamGeometry.area(a), areaB = TeamGeometry.area(b)
        guard areaA > 0, areaB > 0 else { return true }
        let ratio = areaB / areaA
        return moved > 0.5 || ratio > 2 || ratio < 0.5
    }

    private func turned(from h: Heading?, to now: Heading?) -> Bool {
        guard let h, let now else { return false }
        return Heading.angle(h, now) > maxTurn
    }

    /// Which of this check's boxes need a look (Look.of on their crop): ones on a thing with an answer or a question
    /// out, or in the place of an answer that just left. Others don't, so the feature prints stay few.
    func wantsLook(_ boxes: [CGRect]) -> [Bool] {
        boxes.map { b in
            tracks.contains { ($0.answered || $0.asked) && !$0.tooSmall && Self.samePlace($0.rect, b) }
                || recent.contains { Self.samePlace($0.rect, b) }
        }
    }

    /// An answer already given for this same thing: same place, same look, phone not turned away.
    private func knownAnswer(for b: CGRect, look: Look?, heading: Heading?) -> (found: Bool, name: String?, look: Look?) {
        guard let look else { return (false, nil, nil) }
        if let t = tracks.first(where: { $0.answered && !$0.needsRecheck && Self.samePlace($0.rect, b)
            && ($0.look.map { $0.matches(look) } ?? false) && !turned(from: $0.namedHeading, to: heading) }) {
            return (true, t.name, t.look)
        }
        if let r = recent.last(where: { Self.samePlace($0.rect, b) && $0.look.matches(look) && !turned(from: $0.heading, to: heading) }) {
            return (true, r.name, r.look)
        }
        return (false, nil, nil)
    }

    private mutating func forget(_ i: Int) {
        let id = tracks[i].id, rect = tracks[i].rect, hits = tracks[i].hits, misses = tracks[i].misses
        let confirmed = tracks[i].confirmed, born = tracks[i].born, last = tracks[i].lastLook
        var t = Track(id: id, rect: rect, hits: hits, misses: misses, confirmed: confirmed)
        t.born = born; t.lastLook = last; t.lastHeading = tracks[i].lastHeading
        tracks[i] = t
        lastForgotten += 1
    }

    /// One check's unknown boxes and, in the same order, how each looks (nil when no look was taken). `now` is the
    /// check's time in seconds (by default a third of a second a check); `heading` where the phone points.
    @discardableResult
    mutating func update(with boxes: [CGRect], looks: [Look?] = [], now: TimeInterval? = nil,
                         heading: Heading? = nil) -> [Track] {
        checkCount += 1
        lastForgotten = 0
        let time = now ?? Double(checkCount) / 3
        var unmatched = Array(boxes.enumerated().map { (rect: $0.element, look: $0.offset < looks.count ? looks[$0.offset] : nil) })
        for i in tracks.indices {
            var best: (index: Int, iou: CGFloat)?
            for (j, b) in unmatched.enumerated() {
                let v = TeamGeometry.iou(tracks[i].rect, b.rect)
                if v >= matchIoU, v > (best?.iou ?? 0) { best = (j, v) }
            }
            if let best {
                let b = unmatched.remove(at: best.index)
                let s = smoothing, r = tracks[i].rect
                tracks[i].rect = CGRect(x: r.minX * s + b.rect.minX * (1 - s), y: r.minY * s + b.rect.minY * (1 - s),
                                        width: r.width * s + b.rect.width * (1 - s), height: r.height * s + b.rect.height * (1 - s))
                tracks[i].hits += 1
                tracks[i].misses = 0
                tracks[i].lastLook = b.look
                tracks[i].lastHeading = heading ?? tracks[i].lastHeading
                if tracks[i].asked && !tracks[i].answered, let asked = tracks[i].askedLook, let look = b.look,
                   !asked.matches(look) {
                    tracks[i].lookChangedSinceAsk = true
                }
                if tracks[i].hits >= stableHits { tracks[i].confirmed = true }
                if tracks[i].answered { recheck(i, box: b.rect, look: b.look, heading: heading) }
            } else {
                tracks[i].misses += 1
                tracks[i].hits = 0
                tracks[i].lastLook = nil
            }
        }
        for t in tracks where t.misses > maxMisses && t.answered && !t.needsRecheck {
            if let look = t.look { recent.append((t.rect, t.name, look, t.namedHeading, time)) }
        }
        recent.removeAll { time - $0.time > rememberSeconds }
        tracks.removeAll { $0.misses > maxMisses }
        for b in unmatched {
            var t = Track(id: UUID(), rect: b.rect, hits: 1, misses: 0, confirmed: stableHits <= 1)
            t.lastLook = b.look
            t.lastHeading = heading
            t.born = checkCount
            let known = knownAnswer(for: b.rect, look: b.look, heading: heading)
            if known.found {
                t.asked = true; t.answered = true; t.name = known.name; t.look = known.look
                t.namedRect = b.rect; t.namedHeading = heading
            }
            tracks.append(t)
        }
        return tracks
    }

    /// A named track was seen again: keep its name only while it is still the same thing.
    private mutating func recheck(_ i: Int, box: CGRect, look: Look?, heading: Heading?) {
        if turned(from: tracks[i].namedHeading, to: heading) { tracks[i].needsRecheck = true }
        if let look {
            guard let named = tracks[i].look, named.matches(look) else { forget(i); return }
            // Same thing: the check counts from here.
            tracks[i].needsRecheck = false
            tracks[i].recheckWaits = 0
            tracks[i].namedHeading = heading ?? tracks[i].namedHeading
            tracks[i].namedRect = box
            return
        }
        if let named = tracks[i].namedRect, Self.movedFar(from: named, to: box) { tracks[i].needsRecheck = true }
        if tracks[i].needsRecheck {
            tracks[i].recheckWaits += 1
            if tracks[i].recheckWaits > maxRecheckWaits { forget(i) }
        }
    }

    /// The phone turned quickly to a new view: answers for things that left are forgotten, and every name on screen
    /// must match its thing's look again before it is shown or kept.
    mutating func sceneChanged() {
        recent.removeAll()
        for i in tracks.indices where tracks[i].answered { tracks[i].needsRecheck = true }
    }

    /// The thing just went under a 601 box (the spotter can name it after all): forget it.
    mutating func drop(where known: (CGRect) -> Bool) { tracks.removeAll { known($0.rect) } }

    func isStable(_ t: Track) -> Bool { t.confirmed || t.hits >= stableHits }

    /// What is drawn and spoken: stable things, except ones the describer was unsure about, and names waiting to be
    /// checked shown as unknown boxes until their look checks out.
    func visible() -> [Track] {
        tracks.filter { isStable($0) && !($0.answered && $0.name == nil) }.map { t in
            guard t.needsRecheck else { return t }
            var u = t; u.name = nil; return u
        }
    }

    /// The describer is asked about this track now, with a crop that looks like `look`.
    mutating func markAsked(_ id: UUID, look: Look? = nil, heading: Heading? = nil) {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return }
        tracks[i].asked = true
        tracks[i].askedLook = look ?? tracks[i].lastLook
        tracks[i].askedRect = tracks[i].rect
        tracks[i].askedHeading = heading ?? tracks[i].lastHeading
        tracks[i].lookChangedSinceAsk = false
    }

    /// The box was too small to crop for the describer: settled as unsure (not shown, no look taken) until it moves
    /// or grows enough to be asked about again.
    mutating func markTooSmall(_ id: UUID) {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return }
        tracks[i].asked = true
        tracks[i].answered = true
        tracks[i].name = nil
        tracks[i].tooSmall = true
        tracks[i].namedRect = tracks[i].rect
    }

    /// The describer's answer lands on its track only if the track is still there, the phone hasn't turned away, and
    /// no look since (last check or any before it) stopped matching the box that was asked about.
    @discardableResult
    mutating func land(_ name: String?, for id: UUID, heading: Heading? = nil) -> Landing {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return .gone }
        let t = tracks[i]
        // A check or two missed while the describer thought is fine (saliency flickers); a look that stopped matching
        // at any point since is not, nor is a turned phone.
        var changed = t.lookChangedSinceAsk || turned(from: t.askedHeading, to: heading)
        if let asked = t.askedLook, let now = t.lastLook, !asked.matches(now) { changed = true }
        if let asked = t.askedRect, Self.movedFar(from: asked, to: t.rect) { changed = true }
        if changed { forget(i); return .thingChanged }
        tracks[i].asked = true
        tracks[i].answered = true
        tracks[i].name = name
        tracks[i].look = t.askedLook ?? t.lastLook
        tracks[i].namedRect = t.askedRect ?? t.rect
        tracks[i].namedHeading = t.askedHeading ?? t.lastHeading ?? heading
        tracks[i].needsRecheck = false
        tracks[i].recheckWaits = 0
        return .landed
    }

    @discardableResult
    mutating func setName(_ name: String?, for id: UUID) -> Bool { land(name, for: id) == .landed }

    func track(_ id: UUID) -> Track? { tracks.first { $0.id == id } }
}

/// How fast the team goes (Matt 12/22: "It needs to send the picture to the other model faster"). QUALITY, on a
/// cool phone (thermal nominal), checks up to 5 times a second, asks again 0.1 s after an answer, and counts a new
/// thing after 2 checks; the live heat and fps step down (PhoneLevel)
/// stays the safety net. FAST and BASIC keep the 12/19 pace.
enum TeamPace {
    /// QUALITY with the outliner: the gap after an answer on a cool phone, and on a warm one.
    static let qualityCoolGap: TimeInterval = 0.1
    static let qualityWarmGap: TimeInterval = 0.6
    /// Checks a second: QUALITY on a cool phone, and everywhere else.
    static let qualityChecksPerSecond = 5.0
    static let checksPerSecond = 3.0
    /// The outliner runs at most once per this many of its own frame times (QUALITY cool: half the time).
    static let qualityOutlinerDuty = 2.0
    static let outlinerDuty = 3.0
    /// The phone turning faster than this (rad/s) counts as a new view.
    static let turningRotation = 1.2
    /// Feature prints taken a check, at most (about 3 ms each warm on the Mac).
    static let maxLooksPerCheck = 6
    /// A thing whose centre is within this of the frame's centre (each way) is "in the middle".
    static let middle: CGFloat = 0.2

    /// Nominal only (review 12/23): the faster pace backs off at the first sign of warmth.
    static func isCool(_ thermal: ProcessInfo.ThermalState) -> Bool { thermal == .nominal }

    static func nearMiddle(_ r: CGRect) -> Bool { abs(r.midX - 0.5) <= middle && abs(r.midY - 0.5) <= middle }

    /// The describer gap after an answer (the planner's minimum).
    static func minGap(level: PhoneLevel, outlining: Bool, thermal: ProcessInfo.ThermalState) -> TimeInterval {
        guard level == .quality, outlining else { return TeamAskPlanner().minGap }
        return isCool(thermal) ? qualityCoolGap : qualityWarmGap
    }

    /// Checks in a row before a thing counts: QUALITY 2 (never 1: a one-check blip is not asked about), elsewhere 3.
    static func stableHits(level: PhoneLevel) -> Int { level == .quality ? 2 : 3 }

    /// Seconds between checks. `outlinerSeconds`: the outliner's smoothed time a frame while it runs.
    static func checkInterval(level: PhoneLevel, outlinerSeconds: Double?, thermal: ProcessInfo.ThermalState) -> TimeInterval {
        let quick = level == .quality && isCool(thermal)
        let base = 1 / (quick ? qualityChecksPerSecond : checksPerSecond)
        guard let s = outlinerSeconds else { return base }
        return max(base, (quick ? qualityOutlinerDuty : outlinerDuty) * s)
    }
}

/// When the describer may be asked, and about what. One question at a time; a gap after each answer as long as
/// the answer took (at least `minGap`), so a slow phone asks less often and the describer never runs flat out.
struct TeamAskPlanner {
    var minGap: TimeInterval = 1.5
    var maxGap: TimeInterval = 8
    /// After the describer fails (no answer at all), wait this long, doubling each failure in a row up to `maxBackoff`.
    var firstBackoff: TimeInterval = 30
    var maxBackoff: TimeInterval = 300
    private(set) var inFlight: UUID?
    private(set) var nextAllowed: TimeInterval = 0
    private(set) var lastAnswerSeconds: TimeInterval?
    private(set) var failures = 0

    /// How long to wait after an answer that took `seconds`: the same again, inside min...max, doubled when hot.
    func gap(afterAnswerTaking seconds: TimeInterval, hot: Bool) -> TimeInterval {
        let g = min(maxGap, max(minGap, seconds))
        return hot ? min(maxGap * 2, g * 2) : g
    }

    /// FAST phones (PhoneLevel.fast): one question at a time, always about the stable, never-asked thing nearest
    /// the middle of the screen (instead of the biggest).
    var centerOnly = false

    /// The track to ask about now, or nil: nothing in flight, the gap has passed, and among the stable tracks
    /// never asked, the one with the highest priority (or, `centerOnly`, the one nearest the middle).
    /// QUALITY (Matt 12/22: "It needs to send the picture to the other model faster"): the newest thing near the
    /// middle, where the person just pointed, goes before outlines that have been waiting.
    var newestNearMiddleFirst = false

    func next(now: TimeInterval, tracks: [UnknownTracker.Track], isStable: (UnknownTracker.Track) -> Bool) -> UnknownTracker.Track? {
        guard inFlight == nil, now >= nextAllowed else { return nil }
        // Only things seen on this check: one that left the frame would be asked about with a crop of what is
        // there now.
        let open = tracks.filter { !$0.asked && $0.name == nil && $0.misses == 0 && isStable($0) }
        if newestNearMiddleFirst,
           let newest = open.filter({ TeamPace.nearMiddle($0.rect) }).max(by: { a, b in
               a.born != b.born ? a.born < b.born : TeamGeometry.priority(a.rect) < TeamGeometry.priority(b.rect)
           }) {
            return newest
        }
        if centerOnly { return TeamGeometry.nearestCenter(open) }
        return open.max { TeamGeometry.priority($0.rect) < TeamGeometry.priority($1.rect) }
    }

    mutating func began(_ id: UUID) { inFlight = id }

    mutating func finished(now: TimeInterval, seconds: TimeInterval, hot: Bool) {
        inFlight = nil
        failures = 0
        lastAnswerSeconds = seconds
        nextAllowed = now + gap(afterAnswerTaking: seconds, hot: hot)
    }

    /// The describer gave no answer (model missing or failed): try again later, never give up for the session.
    mutating func failed(now: TimeInterval) {
        inFlight = nil
        failures += 1
        nextAllowed = now + min(maxBackoff, firstBackoff * pow(2, Double(failures - 1)))
    }

    /// An answer to a question asked before the last reset: the question is over (so the next may start), but
    /// it says nothing about the current things or the current pace.
    mutating func finishedStale() { inFlight = nil }

    /// The phone was turned to a new view: the next question may go at once (about what is in front of it now),
    /// not after the gap left over from an answer about the old view.
    mutating func sceneChanged(now: TimeInterval) { nextAllowed = min(nextAllowed, now) }

    /// A fresh start (camera paused and resumed, mode left). A question still running keeps `inFlight` set, so a
    /// new one never runs beside it; it is cleared by `finishedStale()` when that answer lands.
    mutating func reset() { nextAllowed = 0; lastAnswerSeconds = nil; failures = 0 }
}

/// The describer's reply turned into a name to say, or nil to stay silent.
enum DescriberAnswer {
    /// The question asked about each crop. Short, so the answer is short.
    static let system = "You name objects for a blind person. Answer with the name only."
    static let question = "What is the main object in this picture? Answer with its name in 1 to 3 words. If you are not sure, answer unsure."

    /// Words that mean "I don't know".
    private static let unsureMarks = ["unsure", "not sure", "unknown", "can't", "cannot", "can not", "unclear",
                                      "i don't", "i do not", "sorry", "no object", "nothing", "not clear", "hard to"]
    /// Names that say nothing useful, and the room itself (Live Cam spec: never "a wooden wall").
    private static let emptyNames: Set<String> = [
        "object", "objects", "thing", "things", "item", "items", "something", "image", "picture", "photo",
        "blur", "blurry", "darkness", "dark", "light", "shadow", "shadows", "background", "surface", "texture",
        "pattern", "wall", "walls", "floor", "ceiling", "ground", "sky", "room", "corner", "none", "n/a",
    ]

    /// Plain colors. A name made only of these ("white", "black and white") names nothing.
    /// Gold and silver stay out: alone they are usually a thing.
    private static let colors: Set<String> = [
        "white", "black", "gray", "grey", "red", "orange", "yellow", "green", "blue", "purple", "pink", "brown",
        "beige", "tan", "and", "multicolored", "colorful",
    ]
    /// Describing words (color, material, size) that may sit in front of a shape ("metal cylinder").
    private static let describers: Set<String> = colors.union([
        "silver", "gold", "dark", "light", "bright", "clear", "transparent", "shiny", "metal", "metallic", "plastic",
        "wooden", "wood", "glass", "paper", "fabric", "cloth", "rubber", "stone", "small", "large", "big", "little",
        "tiny", "round", "square", "flat", "tall", "long", "short", "thin", "thick",
    ])
    /// Placeholder endings: whatever comes before them, the name says nothing ("rectangular object").
    private static let placeholderHeads: Set<String> = [
        "object", "objects", "thing", "things", "item", "items", "stuff", "shape", "shapes", "blob", "material",
    ]
    /// Shape endings: silent only after describing words ("metal cylinder"), so "ice cube" and
    /// "chess piece" are still said.
    private static let shapeHeads: Set<String> = [
        "cylinder", "sphere", "cube", "rectangle", "circle", "oval", "triangle", "piece", "pieces",
    ]

    /// True for a name that would only confuse when spoken: letters outside plain English (accents are
    /// fine: "café table"), only colors, a placeholder ending, or describing words + a shape. Found by the
    /// 12/18 photo replay ("l阔窗", "white object", "metal cylinder" were all spoken as names).
    static func isGarbled(_ name: String) -> Bool {
        let folded = name.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US"))
        let plain = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyz0123456789 -'’")
        if folded.unicodeScalars.contains(where: { !plain.contains($0) }) { return true }
        let words = folded.split(separator: " ").map(String.init)
        guard let head = words.last else { return true }
        if words.allSatisfy({ colors.contains($0) }) { return true }
        if words.count >= 2, placeholderHeads.contains(head) { return true }
        return words.count >= 2 && shapeHeads.contains(head) && words.dropLast().allSatisfy({ describers.contains($0) })
    }

    static func name(from raw: String) -> String? {
        var s = raw.lowercased()
        if let r = s.range(of: "</think>", options: .backwards) { s = String(s[r.upperBound...]) }
        s = s.components(separatedBy: .newlines).first(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty }) ?? ""
        if unsureMarks.contains(where: { s.contains($0) }) { return nil }
        // "It is a blender." / "Answer: a blender" / "Answer: \"It's a blender\"" -> "blender": strip quotes,
        // spaces and lead-ins again and again until nothing more comes off.
        let leads = ["answer:", "name:", "object:", "it's ", "it’s ", "it is ", "this is ", "that is ", "the object is ",
                     "the main object is ", "i see "]
        let edge = CharacterSet.whitespaces.union(CharacterSet(charactersIn: "\"'“”‘’*`"))
        while true {
            let before = s
            s = s.trimmingCharacters(in: edge)
            for lead in leads where s.hasPrefix(lead) { s = String(s.dropFirst(lead.count)) }
            if s == before { break }
        }
        s = s.trimmingCharacters(in: CharacterSet.alphanumerics.inverted.subtracting(CharacterSet(charactersIn: "-'")))
        s = s.replacingOccurrences(of: "\"", with: "").replacingOccurrences(of: "*", with: "")
        if let cut = s.firstIndex(where: { ".,;:!?(".contains($0) }) { s = String(s[..<cut]) }
        var words = s.split(whereSeparator: { $0 == " " || $0 == "\t" }).map(String.init)
        while let w = words.first, ["a", "an", "the", "some"].contains(w) { words.removeFirst() }
        guard (1 ... 3).contains(words.count) else { return nil }
        let name = words.joined(separator: " ")
        guard name.count >= 2, name.count <= 32, !emptyNames.contains(name),
              name.contains(where: \.isLetter), !isGarbled(name) else { return nil }
        return name
    }
}
