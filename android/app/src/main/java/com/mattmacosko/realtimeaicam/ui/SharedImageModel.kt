package com.mattmacosko.realtimeaicam.ui

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.mattmacosko.realtimeaicam.AppLang
import com.mattmacosko.realtimeaicam.R
import com.mattmacosko.realtimeaicam.narrator.ModelLevel
import com.mattmacosko.realtimeaicam.narrator.ModelPicker
import com.mattmacosko.realtimeaicam.narrator.PhotoKind
import com.mattmacosko.realtimeaicam.narrator.NarratorEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One follow-up: the question, then its answer (null while waiting or thinking) and the answer's language. */
data class SharedQa(val question: String, val answer: String? = null, val lang: String = "en")

/** A line for the screen to say: an app line (in the app's language) or a model result. */
data class SharedSpeech(val text: String, val lang: String, val result: Boolean)

/**
 * The work behind the Shared picture screen, kept outside the screen so a fold, dark mode or font
 * change never starts the model over (a recreation during a 2-minute describe used to queue a
 * second and third describe behind the first). Process death is covered by [state]: the
 * description and answers come back, and anything unfinished runs again.
 */
class SharedImageModel(app: Application, private val state: SavedStateHandle) : AndroidViewModel(app) {
    private val engine = NarratorEngine.get(app)

    var shareId: Long = state[KEY_ID] ?: 0L
        private set
    var phase by mutableStateOf(state[KEY_PHASE] ?: LOOKING)
        private set
    var description by mutableStateOf(state[KEY_DESC] ?: AppLang.str(R.string.f_wt_looking_shown))
        private set
    var descriptionLang by mutableStateOf(state[KEY_DESC_LANG] ?: AppLang.code())
        private set
    var isAsking by mutableStateOf(false)
        private set
    /** No model at all on the phone: the screen offers the download once. */
    var noModel by mutableStateOf(false)
        private set
    /** The picture, upright and at most 1024 px (prepareShot), once it is decoded. */
    var photo by mutableStateOf<android.graphics.Bitmap?>(null)
        private set
    val qa = mutableStateListOf<SharedQa>().apply {
        state.get<ArrayList<String>>(KEY_QA)?.chunked(3)?.forEach { (q, a, l) -> add(SharedQa(q, a.ifEmpty { null }, l)) }
    }
    private var askPhotoPath: String? = state[KEY_ASK_PHOTO]

    /** Lines to say, buffered so one made during a recreation is said by the next screen. */
    val speech = Channel<SharedSpeech>(Channel.BUFFERED)

    private var visible = true

    /**
     * The language answers are read in, asked at the moment it is needed (the screen's
     * SpeechAnnouncer.outputLanguage): on a cold start Your language's packs are only known a
     * moment later, and the first answer is minutes away.
     */
    var languageSource: (() -> String)? = null

    private fun language(): String = languageSource?.invoke()
        ?: com.mattmacosko.realtimeaicam.translation.YourLanguage.active(getApplication())
    private var work: Job? = null
    /** The shared file and its upright shot, kept so a lost model copy can be made again. */
    private var sharedPath: String? = state[KEY_SHARED]
    /** The level the picture was described with (follow-ups use the same one). */
    private var levelKey: String? = state[KEY_LEVEL]

