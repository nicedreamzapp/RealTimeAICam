package com.mattmacosko.realtimeaicam.ui

import android.content.Context
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.mattmacosko.realtimeaicam.R
import com.mattmacosko.realtimeaicam.camera.SpeechAnnouncer
import java.io.File

/** A picture another app sent in through its Share menu, copied into the app's cache. */
data class SharedPhoto(val file: File, val id: Long)

/**
 * A picture shared in from Photos, WhatsApp, Chrome and the rest (ShareActivity): shown,
 * described out loud with the level Settings > Models picks (the same steps as What's this?,
 * through PhotoAsk), then typed or held-to-ask questions about that same picture, listed as
 * question and answer. Questions asked while it is still looking wait their turn. The work lives
 * in [model] so a recreation never starts the model over. Nothing leaves the phone, and nothing
 * is said while the app is in the background: a line that lands then is said on return.
 */
@Composable
fun SharedImageScreen(
    shared: SharedPhoto,
    model: SharedImageModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val speaker = remember { SpeechAnnouncer(context) }
    val listState = rememberLazyListState()
    var typedQuestion by rememberSaveable { mutableStateOf("") }
    // Put away (another app in front): lines are kept, and said on return.
    var stopped by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SharedSpeech?>(null) }

    fun say(line: SharedSpeech) {
        if (line.result) speaker.speakIn(line.text, line.lang, result = true)
        else speaker.speakIn(line.text, line.lang)
    }

    DisposableEffect(lifecycleOwner) {
        // Only one AI in memory at a time, as on What's this?.
        com.mattmacosko.realtimeaicam.camera.OcrPipeline.releaseSharedEngine()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    stopped = true
                    speaker.stop()
                    model.setVisible(false)
                }
                Lifecycle.Event.ON_START -> {
                    stopped = false
                    model.setVisible(true)
                    pending?.let { pending = null; say(it) }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            speaker.stop()
            speaker.shutdown()
        }
    }

    DisposableEffect(model, speaker) {
        // Read on the main thread when an answer is about to be translated.
        model.languageSource = { speaker.outputLanguage() }
        onDispose { model.languageSource = null }
    }
    LaunchedEffect(shared.id) { model.open(shared) }
    // The model's lines: said now, or the newest one kept for when the app is back in front.
    LaunchedEffect(model) {
        for (line in model.speech) {
            if (stopped) pending = line else say(line)
        }
    }
    // Keep the newest question (or answer) in view; item 0 is the picture and description.
    LaunchedEffect(model.qa.size, model.isAsking) {
        if (model.qa.isNotEmpty()) listState.animateScrollToItem(model.qa.size)
    }

    fun askAbout(question: String) {
        speaker.stop()
        model.ask(question)
    }

    val hold = rememberHoldToAsk(
        context, speaker,
        onProblem = { line -> speaker.speak(line) },
        onHeard = { askAbout(it) },
    )
    val description = model.description
    val descriptionLang = model.descriptionLang
    val isAsking = model.isAsking
    val qa = model.qa
    val photo = model.photo
    val looking = model.phase == SharedImageModel.LOOKING
    var offerShown by rememberSaveable { mutableStateOf(false) }
    if (model.noModel && !offerShown) NoModelOffer(onDone = { offerShown = true })

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // No imePadding: the window already makes room for the keyboard (with it, the
            // question field floated half a screen above the keyboard on the Cricket).
            .liveSafePadding(horizontal = true, top = true, bottom = true),
    ) {
        // Top bar: Back + mode chip, as on the camera screens.
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, start = 20.dp, end = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            BackPill(onBack)
            val modeDesc = stringResource(R.string.h_share_mode_desc)
            Text(
                stringResource(R.string.h_share_mode),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(IosColors.Material.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .semantics { contentDescription = modeDesc },
            )
        }
        SpeechProblemBanner(speaker, Modifier.padding(top = 10.dp, start = 20.dp, end = 20.dp))

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                    photo?.let { bmp ->
                        // A short label: the description card right below is read on its own.
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.h_share_photo),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .testTag("sharedImagePhoto"),
                        )
                    }
                    // The description card: tap to hear it again.
                    val label = stringResource(R.string.h_share_description_label, description)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(IosColors.Material.copy(alpha = 0.90f), RoundedCornerShape(16.dp))
                            .clickable(
                                enabled = !looking && description.isNotBlank(),
                                onClickLabel = stringResource(R.string.f_wt_hear_again),
                            ) {
                                speaker.stop()
                                speaker.speakIn(description, descriptionLang)
                            }
                            .padding(16.dp)
                            .clearAndSetSemantics { contentDescription = label }
                            .testTag("sharedImageDescription"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(8.dp).background(IosColors.Blue, CircleShape))
                            Text(
                                stringResource(R.string.h_share_description),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.9f),
                            )
                            Spacer(Modifier.weight(1f))
                            // A still hourglass while the model thinks (a spinner costs a budget
                            // phone about a core, see What's this?).
                            if (looking) Icon(
                                Icons.Default.HourglassEmpty, null,
                                tint = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Text(description, fontSize = 16.sp, color = Color.White)
                    }
                }
            }
            itemsIndexed(qa) { _, item ->
                val thinking = stringResource(R.string.f_wt_thinking_shown)
                val questionLabel = stringResource(R.string.h_share_question_label, item.question)
                val answerLabel = if (item.answer == null) thinking
                else stringResource(R.string.h_share_answer_label, item.answer)
                // One card on screen, two stops for TalkBack: the question, then its answer
                // (Kareen, 11/09: one merged item made every answer re-read its question).
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(IosColors.Material.copy(alpha = 0.90f), RoundedCornerShape(16.dp)),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                            .clearAndSetSemantics { contentDescription = questionLabel },
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.h_share_you_asked),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = IosColors.Cyan,
                        )
                        Text(item.question, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                    Text(
                        item.answer ?: thinking,
                        fontSize = 16.sp,
                        color = Color.White.copy(alpha = if (item.answer == null) 0.6f else 1f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                enabled = item.answer != null,
                                onClickLabel = stringResource(R.string.f_wt_hear_again),
                            ) {
                                speaker.stop()
                                item.answer?.let { speaker.speakIn(it, item.lang) }
                            }
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
                            .clearAndSetSemantics { contentDescription = answerLabel },
                    )
                }
            }
        }

        // Questions: hold to ask out loud, or type one (the same controls as What's this?).
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp),
        ) {
            AskControls(
                isListening = hold.isListening,
                isAsking = isAsking,
                holdHint = stringResource(R.string.h_share_hold_hint),
                typedQuestion = typedQuestion,
                onTypedChange = { typedQuestion = it },
                onSubmitTyped = {
                    val q = typedQuestion.trim()
                    if (q.isNotEmpty() && !isAsking) { typedQuestion = ""; askAbout(q) }
                },
                onHoldStart = { if (!isAsking) hold.start() },
                onHoldEnd = { hold.finish() },
            )
        }
    }
}

