import CoreGraphics
import Foundation

// The outliner at QUALITY (Matt 12/19): "the yolo that does all the objects but then it goes over to the other
// helper and it labels all the objects that were segmented".
//
// YOLOE (prompt-free, its own labels ignored) outlines every separate thing; plain-code rules trim the outlines;
// the 601 names the ones it already has; the describer names the rest, nearest the middle first. The rules and
// every number here are the 12/19 photo test's "trim combo" (rtcam-detector-series/photo-replay/outline-test/trim:
// outline.py for the selection, trim.py + raw/combo.json for the trims): 5.3 right and 1.5 wrong names a room on the
// 45 photos, against 0.5 a room for saliency + 601. Plain logic with no camera, model or clock, so every rule has a
// unit test (OutlineTrimTests). Boxes are normalised 0...1, origin top left, the same space as YOLODetection.rect.

/// An outline's mask on the outliner's 160 x 160 grid (its 640 px letterboxed input, one cell per 4 px), cut to the
/// outline's own box the way the maker's code cuts it.
struct OutlineMask: Equatable {
    let width: Int
    let height: Int
    let bits: [Bool]
    /// Cells set.
    let area: Int

    init(width: Int, height: Int, bits: [Bool]) {
        precondition(bits.count == width * height)
        self.width = width
        self.height = height
        self.bits = bits
        area = bits.reduce(0) { $0 + ($1 ? 1 : 0) }
    }

    /// Every cell in columns x0..<x1 and rows y0..<y1 (tests, and a box with no mask).
    static func block(width: Int, height: Int, x0: Int, y0: Int, x1: Int, y1: Int) -> OutlineMask {
        var b = [Bool](repeating: false, count: width * height)
        for y in max(0, y0) ..< min(height, y1) {
            for x in max(0, x0) ..< min(width, x1) { b[y * width + x] = true }
        }
        return OutlineMask(width: width, height: height, bits: b)
    }

    /// Cells set in both.
    func overlap(_ o: OutlineMask) -> Int {
        guard o.width == width, o.height == height else { return 0 }
        var n = 0
        for i in bits.indices where bits[i] && o.bits[i] { n += 1 }
        return n
    }
}

/// One thing the outliner traced.
struct Outline: Equatable {
    /// Normalised to the frame the 601 looks at, origin top left.
    var box: CGRect
    /// YOLOE's prompt-free score (its best word, the word itself ignored).
    var score: Float
    var mask: OutlineMask
}

/// The photo test's numbers. Selection = outline.py (test2's box-source rules); trims = combo.json (T2 + T3 + T4).
enum OutlineRules {
    /// The outliner's floor before selection (outline.py: conf 0.001).
    static let floorScore: Float = 0.001
    /// Shorter side under this many pixels of the frame: not a thing (outline.py: min side 12 px).
    static let minSidePixels: CGFloat = 12
    /// Class-agnostic overlap between kept boxes (outline.py: NMS 0.6, the box with the higher score stays).
    static let selectIoU: CGFloat = 0.6
    /// At most this many outlines a frame, highest scores first (outline.py: top 12).
    static let maxOutlines = 12
    /// T4: an outline scoring under this is dropped.
    static let minScore: Float = 0.3
    /// T2: the smaller of two outlines goes when this share of its mask lies inside the other's ...
    static let mergeContain: Double = 0.6
    /// ... or when the two masks overlap at this IoU or more (a part, or a near-double, of the same thing).
    static let mergeIoU: Double = 0.5
    /// T3: an outline on one of the 601's boxes at this box IoU or more is the 601's: its name is said, no question.
    static let spotterIoU: CGFloat = 0.5
    /// The describer's crop (box + 15% margin) under this many pixels on a side is never asked (the app's rule).
    static let minCropPixels: CGFloat = 48
    /// An outline over this share of the frame (a wall, the floor) is never asked: the saliency path's cap.
    static let maxArea: CGFloat = 0.6
}

enum OutlineTrim {
    /// What one outliner frame became, for the team log and the tracker.
    struct Result: Equatable {
        /// Outlines over the floor, before anything.
        var raw = 0
        /// After selection (min side, overlap, top 12).
        var selected = 0
        /// T4: dropped for a low score.
        var lowScore = 0
        /// T2: dropped as a part or a near-double of a bigger outline.
        var merged = 0
        /// T3: on a 601 box, so the 601 names it.
        var by601 = 0
        /// Too small to crop for the describer.
        var tooSmall = 0
        /// Under the 0.5 rule but still on a 601 box by the team's usual rule (TeamGeometry.isKnown): not asked, so
        /// one thing is never said twice, once by the 601 and once by the describer.
        var knownTo601 = 0
        /// Over 0.6 of the frame.
        var tooBig = 0
        /// Left for the describer, nearest the middle first.
        var forDescriber: [CGRect] = []
    }