    /**
     * Starts on [shared] (a new share starts over; the same one, after a recreation, just carries
     * on). One job does everything in order (picture, description, then waiting questions), so
     * there is never a second job to lose track of.
     */
    fun open(shared: SharedPhoto) {
        if (shared.id != shareId) {
            work?.cancel()
            engine.stop(this)
            work = null
            isAsking = false
            shareId = shared.id
            phase = LOOKING
            description = AppLang.str(R.string.f_wt_looking_shown)
            descriptionLang = AppLang.code()
            askPhotoPath = null
            levelKey = null
            photo = null
            qa.clear()
        } else if (work?.isActive == true) {
            return
        }
        sharedPath = shared.file.path
        save()
        val id = shared.id
        val shot = File(shared.file.parentFile, "shot-$id.jpg")
        work = viewModelScope.launch {
            try {
                if (photo == null) {
                    val bitmap = withContext(Dispatchers.IO) { prepareShot(shared.file, shot) }
                    if (bitmap == null) {
                        fail(AppLang.str(R.string.h_share_open_failed))
                        return@launch
                    }
                    photo = bitmap
                }
                if (phase == FAILED) return@launch
                if (phase == LOOKING) {
                    appLine(AppLang.str(R.string.h_share_looking), show = false)
                    // Settings > Models only ever runs a level already on the phone
                    // (ModelPicker.level), so nothing downloads here. The model loads once,
                    // inside the first describe pass.
                    if (!withContext(Dispatchers.IO) { engine.hasAnyModel() }) {
                        noModel = true
                        fail(AppLang.str(R.string.f_wt_model_missing))
                        return@launch
                    }
                    val started = System.currentTimeMillis()
                    val prepared = PhotoAsk.prepare(getApplication(), engine, shot)
                    askPhotoPath = prepared.askPhoto.path
                    levelKey = prepared.level.key
                    save()
                    // The picked level isn't here: say once which one answers instead.
                    ModelPicker.fallbackLine(getApplication(), if (prepared.isPage) PhotoKind.PAGE else PhotoKind.SCENE)
                        ?.let { appLine(it, show = false) }
                    val said = PhotoAsk.describe(getApplication(), engine, prepared, owner = this@SharedImageModel)
                    ensureActive()
                    Log.i(TAG, "shared picture described in ${System.currentTimeMillis() - started} ms " +
                        "(level ${engine.loadedLevel?.key}, ${if (prepared.isPage) "page" else "scene"}): $said")
                    if (said.isBlank()) {
                        phase = DESCRIBED
                        appLine(AppLang.str(R.string.f_wt_hard_to_see))
                    } else {
                        // Still "Looking…" with the hourglass while Your language translation runs.
                        val lang = language()
                        val (text, used) = withContext(Dispatchers.IO) { PhotoAsk.forPerson(said, false, lang) }
                        description = text
                        descriptionLang = used
                        phase = DESCRIBED
                        speech.trySend(SharedSpeech(text, used, result = true))
                    }
                    save()
                }
                answerAll()
            } finally {
                isAsking = false
                releaseIfIdle(finishing = true)
            }
        }
    }

    /** A question about the picture: answered now, or kept until the description is done. */
    fun ask(question: String) {
        if (question.isBlank()) return
        if (phase == FAILED) {
            speech.trySend(SharedSpeech(description, descriptionLang, result = false))
            return
        }
        qa.add(SharedQa(question))
        save()
        if (phase == LOOKING) {
            // Kept, and answered right after the description (it used to be dropped).
            speech.trySend(SharedSpeech(AppLang.str(R.string.h_share_queued), AppLang.code(), result = false))
        }
        // A running job reaches the new question on its own (its loop looks again after every
        // answer, on this same thread); otherwise start one.
        if (work?.isActive != true) {
            work = viewModelScope.launch {
                try { answerAll() } finally {
                    isAsking = false
                    releaseIfIdle(finishing = true)
                }
            }
        }
    }

