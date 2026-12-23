package com.mattmacosko.realtimeaicam.team

import android.graphics.Bitmap
import android.graphics.Matrix
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * The one picture space the 601 and the team share on Android: the camera's frame turned upright by CameraX's
 * rotation and, on the front camera, mirrored (rotate first, then mirror), exactly as the 601's letterbox does it.
 * Kept in one place so the 601 (DetectionPipeline) and the team (SpotterTeam) can't drift apart, and checked
 * against a real photo on the emulator (FrameGeometryTest in androidTest).
 */
object FrameGeometry {
    /** Upright size of a [w] x [h] sensor frame turned by [rotationDegrees]. */
    fun uprightSize(w: Int, h: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (rotationDegrees % 180 != 0) h to w else w to h

    /**
     * The 601's letterbox: sensor frame -> upright (rotate, then mirror) -> scaled to fit [dstW] x [dstH], centred.
     * Returns the matrix, the scale and the padding.
     */
    fun letterbox(srcW: Int, srcH: Int, rotationDegrees: Int, mirror: Boolean, dstW: Int, dstH: Int): Triple<Matrix, Float, Pair<Float, Float>> {
        val (uw, uh) = uprightSize(srcW, srcH, rotationDegrees)
        val scale = min(dstW.toFloat() / uw, dstH.toFloat() / uh)
        val m = Matrix()
        m.postTranslate(-srcW / 2f, -srcH / 2f)
        m.postRotate(rotationDegrees.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        m.postScale(scale, scale)
        m.postTranslate(dstW / 2f, dstH / 2f)
        return Triple(m, scale, (dstW - uw * scale) / 2f to (dstH - uh * scale) / 2f)
    }

    /** The sensor frame upright, as the 601 sees it (no scaling). */
    fun upright(src: Bitmap, rotationDegrees: Int, mirror: Boolean): Bitmap {
        if (rotationDegrees % 360 == 0 && !mirror) return src
        val m = Matrix()
        m.postRotate(rotationDegrees.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** Pixel bounds of a top-left normalised box in an image of [w] x [h] (the smallest whole-pixel rect around it). */
    fun pixels(r: Box, w: Int, h: Int): IntArray = intArrayOf(
        floor(r.x * w).toInt().coerceIn(0, w), floor(r.y * h).toInt().coerceIn(0, h),
        ceil(r.maxX * w).toInt().coerceIn(0, w), ceil(r.maxY * h).toInt().coerceIn(0, h),
    )
}
