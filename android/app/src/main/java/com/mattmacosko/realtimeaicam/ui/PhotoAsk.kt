package com.mattmacosko.realtimeaicam.ui

import android.content.Context
import android.util.Log
import com.mattmacosko.realtimeaicam.narrator.AnswerText
import com.mattmacosko.realtimeaicam.narrator.ModelLevel
import com.mattmacosko.realtimeaicam.narrator.ModelPicker
import com.mattmacosko.realtimeaicam.narrator.NarratorEngine
import com.mattmacosko.realtimeaicam.narrator.NarratorPrompt
import com.mattmacosko.realtimeaicam.narrator.PhotoKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The describe and ask steps of What's this?, kept in one place so a picture shared in from
 * another app (SharedImageScreen) is described and answered exactly the way a camera shot is.
 */
internal object PhotoAsk {
    private const val TAG = "WhatsThis"

    /** A photo ready for the model: its kind, its question, and the copy the model reads. */
    data class Prepared(val isPage: Boolean, val question: String, val askPhoto: File, val level: ModelLevel)

    /**
     * Paper gets the strict mail reader; anything else (a room, a dog, a street) gets the scene
     * describer. [shot] is the upright 1024 px copy from [prepareShot]. Notes the level Settings >
     * Models wants for this kind of photo and makes the copy the model reads (follow-ups use it),
     * without touching the model yet: [describe] selects the level and runs it under one lock.
     */
    suspend fun prepare(context: Context, engine: NarratorEngine, shot: File): Prepared {
        val isPage = looksLikeAPage(context, shot)
        val question = if (isPage) NarratorPrompt.PAGE_QUESTION else NarratorPrompt.SCENE_QUESTION
        return withContext(Dispatchers.IO) {
            // 1.24: the level for this photo (Settings > Models).
            val level = ModelPicker.level(context, if (isPage) PhotoKind.PAGE else PhotoKind.SCENE)
            Prepared(isPage, question, sizedForModel(context, shot, isPage), level)
        }
    }

    /**
     * Describes a [prepare]d photo off the main thread, never refusing (describeNeverRefusing).
     * The level is selected and every pass run while holding the engine, so another screen
     * cannot switch the level in between. Cancelling the calling coroutine stops it between
     * passes; NarratorEngine.stop(owner) also ends the pass running now.
     */
    suspend fun describe(context: Context, engine: NarratorEngine, prepared: Prepared, owner: Any = Any()): String {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.IO) {
            // [owner] can stop the pass running now too (NarratorEngine.stop).
            engine.runFor(owner) {
                engine.select(prepared.level)
                describeNeverRefusing(context, prepared.askPhoto, prepared.question, prepared.isPage, engine) {
                    job?.isActive == false
                }
            }
        }
    }

    /**
     * Blocking. Answers a follow-up [question] (in [lang], Your language) about [photo]. The
     * question goes to the model in English. "I can't tell for sure, but I can see..." is the
     * trained honest answer, so no refusal retry; only advice a blind person cannot act on
     * ("move closer, turn on a light") is cut.
     */
    fun ask(
        engine: NarratorEngine, photo: File, question: String, lang: String,
        level: ModelLevel? = null, owner: Any = Any(),
    ): NarratorEngine.Answer {
        val english = com.mattmacosko.realtimeaicam.translation.AnswerLanguage.questionForModel(question, lang) { t, from, to ->
            com.mattmacosko.realtimeaicam.translation.YourLanguage.translateBlocking(t, from, to)
        }
        if (lang != "en") Log.i(TAG, "question [$lang] \"$question\" -> \"$english\"")
        // [level]: the one the photo was described with, selected under the same lock as the pass.
        val reply = engine.runFor(owner) {
            level?.let { engine.select(it) }
            engine.describeAnswer(photo, english, NarratorPrompt.ASK)
        }
        val said = reply.text
        return NarratorEngine.Answer(if (tellsThemToRetake(said)) withoutRetakeAdvice(said) else said, reply.hitTokenLimit)
    }

    /**
     * Blocking. A model answer (English) made ready to show and read: never half a sentence (an
     * answer the model was cut off in ends at its last full sentence), then into [lang] when Your
     * language is on. Returns the text and the language it is in.
     */
    fun forPerson(answer: String, hitTokenLimit: Boolean, lang: String): Pair<String, String> {
        val english = AnswerText.completeSentences(answer, hitTokenLimit)
        val out = com.mattmacosko.realtimeaicam.translation.AnswerLanguage.forPerson(english, lang) { t, from, to ->
            com.mattmacosko.realtimeaicam.translation.YourLanguage.translateLinesBlocking(t, from, to)
        }
        if (out.second != "en") Log.i(TAG, "answer en>${out.second}: ${out.first}")
        return out
    }
}
