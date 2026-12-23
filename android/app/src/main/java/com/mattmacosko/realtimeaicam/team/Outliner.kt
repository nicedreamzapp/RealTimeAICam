package com.mattmacosko.realtimeaicam.team

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The QUALITY level's outliner on Android: YOLOE-26s prompt-free seg (Ultralytics yoloe-26s-seg-pf, AGPL-3.0),
 * the one the 12/19 photo test and the iPhone use, its own labels ignored. Exported to LiteRT (TFLite) fp32, 640 px,
 * end-to-end head, no NMS: input [1, 3, 640, 640] RGB 0..1; one output of 1,000 rows `x1 y1 x2 y2 score class` +
 * 32 mask weights (in the 640 px letterboxed input), and 32 mask prototypes on a 160 x 160 grid. Same decode as the
 * iPhone's Outliner.swift. Runs on the CPU (XNNPACK), so it never competes with the 601 on the GPU.
 * Downloaded on first QUALITY need (OutlinerModel), loaded only at QUALITY, let go when the level steps down.
 * Not thread safe: the team's thread only.
 */
class Outliner private constructor(private val interpreter: Interpreter) {
    companion object {
        const val INPUT = 640
        const val GRID = 160
        private const val ROWS_MAX = 1000

        /** Loads the downloaded model, or null when it isn't here or won't load. */
        fun load(file: File): Outliner? = try {
            val buffer = FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()) }
            val options = Interpreter.Options().apply {
                numThreads = min(4, Runtime.getRuntime().availableProcessors())
                setUseXNNPACK(true)
            }
            Outliner(Interpreter(buffer, options))
        } catch (t: Throwable) {
            android.util.Log.w("Outliner", "load failed", t)
            null
        }
    }

    private val inputNchw: Boolean
    private val detIndex: Int
    private val protoIndex: Int
    private val rows: Int
    private val cols: Int
    private val protosChannelsFirst: Boolean

    init {
        val inShape = interpreter.getInputTensor(0).shape()
        inputNchw = inShape.size == 4 && inShape[1] == 3
        var d = -1; var p = -1
        for (i in 0 until interpreter.outputTensorCount) {
            val s = interpreter.getOutputTensor(i).shape()
            if (s.size == 3 && s[2] >= 6 + 32) d = i
            if (s.size == 4 && (s[1] == 32 || s[3] == 32)) p = i
        }
        require(d >= 0 && p >= 0) { "unexpected outliner outputs" }
        detIndex = d; protoIndex = p
        val ds = interpreter.getOutputTensor(d).shape()
        rows = min(ds[1], ROWS_MAX); cols = ds[2]
        protosChannelsFirst = interpreter.getOutputTensor(p).shape()[1] == 32
    }

    private val inputBuffer = ByteBuffer.allocateDirect(INPUT * INPUT * 3 * 4).order(ByteOrder.nativeOrder())
    private val inputFloats = FloatArray(INPUT * INPUT * 3)
    private val pixels = IntArray(INPUT * INPUT)
    private val detBuffer = ByteBuffer.allocateDirect(interpreter.getOutputTensor(detIndex).numBytes()).order(ByteOrder.nativeOrder())
    private val protoBuffer = ByteBuffer.allocateDirect(interpreter.getOutputTensor(protoIndex).numBytes()).order(ByteOrder.nativeOrder())
    private val det = FloatArray(interpreter.getOutputTensor(detIndex).numElements())
    private val protos = FloatArray(interpreter.getOutputTensor(protoIndex).numElements())
    private val letterbox = Bitmap.createBitmap(INPUT, INPUT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(letterbox)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()

    /** Every outline over the floor in [image] (upright, as the 601 sees it), boxes normalised to it. Masks only for the selected. */
    fun outline(image: Bitmap): Pair<List<Outline>, Int>? {
        val w = image.width; val h = image.height
        if (w <= 0 || h <= 0) return null
        val side = INPUT.toFloat()
        val scale = min(side / w, side / h)
        val padX = (side - w * scale) / 2; val padY = (side - h * scale) / 2

        // The maker's letterbox: scaled to fit 640, centred, grey (114) bars.
        canvas.drawColor(Color.rgb(114, 114, 114))
        matrix.reset(); matrix.postScale(scale, scale); matrix.postTranslate(padX, padY)
        canvas.drawBitmap(image, matrix, paint)
        letterbox.getPixels(pixels, 0, INPUT, 0, 0, INPUT, INPUT)
        val n = INPUT * INPUT
        if (inputNchw) {
            for (i in 0 until n) {
                val px = pixels[i]
                inputFloats[i] = ((px shr 16) and 0xFF) / 255f
                inputFloats[n + i] = ((px shr 8) and 0xFF) / 255f
                inputFloats[2 * n + i] = (px and 0xFF) / 255f
            }
        } else {
            var j = 0
            for (px in pixels) {
                inputFloats[j] = ((px shr 16) and 0xFF) / 255f
                inputFloats[j + 1] = ((px shr 8) and 0xFF) / 255f
                inputFloats[j + 2] = (px and 0xFF) / 255f
                j += 3
            }
        }
        inputBuffer.rewind(); inputBuffer.asFloatBuffer().put(inputFloats); inputBuffer.rewind()
        detBuffer.rewind(); protoBuffer.rewind()
        val outputs = HashMap<Int, Any>()
        outputs[detIndex] = detBuffer
        outputs[protoIndex] = protoBuffer
        try {
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(inputBuffer), outputs)
        } catch (t: Throwable) {
            return null
        }
        detBuffer.rewind(); detBuffer.asFloatBuffer().get(det)

        data class Row(val outline: Outline, val index: Int, val lb: FloatArray)
        val found = ArrayList<Row>()
        for (i in 0 until rows) {
            val at = i * cols
            val score = det[at + 4]
            if (score < OutlineRules.FLOOR_SCORE) continue
            val x1 = det[at]; val y1 = det[at + 1]; val x2 = det[at + 2]; val y2 = det[at + 3]
            val fx1 = max(0f, min(w.toFloat(), (x1 - padX) / scale)); val fy1 = max(0f, min(h.toFloat(), (y1 - padY) / scale))
            val fx2 = max(0f, min(w.toFloat(), (x2 - padX) / scale)); val fy2 = max(0f, min(h.toFloat(), (y2 - padY) / scale))
            if (fx2 <= fx1 || fy2 <= fy1) continue
            val box = Box((fx1 / w).toDouble(), (fy1 / h).toDouble(), ((fx2 - fx1) / w).toDouble(), ((fy2 - fy1) / h).toDouble())
            found.add(Row(Outline(box, score, OutlineMask.EMPTY), i, floatArrayOf(x1, y1, x2, y2)))
        }
        val selected = OutlineTrim.select(found.map { it.outline }, w, h)
        var protosRead = false
        val result = ArrayList<Outline>()
        for (o in selected) {
            if (o.score < OutlineRules.MIN_SCORE) { result.add(o); continue }
            val row = found.firstOrNull { it.outline === o } ?: continue
            if (!protosRead) { protoBuffer.rewind(); protoBuffer.asFloatBuffer().get(protos); protosRead = true }
            val weights = FloatArray(32) { det[row.index * cols + 6 + it] }
            result.add(o.copy(mask = mask(weights, row.lb)))
        }
        return result to found.size
    }

    /** One mask, the maker's way: the 32 weights times the prototypes, cut to the box, over 0 before the sigmoid. */
    private fun mask(weights: FloatArray, box: FloatArray): OutlineMask {
        val g = GRID
        val cell = INPUT.toFloat() / g
        val gx0 = max(0, floor(box[0] / cell).toInt()); val gy0 = max(0, floor(box[1] / cell).toInt())
        val gx1 = min(g, ceil(box[2] / cell).toInt()); val gy1 = min(g, ceil(box[3] / cell).toInt())
        val bits = BooleanArray(g * g)
        if (gx1 <= gx0 || gy1 <= gy0) return OutlineMask(g, g, bits)
        val plane = g * g
        for (gy in gy0 until gy1) {
            val cy = (gy + 0.5f) * cell
            if (cy < box[1] || cy > box[3]) continue
            for (gx in gx0 until gx1) {
                val cx = (gx + 0.5f) * cell
                if (cx < box[0] || cx > box[2]) continue
                var v = 0f
                if (protosChannelsFirst) {
                    val base = gy * g + gx
                    for (k in 0 until 32) v += weights[k] * protos[k * plane + base]
                } else {
                    val base = (gy * g + gx) * 32
                    for (k in 0 until 32) v += weights[k] * protos[base + k]
                }
                if (v > 0) bits[gy * g + gx] = true
            }
        }
        return OutlineMask(g, g, bits)
    }

    /** One frame through this outliner, in ms; null if it failed. */
    fun timeFrame(image: Bitmap): Double? {
        val t = SystemClock.elapsedRealtimeNanos()
        outline(image) ?: return null
        return (SystemClock.elapsedRealtimeNanos() - t) / 1e6
    }

    fun close() {
        interpreter.close()
        letterbox.recycle()
    }
}
