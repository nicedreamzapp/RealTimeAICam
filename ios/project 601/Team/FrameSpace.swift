import CoreGraphics
import Foundation

/// The one coordinate space the 601's boxes, the team's boxes and the overlay share, in every way the phone is
/// held (Matt 12/18: "Yes fix sideways now").
///
/// The camera hands over frames already turned upright for the way the phone is held (the rotation coordinator,
/// see CameraViewModel.updateVideoRotation), so in portrait, upside down and both landscapes the frame and the 601's
/// view of it are the same picture. Only when the phone's reported orientation does not match the frame's shape
/// (lying flat after being held sideways, or the two disagreeing for a moment) does the 601 turn the frame a quarter
/// clockwise before looking (MetalImageResizer.rotate90). Its boxes are then in that turned picture. Everything here
/// is normalised 0...1 with the origin at the top left.
enum FrameSpace {
    /// Same rule as MetalImageResizer.resize: turn when the frame's shape doesn't match the phone's orientation.
    static func needsQuarterTurn(width: Int, height: Int, isPortrait: Bool) -> Bool {
        (isPortrait && width > height) || (!isPortrait && height > width)
    }

    /// Width and height of the picture the 601 actually looks at.
    static func viewSize(bufferWidth: Int, bufferHeight: Int, turned: Bool) -> (width: Int, height: Int) {
        turned ? (bufferHeight, bufferWidth) : (bufferWidth, bufferHeight)
    }

    /// A box in pixels of the 601's view, normalised to that view.
    static func normalized(x: Float, y: Float, w: Float, h: Float,
                           bufferWidth: Int, bufferHeight: Int, turned: Bool) -> (x: Float, y: Float, w: Float, h: Float) {
        let v = viewSize(bufferWidth: bufferWidth, bufferHeight: bufferHeight, turned: turned)
        let vw = Float(v.width), vh = Float(v.height)
        return (x / vw, y / vh, w / vw, h / vh)
    }

    /// A box in the frame as the camera handed it over, moved into the 601's view (a quarter turn clockwise when
    /// turned: the frame's top edge becomes the right edge). Same as Core Image / Vision orientation `.right`.
    static func fromBuffer(_ r: CGRect, turned: Bool) -> CGRect {
        guard turned else { return r }
        return CGRect(x: 1 - r.maxY, y: r.minX, width: r.height, height: r.width)
    }

    /// The other way: a box in the 601's view, back in the frame as the camera handed it over.
    static func toBuffer(_ r: CGRect, turned: Bool) -> CGRect {
        guard turned else { return r }
        return CGRect(x: r.minY, y: 1 - r.maxX, width: r.height, height: r.width)
    }
}