private const val TAG = "SharedImage"

/** How a shared picture's copy went. */
sealed interface ShareCopy {
    data class Ok(val file: File) : ShareCopy
    data object TooBig : ShareCopy
    data object Failed : ShareCopy
}

/** Biggest shared file taken in (a phone photo is a few MB; this stops a runaway stream). */
const val MAX_SHARED_BYTES = 50L * 1024 * 1024

/** The cache folder shared pictures are copied into. */
fun sharedDir(context: Context): File = File(context.cacheDir, "shared").apply { mkdirs() }

/**
 * Copies a shared picture's content URI into the app's cache (the sending app's permission to
 * read it ends with the share). Blocking: call off the main thread. Leaves other shares' files
 * alone; the caller removes the old ones once this one is the picture on screen.
 */
fun copySharedImage(context: Context, uri: android.net.Uri, id: Long): ShareCopy {
    val out = File(sharedDir(context), "shared-$id")
    return try {
        val result = context.contentResolver.openInputStream(uri)?.use { src ->
            out.outputStream().use { dst ->
                val buf = ByteArray(1 shl 16)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_SHARED_BYTES) return@use ShareCopy.TooBig
                    dst.write(buf, 0, n)
                }
                if (total > 0) ShareCopy.Ok(out) else ShareCopy.Failed
            }
        } ?: ShareCopy.Failed
        if (result !is ShareCopy.Ok) out.delete()
        result
    } catch (t: Throwable) {
        Log.e(TAG, "could not copy the shared picture", t)
        out.delete()
        ShareCopy.Failed
    }
}

/** Deletes every file of the share [id] (its copy and the shots made from it). */
fun deleteShareFiles(context: Context, id: Long) {
    sharedDir(context).listFiles()?.filter {
        it.name == "shared-$id" || it.name.startsWith("shot-$id.") || it.name.startsWith("shot-$id-")
    }?.forEach { it.delete() }
}

/** Deletes shared pictures (and their shots) older than a day. */
fun deleteStaleShareFiles(context: Context) {
    val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
    sharedDir(context).listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
}
