package com.mattmacosko.realtimeaicam.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.core.content.ContextCompat
import com.mattmacosko.realtimeaicam.AppLang
import com.mattmacosko.realtimeaicam.R
import com.mattmacosko.realtimeaicam.camera.SpeechAnnouncer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hold-to-ask: on-device speech recognition started on press and read on release, with the
 * microphone permission and "not available" lines. Shared by What's this? and Shared picture.
 */
internal class HoldToAsk(
    private val context: Context,
    private val speaker: SpeechAnnouncer,
    private val scope: CoroutineScope,
) {
    val listener = AskListener(context)
    var isListening by mutableStateOf(false)
        private set
    internal var askMic: () -> Unit = {}
    internal var problem: (String) -> Unit = {}
    internal var heard: (String) -> Unit = {}

    /** Begins listening while the button is held. */
    fun start() {
        if (isListening) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            askMic()
            return
        }
        if (!listener.available) {
            problem(AppLang.str(R.string.f_wt_no_voice_questions))
            return
        }
        speaker.stop()
        isListening = true
        listener.language = speaker.outputLanguage()
        listener.start()
    }

    /** Let go: transcribe on the phone, then hand the question over (or say it wasn't caught). */
    fun finish() {
        if (!isListening) return
        isListening = false
        scope.launch {
            val text = listener.stopAndTranscribe().trim()
            if (text.isEmpty()) problem(AppLang.str(R.string.f_wt_didnt_catch)) else heard(text)
        }
    }
}

/**
 * [onProblem] gets an app line to show and say (mic refused, no recognizer, nothing heard);
 * [onHeard] the transcribed question.
 */
@Composable
internal fun rememberHoldToAsk(
    context: Context,
    speaker: SpeechAnnouncer,
    onProblem: (String) -> Unit,
    onHeard: (String) -> Unit,
): HoldToAsk {
    val scope = rememberCoroutineScope()
    val hold = remember { HoldToAsk(context, speaker, scope) }
    val problem by rememberUpdatedState(onProblem)
    val heard by rememberUpdatedState(onHeard)
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) problem(AppLang.str(R.string.f_wt_mic_needed))
    }
    hold.askMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) }
    hold.problem = { problem(it) }
    hold.heard = { heard(it) }
    DisposableEffect(hold) { onDispose { hold.listener.destroy() } }
    return hold
}

/**
 * The two ways to ask about a photo: hold the blue button and speak, or type and press Ask.
 * [holdHint] is what TalkBack says the hold button does when idle.
 */
@Composable
internal fun AskControls(
    isListening: Boolean,
    isAsking: Boolean,
    holdHint: String,
    typedQuestion: String,
    onTypedChange: (String) -> Unit,
    onSubmitTyped: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
) {
    val askLabel = stringResource(R.string.f_wt_ask_photo)
    val askState = when {
        isListening -> stringResource(R.string.f_wt_listening)
        isAsking -> stringResource(R.string.f_wt_thinking)
        else -> holdHint
    }
    val typeDesc = stringResource(R.string.f_wt_type_q_desc)
    val askShort = stringResource(R.string.f_wt_ask)
    val holdStart by rememberUpdatedState(onHoldStart)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CapsuleShape)
            .background(
                (if (isListening) Color.Red else IosColors.Blue).copy(alpha = 0.8f),
                CapsuleShape,
            )
            .border(1.5.dp, Color.White.copy(alpha = 0.5f), CapsuleShape)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        holdStart()
                        tryAwaitRelease()
                        holdEnd()
                    }
                )
            }
            .padding(vertical = 16.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = askLabel
                stateDescription = askState
            },
    ) {
        Icon(
            when {
                isListening -> Icons.Default.GraphicEq
                isAsking -> Icons.Default.HourglassEmpty
                else -> Icons.Default.Mic
            },
            null, tint = Color.White, modifier = Modifier.size(22.dp),
        )
        Text(
            stringResource(
                when {
                    isListening -> R.string.f_wt_listening_let_go
                    isAsking -> R.string.f_wt_thinking_shown
                    else -> R.string.f_wt_hold_to_ask
                }
            ),
            color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
        )
    }
    // Typing a question instead of saying it: asked for by a Blind Android Users tester
    // (2026-09-25). Holding a button to talk is also awkward under TalkBack.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        androidx.compose.material3.OutlinedTextField(
            value = typedQuestion,
            onValueChange = onTypedChange,
            placeholder = { Text(stringResource(R.string.f_wt_type_q), color = Color.White.copy(alpha = 0.6f)) },
            singleLine = true,
            enabled = !isAsking && !isListening,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Send,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onSend = { onSubmitTyped() },
            ),
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 17.sp),
            modifier = Modifier
                .weight(1f)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .semantics { contentDescription = typeDesc },
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(CapsuleShape)
                .background(IosColors.Blue.copy(alpha = if (typedQuestion.isBlank()) 0.35f else 0.8f), CapsuleShape)
                .border(1.5.dp, Color.White.copy(alpha = 0.5f), CapsuleShape)
                .clickable(
                    enabled = typedQuestion.isNotBlank() && !isAsking,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.f_wt_ask_typed),
                ) { onSubmitTyped() }
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .clearAndSetSemantics { contentDescription = askShort },
        ) {
            Text(askShort, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
