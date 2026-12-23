package com.mattmacosko.realtimeaicam.team

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * 12/23 review: check the team's crop orientation against the 601's analysis frame with a real picture. The bundled
 * speed-check photo is the upright truth; it is turned into what the camera sensor would hand over for each
 * rotation (and the front camera's mirror), then run back through the app's own code. The team's upright frame,
 * its crop of a box and the 601's letterbox must all match the truth.
 */
@RunWith(AndroidJUnit4::class)
class FrameGeometryTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val truth: Bitmap = ctx.assets.open("speedcheck.jpg").use { BitmapFactory.decodeStream(it) }
        .copy(Bitmap.Config.ARGB_8888, false)

    /** What the sensor hands over when the upright picture is [truth]: un-mirror, then turn back by [rotation]. */
    private fun sensorFrame(rotation: Int, mirror: Boolean): Bitmap {
        val m = Matrix()
        if (mirror) m.postScale(-1f, 1f)
        m.postRotate(-rotation.toFloat())
        return Bitmap.createBitmap(truth, 0, 0, truth.width, truth.height, m, false)
    }

    private fun meanDiff(a: Bitmap, b: Bitmap): Double {
        assertEquals(a.width, b.width); assertEquals(a.height, b.height)
        val pa = IntArray(a.width * a.height); val pb = IntArray(pa.size)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height); b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var sum = 0L
        for (i in pa.indices) for (sh in intArrayOf(16, 8, 0)) sum += abs(((pa[i] shr sh) and 0xFF) - ((pb[i] shr sh) and 0xFF))
        return sum.toDouble() / (pa.size * 3)
    }

    private fun crop(img: Bitmap, r: Box): Bitmap {
        val (x0, y0, x1, y1) = FrameGeometry.pixels(r, img.width, img.height).toList()
        return Bitmap.createBitmap(img, x0, y0, x1 - x0, y1 - y0)
    }

    private fun letterbox(src: Bitmap, rotation: Int, mirror: Boolean): Bitmap {
        val out = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.drawColor(Color.BLACK)
        c.drawBitmap(src, FrameGeometry.letterbox(src.width, src.height, rotation, mirror, 640, 640).first, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    @Test fun everyRotationAndMirrorComesBackToTheSamePicture() {
        val box = Box(0.64, 0.25, 0.32, 0.70)   // the display case with the statue
        val truthCrop = crop(truth, box)
        val truthLetterbox = letterbox(truth, 0, false)
        for (rotation in intArrayOf(0, 90, 180, 270)) for (mirror in booleanArrayOf(false, true)) {
            val sensor = sensorFrame(rotation, mirror)
            val up = FrameGeometry.upright(sensor, rotation, mirror)
            val what = "rotation $rotation mirror $mirror"
            assertTrue("$what upright: ${meanDiff(up, truth)}", meanDiff(up, truth) < 1.0)
            assertTrue("$what crop", meanDiff(crop(up, box), truthCrop) < 1.0)
            val lb = letterbox(sensor, rotation, mirror)
            assertTrue("$what letterbox: ${meanDiff(lb, truthLetterbox)}", meanDiff(lb, truthLetterbox) < 2.0)
        }
    }

    @Test fun aWrongTurnWouldBeCaught() {
        // Control: the check above is not vacuous; a frame turned the wrong way is far from the truth.
        val sensor = sensorFrame(90, false)
        val wrong = FrameGeometry.upright(sensor, 270, false)
        assertTrue(meanDiff(wrong, truth) > 10.0)
    }

    @Test fun theTeamsLookOfACropIsTheSameFromAnyRotation() {
        val embedder = LookEmbedder.load(ctx)!!
        val box = Box(0.64, 0.25, 0.32, 0.70)
        val want = embedder.look(truth, box)!!
        for (rotation in intArrayOf(90, 270)) for (mirror in booleanArrayOf(false, true)) {
            val got = embedder.look(FrameGeometry.upright(sensorFrame(rotation, mirror), rotation, mirror), box)!!
            assertTrue("rotation $rotation mirror $mirror", Look.distance(want, got) < 0.02f)
        }
        embedder.close()
    }
}