    /** Answers waiting questions one at a time, oldest first. Runs inside the share's one job. */
    private suspend fun answerAll() {
        if (phase != DESCRIBED || qa.none { it.answer == null }) return
        val forModel = modelCopy()
        if (forModel == null) {
            // The cache was cleared under us and the picture is gone with it: say so instead
            // of leaving the questions on "Thinking…".
            val line = AppLang.str(R.string.h_share_open_failed)
            for (i in qa.indices) if (qa[i].answer == null) qa[i] = qa[i].copy(answer = line, lang = AppLang.code())
            save()
            speech.trySend(SharedSpeech(line, AppLang.code(), result = false))
            return
        }
        val level = levelKey?.let { ModelLevel.fromKey(it) }
        isAsking = true
        while (true) {
            val index = qa.indexOfFirst { it.answer == null }
            if (index < 0) break
            val question = qa[index].question
            val lang = language()
            val (text, used) = withContext(Dispatchers.IO) {
                val reply = PhotoAsk.ask(engine, forModel, question, lang, level, owner = this@SharedImageModel)
                if (reply.text.isBlank()) null
                else PhotoAsk.forPerson(reply.text, reply.hitTokenLimit, lang)
            } ?: (AppLang.str(R.string.f_wt_sorry_ask) to AppLang.code())
            currentCoroutineContext().ensureActive()
            if (index < qa.size && qa[index].question == question) {
                qa[index] = qa[index].copy(answer = text, lang = used)
                save()
            }
            speech.trySend(SharedSpeech(text, used, result = true))
        }
        isAsking = false
    }

    /** The copy the model reads; made again from the shared file if the cache lost it. */
    private suspend fun modelCopy(): File? {
        askPhotoPath?.let(::File)?.takeIf { it.isFile }?.let { return it }
        val source = sharedPath?.let(::File)?.takeIf { it.isFile } ?: return null
        val shot = File(source.parentFile, "shot-$shareId.jpg")
        if (!shot.isFile && withContext(Dispatchers.IO) { prepareShot(source, shot) } == null) return null
        val prepared = PhotoAsk.prepare(getApplication(), engine, shot)
        askPhotoPath = prepared.askPhoto.path
        if (levelKey == null) levelKey = prepared.level.key
        save()
        return prepared.askPhoto
    }

    /** The screen is in front ([on]) or the app was put away. */
    fun setVisible(on: Boolean) {
        visible = on
        releaseIfIdle()
    }

    /**
     * Away and nothing running: hand the ~730 MB model back (the next pass loads it again).
     * [finishing]: called from the end of the share's own job, which still counts as running.
     */
    private fun releaseIfIdle(finishing: Boolean = false) {
        if (!visible && (finishing || work?.isActive != true)) Thread({ engine.release() }, "narrator-release").start()
    }

    private fun fail(line: String) {
        phase = FAILED
        appLine(line)
        save()
    }

    private fun appLine(line: String, show: Boolean = true) {
        if (show) {
            description = line
            descriptionLang = AppLang.code()
        }
        speech.trySend(SharedSpeech(line, AppLang.code(), result = false))
    }

    private fun save() {
        state[KEY_ID] = shareId
        state[KEY_PHASE] = phase
        state[KEY_DESC] = description
        state[KEY_DESC_LANG] = descriptionLang
        state[KEY_ASK_PHOTO] = askPhotoPath
        state[KEY_SHARED] = sharedPath
        state[KEY_LEVEL] = levelKey
        state[KEY_QA] = ArrayList(qa.flatMap { listOf(it.question, it.answer ?: "", it.lang) })
    }

    override fun onCleared() {
        // Back: the pass running now is stopped (only the vision encoder's last stretch can't
        // be cut short), no further pass starts, and the model is handed back.
        work?.cancel()
        engine.stop(this)
        Thread({ engine.release() }, "narrator-release").start()
    }

    companion object {
        const val LOOKING = 0
        const val DESCRIBED = 1
        const val FAILED = 2
        private const val TAG = "SharedImage"
        private const val KEY_ID = "id"
        private const val KEY_PHASE = "phase"
        private const val KEY_DESC = "desc"
        private const val KEY_DESC_LANG = "descLang"
        private const val KEY_ASK_PHOTO = "askPhoto"
        private const val KEY_QA = "qa"
        private const val KEY_SHARED = "shared"
        private const val KEY_LEVEL = "level"
    }
}
