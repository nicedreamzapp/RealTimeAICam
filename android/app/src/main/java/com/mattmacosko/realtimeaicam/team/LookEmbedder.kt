package com.mattmacosko.realtimeaicam.team

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The team's "is this still the same thing?" check (12/23 review: a 4x4 colour grid can't tell a white printer from
 * a white nightstand or a beige switch plate from a beige vent, and an exposure change flips it). A small image
 * embedding, fully on the phone: MobileNetV3-Small's ImageNet features (torchvision, BSD-3-Clause), the classifier
 * cut off, average-pooled to 576 numbers and scaled to length one, exported by Nice Dreamz to TFLite with int8
 * weights (1.2 MB, about 29 M multiply-adds a crop). The crop is stretched to 160 x 160 by area averaging (plain
 * code, the same arithmetic as the desktop script the threshold was picked with) and its brightness and contrast
 * evened out first (same mean and spread every time), so an exposure change is not a new thing. Two looks
 * are the same thing at cosine distance 0.20 or under (Look.SAME_EMBEDDING, picked from 220 real crops).
 * CPU, one thread; the team's thread only.
 */
class LookEmbedder private constructor(private val interpreter: Interpreter) {
    companion object {
        const val ASSET = "look_embedder.tflite"
        const val SIDE = 160

        fun load(context: Context): LookEmbedder? = try {
            context.assets.openFd(ASSET).use { fd ->
                FileInputStream(fd.fileDescriptor).use { input ->
                    val buf = input.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                    LookEmbedder(Interpreter(buf, Interpreter.Options().apply { numThreads = 1; setUseXNNPACK(true) }))
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("LookEmbedder", "load failed", t)
            null
        }

        /** For each of [n] outputs over [length] source pixels: the source pixels it covers and how much of each. */
        fun areaWeights(length: Int, n: Int): Array<Pair<Int, FloatArray>> {
            val s = length.toDouble() / n
            return Array(n) { i ->
                val a = i * s; val b = (i + 1) * s
                val first = kotlin.math.floor(a).toInt(); val last = minOf(length, kotlin.math.ceil(b).toInt())
                first to FloatArray(last - first) { k -> val j = first + k; ((minOf(b, j + 1.0) - maxOf(a, j.toDouble())) / s).toFloat() }
            }
        }

        /**
         * Area-average [argb] ([w] x [h]) to [n] x [n] RGB in 0..1, written channel by channel (NCHW) into [out].
         * Separable: rows first, then columns.
         */
        fun areaResize(argb: IntArray, w: Int, h: Int, n: Int, out: FloatArray) {
            val wx = areaWeights(w, n); val wy = areaWeights(h, n)
            val rows = FloatArray(h * n * 3)
            for (y in 0 until h) for (ox in 0 until n) {
                val (first, ws) = wx[ox]
                var r = 0f; var g = 0f; var b = 0f
                for (k in ws.indices) {
                    val p = argb[y * w + first + k]; val q = ws[k]
                    r += q * ((p shr 16) and 0xFF); g += q * ((p shr 8) and 0xFF); b += q * (p and 0xFF)
                }
                val at = (y * n + ox) * 3
                rows[at] = r / 255f; rows[at + 1] = g / 255f; rows[at + 2] = b / 255f
            }
            val plane = n * n
            for (oy in 0 until n) {
                val (first, ws) = wy[oy]
                for (ox in 0 until n) {
                    var r = 0f; var g = 0f; var b = 0f
                    for (k in ws.indices) {
                        val at = ((first + k) * n + ox) * 3; val q = ws[k]
                        r += q * rows[at]; g += q * rows[at + 1]; b += q * rows[at + 2]
                    }
                    out[oy * n + ox] = r; out[plane + oy * n + ox] = g; out[2 * plane + oy * n + ox] = b
                }
            }
        }

        /** Even out brightness and contrast: mean 0.45, spread 0.22 over all three channels, kept in 0..1. */
        fun normalize(x: FloatArray) {
            var sum = 0.0
            for (v in x) sum += v
            val m = (sum / x.size).toFloat()
            var sq = 0.0
            for (v in x) sq += (v - m) * (v - m)
            val s = max(sqrt(sq / x.size).toFloat(), 0.02f)
            for (i in x.indices) x[i] = ((x[i] - m) / s * 0.22f + 0.45f).coerceIn(0f, 1f)
        }
    }

    private val outSize = interpreter.getOutputTensor(0).numElements()
    private val input = ByteBuffer.allocateDirect(SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(outSize * 4).order(ByteOrder.nativeOrder())
    private val floats = FloatArray(SIDE * SIDE * 3)
    private val pixels = IntArray(SIDE * SIDE)
    private var src = IntArray(0)

    /** The look of [rect] (top-left normalised) in [img], or null for a box under 8 pixels a side. */
    fun look(img: Bitmap, rect: Box): Look? {
        val (x0, y0, x1, y1) = FrameGeometry.pixels(rect, img.width, img.height).toList()
        val w = x1 - x0; val h = y1 - y0
        if (w < 8 || h < 8) return null
        if (src.size < w * h) src = IntArray(w * h)
        img.getPixels(src, 0, w, x0, y0, w, h)
        areaResize(src, w, h, SIDE, floats)
        return embed()
    }

    /** The look of a whole bitmap (tests, and a crop already cut out). */
    fun look(img: Bitmap): Look? = look(img, Box.UNIT)

    private fun embed(): Look? {
        normalize(floats)
        input.rewind(); input.asFloatBuffer().put(floats); input.rewind()
        output.rewind()
        return try {
            interpreter.run(input, output)
            output.rewind()
            val v = FloatArray(outSize)
            output.asFloatBuffer().get(v)
            Look(v, embedded = true)
        } catch (t: Throwable) {
            null
        }
    }

    fun close() { interpreter.close() }
}
