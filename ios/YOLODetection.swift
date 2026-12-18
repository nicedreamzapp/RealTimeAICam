import CoreGraphics
import Foundation

struct YOLODetection: Identifiable, Equatable {
    /// Who found the box. The 601 (`spotter`) names what it knows; a box it has no name for is an
    /// `unknown` until the vision model (`describer`) names it (the team, Matt 12/18).
    enum Source: Equatable { case spotter, unknown, describer }

    let id: UUID
    let classIndex: Int
    let className: String
    let score: Float
    let rect: CGRect
    var source: Source = .spotter

    /// Standard initializer - generates a new UUID
    init(classIndex: Int, className: String, score: Float, rect: CGRect) {
        self.id = UUID()
        self.classIndex = classIndex
        self.className = className
        self.score = score
        self.rect = rect
    }

    /// Initializer with stable ID for tracking
    init(id: UUID, classIndex: Int, className: String, score: Float, rect: CGRect, source: Source = .spotter) {
        self.id = id
        self.classIndex = classIndex
        self.className = className
        self.score = score
        self.rect = rect
        self.source = source
    }

    static func == (lhs: YOLODetection, rhs: YOLODetection) -> Bool {
        lhs.classIndex == rhs.classIndex &&
            lhs.className == rhs.className &&
            lhs.score == rhs.score &&
            lhs.rect == rhs.rect &&
            lhs.source == rhs.source
    }
}
