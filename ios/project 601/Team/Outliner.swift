import CoreImage
import CoreML
import CoreVideo
import QuartzCore
import Foundation

/// The QUALITY level's outliner: YOLOE-26s prompt-free seg (yoloe26s_pf), the one the 12/19 photo test used, its own
/// labels ignored. It traces every separate thing in the frame; OutlineTrim decides which ones the describer names.
///
/// Exported the maker's way (fp16, 640, end-to-end head, no NMS): one output of up to 1,000 rows
/// `x1 y1 x2 y2 score class` + 32 mask weights (in the 640 px letterboxed input), and 32 mask prototypes on a
/// 160 x 160 grid. Loaded only at QUALITY (SpotterTeam), let go when the level steps down. On the iPhone 12 it takes
/// about 480 ms a frame, which is why FAST and BASIC never load it. Not in the app: downloaded from our server the
/// first time a QUALITY phone needs it (OutlinerStore). Not thread safe: the team's queue only.
final class Outliner {
    static let modelName = "yoloe26s_pf"
    static let inputSize = 640
    static let gridSize = 160

    /// The compiled model: the downloaded copy (OutlinerStore), or one inside the app if a build ever carries it.
    static var modelURL: URL? {
        Bundle.main.url(forResource: modelName, withExtension: "mlmodelc") ?? OutlinerStore.modelURL()
    }

    /// Whether the outliner is on the phone and can be loaded now.
    static var isAvailable: Bool { modelURL != nil }

    private let model: MLModel
    private let inputName: String
    private let pixelFormat: OSType
    private let context = CIContext(options: [.useSoftwareRenderer: false])
    private var pool: CVPixelBufferPool?

    init?() {
        guard let url = Self.modelURL else { return nil }
        let config = MLModelConfiguration()
        config.computeUnits = .all
        guard let model = try? MLModel(contentsOf: url, configuration: config) else { return nil }
        self.model = model
        let input = model.modelDescription.inputDescriptionsByName.first { $0.value.type == .image }
        inputName = input?.key ?? "image"
        pixelFormat = input?.value.imageConstraint?.pixelFormatType ?? kCVPixelFormatType_32BGRA
    }

    /// Every outline over the floor in `image` (already turned the way the 601 sees the frame), boxes normalised to
    /// it. Masks are made only for the outlines that survive selection (at most 12), not for all 1,000 rows.
    func outline(_ image: CIImage) -> (selected: [Outline], raw: Int)? {
        let w = Int(image.extent.width), h = Int(image.extent.height)
        guard w > 0, h > 0, let input = letterbox(image) else { return nil }
        let side = Float(Self.inputSize)
        let scale = min(side / Float(w), side / Float(h))
        let padX = (side - Float(w) * scale) / 2, padY = (side - Float(h) * scale) / 2

        guard let features = try? MLDictionaryFeatureProvider(dictionary: [inputName: MLFeatureValue(pixelBuffer: input)]),
              let out = try? model.prediction(from: features) else { return nil }
        let arrays = out.featureNames.compactMap { out.featureValue(for: $0)?.multiArrayValue }
        guard let det = arrays.first(where: { $0.shape.count == 3 && $0.shape[2].intValue >= 6 + 32 }),
              let protos = arrays.first(where: { $0.shape.count == 4 && $0.shape[1].intValue == 32 }),
              det.strides.count == 3, protos.strides.count == 4 else { return nil }

        let rows = det.shape[1].intValue
        let rs = det.strides[1].intValue, cs = det.strides[2].intValue
        struct Row { let outline: Outline; let index: Int; let lb: (Float, Float, Float, Float) }
        var found: [Row] = []
        let empty = OutlineMask(width: 0, height: 0, bits: [])
        for i in 0 ..< rows {
            let at = i * rs
            let score = Self.float(det, at + 4 * cs)
            guard score >= OutlineRules.floorScore else { continue }
            let x1 = Self.float(det, at), y1 = Self.float(det, at + cs)
            let x2 = Self.float(det, at + 2 * cs), y2 = Self.float(det, at + 3 * cs)
            // Back to the frame, kept inside it (the maker clips boxes to the picture).
            let fx1 = max(0, min(Float(w), (x1 - padX) / scale)), fy1 = max(0, min(Float(h), (y1 - padY) / scale))
            let fx2 = max(0, min(Float(w), (x2 - padX) / scale)), fy2 = max(0, min(Float(h), (y2 - padY) / scale))
            guard fx2 > fx1, fy2 > fy1 else { continue }
            let box = CGRect(x: CGFloat(fx1 / Float(w)), y: CGFloat(fy1 / Float(h)),
                             width: CGFloat((fx2 - fx1) / Float(w)), height: CGFloat((fy2 - fy1) / Float(h)))
            found.append(Row(outline: Outline(box: box, score: score, mask: empty), index: i, lb: (x1, y1, x2, y2)))
        }
        let selected = OutlineTrim.select(found.map(\.outline), frameWidth: w, frameHeight: h)
        // Masks for the selected rows: the maker's way, the 32 weights times the prototypes, cut to the box,
        // over 0.5 after the sigmoid (= over 0 before it). Only for outlines the score cut (T4) keeps; the rest are
        // dropped before any mask is looked at, so they get an empty one.
        var result: [Outline] = []
        for o in selected {
            guard o.score >= OutlineRules.minScore else { result.append(o); continue }
            guard let row = found.first(where: { $0.outline == o }) else { continue }
            var m = o
            var weights = [Float](repeating: 0, count: 32)
            for k in 0 ..< 32 { weights[k] = Self.float(det, row.index * rs + (6 + k) * cs) }
            switch protos.dataType {
            case .float16:
                m.mask = Self.mask(protos.dataPointer.assumingMemoryBound(to: Float16.self), strides: protos.strides,
                                   weights: weights, box: row.lb)
            case .float32:
                m.mask = Self.mask(protos.dataPointer.assumingMemoryBound(to: Float.self), strides: protos.strides,
                                   weights: weights, box: row.lb)
            default:
                continue
            }
            result.append(m)
        }
        return (result, found.count)
    }

