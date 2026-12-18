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
    /// or a 601 box covers most of it. A small 601 box inside a big salient one (a cup on an unknown
    /// appliance) does NOT make the big one known.
    static func isKnown(_ salient: CGRect, spotter: [CGRect], iouLimit: CGFloat = 0.3, coverLimit: CGFloat = 0.6) -> Bool {
        spotter.contains { iou(salient, $0) >= iouLimit || covered(salient, by: $0) >= coverLimit }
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

    /// The crop handed to the describer: the box plus a margin of context on every side, kept inside the frame.
    static func cropRect(_ r: CGRect, margin: CGFloat = 0.15) -> CGRect {
        let dx = r.width * margin, dy = r.height * margin
        return r.insetBy(dx: -dx, dy: -dy).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
    }

    /// Same rule as MetalImageResizer.resize: the 601 sees the frame turned a quarter clockwise when the
    /// buffer's shape does not match the phone's orientation, and its boxes are in that turned space.
    static func needsQuarterTurn(width: Int, height: Int, isPortrait: Bool) -> Bool {
        (isPortrait && width > height) || (!isPortrait && height > width)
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
        var name: String?      // the describer's answer; nil while unknown or when it was unsure
    }

    var matchIoU: CGFloat = 0.3
    /// Seen on this many checks in a row before it is a real thing (not a flicker) and may be shown or asked about.
    var stableHits = 3
    /// Dropped after this many checks in a row without it.
    var maxMisses = 3
    var smoothing: CGFloat = 0.5

    private(set) var tracks: [Track] = []

    mutating func reset() { tracks = [] }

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
            } else {
                tracks[i].misses += 1
                tracks[i].hits = 0
            }
        }
        tracks.removeAll { $0.misses > maxMisses }
        for b in unmatched { tracks.append(Track(id: UUID(), rect: b, hits: 1, misses: 0)) }
        return tracks
    }

    /// The thing just went under a 601 box (the spotter can name it after all): forget it.
    mutating func drop(where known: (CGRect) -> Bool) { tracks.removeAll { known($0.rect) } }

    func isStable(_ t: Track) -> Bool { t.hits >= stableHits || (t.name != nil && t.misses == 0) }

    mutating func markAsked(_ id: UUID) {
        if let i = tracks.firstIndex(where: { $0.id == id }) { tracks[i].asked = true }
    }

    /// The describer's answer lands on its track (if the track is still there). Returns true when it did.
    @discardableResult
    mutating func setName(_ name: String?, for id: UUID) -> Bool {
        guard let i = tracks.firstIndex(where: { $0.id == id }) else { return false }
        tracks[i].asked = true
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
    private(set) var inFlight: UUID?
    private(set) var nextAllowed: TimeInterval = 0
    private(set) var lastAnswerSeconds: TimeInterval?

    /// How long to wait after an answer that took `seconds`: the same again, inside min...max, doubled when hot.
    func gap(afterAnswerTaking seconds: TimeInterval, hot: Bool) -> TimeInterval {
        let g = min(maxGap, max(minGap, seconds))
        return hot ? min(maxGap * 2, g * 2) : g
    }

    /// The track to ask about now, or nil: nothing in flight, the gap has passed, and among the stable tracks
    /// never asked, the one with the highest priority.
    func next(now: TimeInterval, tracks: [UnknownTracker.Track], isStable: (UnknownTracker.Track) -> Bool) -> UnknownTracker.Track? {
        guard inFlight == nil, now >= nextAllowed else { return nil }
        return tracks.filter { !$0.asked && $0.name == nil && isStable($0) }
            .max { TeamGeometry.priority($0.rect) < TeamGeometry.priority($1.rect) }
    }

    mutating func began(_ id: UUID) { inFlight = id }

    mutating func finished(now: TimeInterval, seconds: TimeInterval, hot: Bool) {
        inFlight = nil
        lastAnswerSeconds = seconds
        nextAllowed = now + gap(afterAnswerTaking: seconds, hot: hot)
    }

    mutating func reset() { inFlight = nil; nextAllowed = 0; lastAnswerSeconds = nil }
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

    static func name(from raw: String) -> String? {
        var s = raw.lowercased()
        if let r = s.range(of: "</think>", options: .backwards) { s = String(s[r.upperBound...]) }
        s = s.components(separatedBy: .newlines).first(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty }) ?? ""
        if unsureMarks.contains(where: { s.contains($0) }) { return nil }
        // "It is a blender." / "Answer: a blender" -> "blender"
        for lead in ["answer:", "name:", "object:", "it's ", "it is ", "this is ", "that is ", "the object is ", "i see "] {
            if s.hasPrefix(lead) { s = String(s.dropFirst(lead.count)) }
        }
        s = s.trimmingCharacters(in: CharacterSet.alphanumerics.inverted.subtracting(CharacterSet(charactersIn: "-'")))
        s = s.replacingOccurrences(of: "\"", with: "").replacingOccurrences(of: "*", with: "")
        if let cut = s.firstIndex(where: { ".,;:!?(".contains($0) }) { s = String(s[..<cut]) }
        var words = s.split(whereSeparator: { $0 == " " || $0 == "\t" }).map(String.init)
        while let w = words.first, ["a", "an", "the", "some"].contains(w) { words.removeFirst() }
        guard (1 ... 3).contains(words.count) else { return nil }
        let name = words.joined(separator: " ")
        guard name.count >= 2, name.count <= 32, !emptyNames.contains(name),
              name.contains(where: \.isLetter) else { return nil }
        return name
    }
}