    /// outline.py: every outline over the floor, highest score first; skip a box whose shorter side is under 12 px of
    /// the frame and one overlapping an already kept box at IoU 0.6 or more; stop at 12.
    static func select(_ raw: [Outline], frameWidth: Int, frameHeight: Int) -> [Outline] {
        let fw = CGFloat(frameWidth), fh = CGFloat(frameHeight)
        var kept: [Outline] = []
        for o in raw.filter({ $0.score >= OutlineRules.floorScore }).sorted(by: { $0.score > $1.score }) {
            if o.box.width * fw < OutlineRules.minSidePixels || o.box.height * fh < OutlineRules.minSidePixels { continue }
            if kept.contains(where: { TeamGeometry.iou($0.box, o.box) >= OutlineRules.selectIoU }) { continue }
            kept.append(o)
            if kept.count >= OutlineRules.maxOutlines { break }
        }
        return kept
    }

    /// T4 then T2, exactly as trim.py's keep_set: low scores go first; then for each pair (in score order) the
    /// smaller mask goes when 60% of it lies inside the other or the two overlap at IoU 0.5. Done on the masks, not
    /// the boxes, so a fan on a dresser stays its own thing.
    static func trim(_ selected: [Outline]) -> (kept: [Outline], lowScore: Int, merged: Int) {
        let scored = selected.filter { $0.score >= OutlineRules.minScore }
        var drop = Set<Int>()
        for a in scored.indices {
            for b in scored.indices where b > a {
                let (small, big) = scored[a].mask.area <= scored[b].mask.area ? (a, b) : (b, a)
                if drop.contains(small) || drop.contains(big) || scored[small].mask.area == 0 { continue }
                let inter = Double(scored[a].mask.overlap(scored[b].mask))
                let union = Double(scored[a].mask.area + scored[b].mask.area) - inter
                if inter / Double(scored[small].mask.area) >= OutlineRules.mergeContain
                    || (union > 0 && inter / union >= OutlineRules.mergeIoU) {
                    drop.insert(small)
                }
            }
        }
        let kept = scored.indices.filter { !drop.contains($0) }.map { scored[$0] }
        return (kept, selected.count - scored.count, drop.count)
    }

    /// T3: whether a 601 box sits on this outline (box IoU 0.5 or more). Then the 601's own box is what is drawn and
    /// said, and the describer is never asked.
    static func isSpotters(_ box: CGRect, spotter: [CGRect]) -> Bool {
        spotter.contains { TeamGeometry.iou(box, $0) >= OutlineRules.spotterIoU }
    }

    /// Whether the describer's crop for this box would be big enough to ask about.
    static func croppable(_ box: CGRect, frameWidth: Int, frameHeight: Int) -> Bool {
        let c = TeamGeometry.cropRect(box)
        let r = CGRect(x: c.minX * CGFloat(frameWidth), y: c.minY * CGFloat(frameHeight),
                       width: c.width * CGFloat(frameWidth), height: c.height * CGFloat(frameHeight)).integral
        return r.width >= OutlineRules.minCropPixels && r.height >= OutlineRules.minCropPixels
    }

    /// Nearest the middle of the frame first (Matt: center first); a tie goes to the bigger box (nearer the person).
    static func centerFirst(_ boxes: [CGRect]) -> [CGRect] {
        func d(_ r: CGRect) -> CGFloat { hypot(r.midX - 0.5, r.midY - 0.5) }
        return boxes.sorted { d($0) != d($1) ? d($0) < d($1) : TeamGeometry.area($0) > TeamGeometry.area($1) }
    }

    /// The whole recipe on one outliner frame: select, T4, T2, crop size, T3, then (app rules, so nothing is said
    /// twice and no wall is asked) anything the 601 already covers and anything over 0.6 of the frame, center first.
    static func run(_ raw: [Outline], spotter: [CGRect], frameWidth: Int, frameHeight: Int) -> Result {
        var r = Result()
        let floored = raw.filter { $0.score >= OutlineRules.floorScore }
        r.raw = floored.count
        let selected = select(floored, frameWidth: frameWidth, frameHeight: frameHeight)
        r.selected = selected.count
        let t = trim(selected)
        r.lowScore = t.lowScore
        r.merged = t.merged
        var left: [CGRect] = []
        for o in t.kept {
            // trim.py checks the crop size first (an outline too small to crop was never asked or swapped).
            if !croppable(o.box, frameWidth: frameWidth, frameHeight: frameHeight) { r.tooSmall += 1; continue }
            if isSpotters(o.box, spotter: spotter) { r.by601 += 1; continue }
            if TeamGeometry.isKnown(o.box, spotter: spotter) { r.knownTo601 += 1; continue }
            if TeamGeometry.area(o.box) > OutlineRules.maxArea { r.tooBig += 1; continue }
            left.append(o.box)
        }
        r.forDescriber = centerFirst(left)
        return r
    }
}
