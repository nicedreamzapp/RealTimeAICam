import CoreGraphics
import Foundation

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

/// Keeps an ID on each unknown thing across the low-rate saliency checks, so a thing is asked about once and its
/// answer stays on it. (ObjectTracker is the spotter's: a singleton on the 601's own frame clock that matches by
/// class name, which an unknown thing does not have yet. This one also carries the question and the answer.)
struct UnknownTracker {
    struct Track: Equatable {
        let id: UUID
        var rect: CGRect
        var hits: Int          // checks in a row it was seen
        var misses: Int        // checks in a row it was not
        var asked = false      // the describer was asked (once, ever, per track)
        var answered = false   // the describer's answer came back
        var name: String?      // the describer's answer; nil while unknown or when it was unsure
        var confirmed = false  // reached `stableHits` once; a missed check or two no longer hides it
    }

    var matchIoU: CGFloat = 0.3
    /// Seen on this many checks in a row before it is a real thing (not a flicker) and may be shown or asked about.
    var stableHits = 3
    /// Dropped after this many checks in a row without it.
    var maxMisses = 3
    var smoothing: CGFloat = 0.5
    /// How many checks (about 3 a second) an answer is remembered after its thing left the frame.
    var rememberChecks = 180

    private(set) var tracks: [Track] = []
    /// Answers for things that just left: saliency flickers, and a thing that drops out for a moment comes back
    /// as a new track. It takes the old answer (a name or "unsure") instead of being asked again.
    private(set) var recent: [(rect: CGRect, name: String?, check: Int)] = []
    private var checkCount = 0

    mutating func reset() { tracks = []; recent = []; checkCount = 0 }

    /// An answer already given for a thing in the same place (a live track or one that just left).
    private func knownAnswer(for b: CGRect) -> (found: Bool, name: String?) {
        func same(_ r: CGRect) -> Bool {
            TeamGeometry.iou(r, b) >= 0.2 || TeamGeometry.covered(b, by: r) >= 0.5 || TeamGeometry.covered(r, by: b) >= 0.5
        }
        if let t = tracks.first(where: { $0.answered && same($0.rect) }) { return (true, t.name) }
        if let r = recent.last(where: { same($0.rect) }) { return (true, r.name) }
        return (false, nil)
    }

    /// One saliency check's unknown boxes. Returns the tracks after the update.
    @discardableResult
    mutating func update(with boxes: [CGRect]) -> [Track] {
        var unmatched = boxes
        for i in tracks.indices {
            var best: (index: Int, iou: CGFloat)?
            for (j, b) in unmatched.enumerated() {
                let v = TeamGeometry.iou(tracks[i].rect, b)
                if v >= matchIoU, v > (best?.iou ?? 0) { best = (j, v) }
            }
            if let best {
                let b = unmatched.remove(at: best.index)
                let s = smoothing, r = tracks[i].rect
                tracks[i].rect = CGRect(x: r.minX * s + b.minX * (1 - s), y: r.minY * s + b.minY * (1 - s),
                                        width: r.width * s + b.width * (1 - s), height: r.height * s + b.height * (1 - s))
                tracks[i].hits += 1
                tracks[i].misses = 0
                if tracks[i].hits >= stableHits { tracks[i].confirmed = true }
            } else {
                tracks[i].misses += 1
                tracks[i].hits = 0
            }
        }
        checkCount += 1
        for t in tracks where t.misses > maxMisses && t.answered { recent.append((t.rect, t.name, checkCount)) }
        recent.removeAll { checkCount - $0.check > rememberChecks }
        tracks.removeAll { $0.misses > maxMisses }
        for b in unmatched {
            var t = Track(id: UUID(), rect: b, hits: 1, misses: 0, confirmed: stableHits <= 1)
            let known = knownAnswer(for: b)
            if known.found { t.asked = true; t.answered = true; t.name = known.name }
            tracks.append(t)
        }
        return tracks
    }

    /// The thing just went under a 601 box (the spotter can name it after all): forget it.
    mutating func drop(where known: (CGRect) -> Bool) { tracks.removeAll { known($0.rect) } }

    /// A real thing, not a flicker: seen on `stableHits` checks in a row at some point, and not yet gone
    /// (`maxMisses`). One missed saliency check does not make a box blink off.
    func isStable(_ t: Track) -> Bool { t.confirmed || t.hits >= stableHits }

    /// What is drawn and spoken: stable things, except ones the describer was unsure about (no "?" box that
    /// never gets a name).
    func visible() -> [Track] { tracks.filter { isStable($0) && !($0.answered && $0.name == nil) } }

    mutating func markAsked(_ id: UUID) {
        if let i = tracks.firstIndex(where: { $0.id == id }) { tracks[i].asked = true }
    }

    /// The describer's answer lands on its track (if the track is still there). Returns true when it did.
    @discardableResult
    mutating func setName(_ name: String?, for id: UUID) -> Bool {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return false }
        tracks[i].asked = true
        tracks[i].answered = true
        tracks[i].name = name
        return true
    }

    func track(_ id: UUID) -> Track? { tracks.first { $0.id == id } }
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

    /// FAST phones (PhoneLevel.fast): ask only about the one stable thing nearest the middle of the screen; once
    /// that one is asked, nothing else is until a different thing is nearest the middle.
    var centerOnly = false

    /// The track to ask about now, or nil: nothing in flight, the gap has passed, and among the stable tracks
    /// never asked, the one with the highest priority (or, `centerOnly`, the one nearest the middle if unasked).
    func next(now: TimeInterval, tracks: [UnknownTracker.Track], isStable: (UnknownTracker.Track) -> Bool) -> UnknownTracker.Track? {
        guard inFlight == nil, now >= nextAllowed else { return nil }
        if centerOnly {
            guard let middle = TeamGeometry.nearestCenter(tracks.filter(isStable)),
                  !middle.asked, middle.name == nil else { return nil }
            return middle
        }
        return tracks.filter { !$0.asked && $0.name == nil && isStable($0) }
            .max { TeamGeometry.priority($0.rect) < TeamGeometry.priority($1.rect) }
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