    /// One mask, reading the prototypes through one typed pointer (no per-read type switch).
    private static func mask<T: BinaryFloatingPoint>(_ p: UnsafePointer<T>, strides: [NSNumber], weights: [Float],
                                                     box: (Float, Float, Float, Float)) -> OutlineMask {
        let g = gridSize
        let cell = Float(inputSize) / Float(g)
        let ps = (strides[1].intValue, strides[2].intValue, strides[3].intValue)
        // Grid cells whose centre lies inside the box (in the letterboxed input).
        let gx0 = max(0, Int((box.0 / cell).rounded(.down))), gy0 = max(0, Int((box.1 / cell).rounded(.down)))
        let gx1 = min(g, Int((box.2 / cell).rounded(.up))), gy1 = min(g, Int((box.3 / cell).rounded(.up)))
        var bits = [Bool](repeating: false, count: g * g)
        guard gx1 > gx0, gy1 > gy0 else { return OutlineMask(width: g, height: g, bits: bits) }
        for gy in gy0 ..< gy1 {
            let cy = (Float(gy) + 0.5) * cell
            guard cy >= box.1, cy <= box.3 else { continue }
            for gx in gx0 ..< gx1 {
                let cx = (Float(gx) + 0.5) * cell
                guard cx >= box.0, cx <= box.2 else { continue }
                var v: Float = 0
                let base = gy * ps.1 + gx * ps.2
                for k in 0 ..< 32 { v += weights[k] * Float(p[k * ps.0 + base]) }
                if v > 0 { bits[gy * g + gx] = true }
            }
        }
        return OutlineMask(width: g, height: g, bits: bits)
    }

    /// An empty frame in the camera's own format (BGRA, IOSurface backed), for warming the model up the way live
    /// frames arrive.
    static func cameraFormatBuffer(width: Int = 1920, height: Int = 1080) -> CVPixelBuffer? {
        var pb: CVPixelBuffer?
        let attrs: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [:],
                                    kCVPixelBufferMetalCompatibilityKey as String: true]
        CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pb)
        return pb
    }

    /// One frame through this outliner (its own CIContext, letterbox, model and masks), in ms; nil if it failed.
    func timeFrame(_ pb: CVPixelBuffer) -> Double? {
        let t = CACurrentMediaTime()
        guard outline(CIImage(cvPixelBuffer: pb)) != nil else { return nil }
        return (CACurrentMediaTime() - t) * 1000
    }

    private static func float(_ a: MLMultiArray, _ i: Int) -> Float {
        switch a.dataType {
        case .float16: Float(a.dataPointer.assumingMemoryBound(to: Float16.self)[i])
        case .double: Float(a.dataPointer.assumingMemoryBound(to: Double.self)[i])
        case .int32: Float(a.dataPointer.assumingMemoryBound(to: Int32.self)[i])
        default: a.dataPointer.assumingMemoryBound(to: Float.self)[i]
        }
    }

    /// The maker's letterbox: scaled to fit 640, centred, grey (114) bars.
    private func letterbox(_ source: CIImage) -> CVPixelBuffer? {
        if pool == nil {
            let attrs: [String: Any] = [
                kCVPixelBufferPixelFormatTypeKey as String: pixelFormat,
                kCVPixelBufferWidthKey as String: Self.inputSize,
                kCVPixelBufferHeightKey as String: Self.inputSize,
                kCVPixelBufferIOSurfacePropertiesKey as String: [:],
            ]
            CVPixelBufferPoolCreate(nil, nil, attrs as CFDictionary, &pool)
        }
        guard let pool else { return nil }
        var out: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &out)
        guard let out else { return nil }
        let s = CGFloat(Self.inputSize)
        let w = source.extent.width, h = source.extent.height
        let scale = min(s / w, s / h)
        let canvas = CGRect(x: 0, y: 0, width: s, height: s)
        let gray = CIImage(color: CIColor(red: 114 / 255, green: 114 / 255, blue: 114 / 255)).cropped(to: canvas)
        let image = source
            .transformed(by: CGAffineTransform(translationX: -source.extent.minX, y: -source.extent.minY))
            .transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            .transformed(by: CGAffineTransform(translationX: (s - w * scale) / 2, y: (s - h * scale) / 2))
            .composited(over: gray)
        context.render(image, to: out, bounds: canvas, colorSpace: CGColorSpaceCreateDeviceRGB())
        return out
    }
}
