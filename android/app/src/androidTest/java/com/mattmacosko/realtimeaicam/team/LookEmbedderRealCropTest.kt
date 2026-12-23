package com.mattmacosko.realtimeaicam.team

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * 12/23 review: the look-alike cases on real crops (the 12/19 photo set's YOLOE outlines). A white printer and a
 * white nightstand, a white nightstand and white pillows, a beige louvred vent and a beige switch plate, a glass jar
 * and the switch plate: the old 4x4 colour look calls each pair the same thing; the embedding must tell them apart.
 * And the same crop darker (x0.65) or brighter (x1.25), which flipped the colour look, must stay the same thing.
 * pairs.json also holds the distance the desktop export gave, so the phone's own preprocessing is checked too.
 */
@RunWith(AndroidJUnit4::class)
class LookEmbedderRealCropTest {
    private val test = InstrumentationRegistry.getInstrumentation().context
    private fun img(name: String) = test.assets.open("team-realcrops/$name").use { BitmapFactory.decodeStream(it) }

    @Test fun lookAlikesAreToldApartAndTheSameThingSurvivesExposure() {
        val embedder = LookEmbedder.load(InstrumentationRegistry.getInstrumentation().targetContext)!!
        val pairs = JSONArray(test.assets.open("team-realcrops/pairs.json").bufferedReader().readText())
        val report = StringBuilder()
        var lookAlikes = 0; var same = 0
        for (i in 0 until pairs.length()) {
            val p = pairs.getJSONObject(i)
            val a = img(p.getString("a")); val b = img(p.getString("b"))
            val ea = embedder.look(a)!!; val eb = embedder.look(b)!!
            val d = Look.distance(ea, eb)
            val colourSame = Thumb(a.width, a.height, IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) })
                .look(Box.UNIT)!!.matches(Thumb(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }).look(Box.UNIT)!!)
            report.append("${p.getString("kind")} ${p.getString("a")}~${p.getString("b")}: phone %.3f desktop %.3f colour-same %b\n".format(d, p.getDouble("embed"), colourSame))
            assertTrue("phone vs desktop preprocessing: $report", abs(d - p.getDouble("embed")) < 0.10)
            if (p.getString("kind") == "different") {
                lookAlikes++
                assertTrue("look-alike must differ: $report", !ea.matches(eb))
                assertTrue("the colour look calls it the same (the bug): $report", colourSame)
            } else {
                same++
                assertTrue("same thing must match: $report", ea.matches(eb))
            }
        }
        android.util.Log.i("LookEmbedderRealCropTest", report.toString())
        assertTrue(lookAlikes >= 5 && same >= 6)
        embedder.close()
    }

    @Test fun anExposureChangeFlipsTheColourLookButNotTheEmbedding() {
        val embedder = LookEmbedder.load(InstrumentationRegistry.getInstrumentation().targetContext)!!
        val a = img("same0.png"); val dark = img("same0_dark.png")
        fun colour(b: android.graphics.Bitmap) = Thumb(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }).look(Box.UNIT)!!
        assertFalse(colour(a).matches(colour(dark)))
        assertTrue(embedder.look(a)!!.matches(embedder.look(dark)!!))
        embedder.close()
    }
}
