package com.mattmacosko.realtimeaicam.ui

import androidx.compose.ui.res.stringResource
import com.mattmacosko.realtimeaicam.AppLang
import com.mattmacosko.realtimeaicam.R
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mattmacosko.realtimeaicam.narrator.ModelDownloader
import com.mattmacosko.realtimeaicam.narrator.ModelLevel
import com.mattmacosko.realtimeaicam.narrator.ModelPicker
import com.mattmacosko.realtimeaicam.narrator.ModelPriority
import com.mattmacosko.realtimeaicam.narrator.PhotoKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Teal = Color(0xFF30B0C7)

/**
 * Settings > Models (1.24), built for TalkBack first.
 *
 * In Settings it is ONE row: "Models. Using Quick, the best fit for this phone.
 * Double-tap to change." Someone who never wants to touch it hears one line and
 * swipes on. Double-tap opens a full-screen list of big rows, one swipe stop
 * each, every row read as one sentence, every choice said out loud. Delete and
 * stop live in TalkBack's actions menu, never as extra stops; sighted people get
 * them as visible buttons (Stop on a downloading row, Delete under On this phone).
 * A model never downloads or deletes without a yes in a confirm dialog first. The rows are full
 * width and at least 64 dp tall, so explore-by-touch finds them too.
 */
@Composable
fun ModelsCard() {
    val context = LocalContext.current
    val states by ModelDownloader.states.collectAsState()
    var open by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") states; refresh
    val summary = modelsSummary(context)
    val changeLabel = stringResource(R.string.e_models_change)
    val changeHint = stringResource(R.string.e_models_change_hint)
    val modelsWord = stringResource(R.string.e_models)
    val cardLabel = stringResource(R.string.e_models_card_label, summary)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(IosColors.MaterialLight.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = changeLabel) { open = true }
            .clearAndSetSemantics {
                contentDescription = cardLabel
                role = Role.Button
                onClick(changeHint) { open = true; true }
            }
            .padding(16.dp),
    ) {
        Icon(Icons.Default.Memory, null, tint = Teal, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(modelsWord, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(summary, fontSize = 14.sp, color = IosColors.Gray)
        }
        Icon(Icons.Default.ChevronRight, null, tint = IosColors.Gray)
    }

    if (open) ModelsChooser(onDone = { open = false; refresh++ })
}

/** One line: what is in use and why. Said the same on screen and by TalkBack. */
private fun modelsSummary(context: Context): String {
    val current = ModelDownloader.states.value.entries.firstOrNull { it.value is ModelDownloader.State.Downloading }
    if (current != null) {
        val pct = ((current.value as ModelDownloader.State.Downloading).progress * 100).toInt()
        return AppLang.str(R.string.e_models_getting, current.key.title, pct)
    }
    if (ModelPicker.balancedSeconds(context) == null) {
        return AppLang.str(R.string.e_models_using_builtin)
    }
    val using = ModelPicker.level(context, PhotoKind.SCENE)
    if (ModelPicker.manualLevel(context) != null) return AppLang.str(R.string.e_models_using_picked, using.title)
    val page = ModelPicker.ideal(context, PhotoKind.PAGE)
    val scene = ModelPicker.ideal(context, PhotoKind.SCENE)
    listOf(page, scene).firstOrNull { !it.isInstalled(context) }?.let { missing ->
        // A level the person deleted or stopped is not promised as "downloads on Wi-Fi".
        return if (missing in ModelPicker.removed(context))
            AppLang.str(R.string.e_models_using_for_now_removed, using.title, missing.title)
        else AppLang.str(R.string.e_models_using_for_now, using.title, missing.title)
    }
    if (page == scene) return AppLang.str(R.string.e_models_using_best, page.title)
    return AppLang.str(R.string.e_models_using_split, page.title, scene.title)
}

/** Everything about one model in one sentence, after its name. */
private fun rowSentence(context: Context, level: ModelLevel): String {
    val parts = mutableListOf(level.blurb)
    val state = ModelDownloader.state(context, level)
    when {
        !level.fitsThisPhone(context) -> parts += AppLang.str(R.string.e_models_too_big)
        state is ModelDownloader.State.Downloading -> parts += AppLang.str(R.string.e_models_downloading, (state.progress * 100).toInt())
        state is ModelDownloader.State.Queued -> parts += AppLang.str(R.string.e_models_waiting)
        state is ModelDownloader.State.Verifying -> parts += AppLang.str(R.string.e_models_checking)
        // On the phone / not downloaded is the row's highlighted tag, not repeated here.
        else -> {}
    }
    if (state is ModelDownloader.State.Failed) parts += AppLang.str(R.string.e_models_last_failed)
    if (ModelPicker.pendingLevel(context) == level && !level.isInstalled(context)) parts += AppLang.str(R.string.e_models_used_after_download, level.title)
    if (level.fitsThisPhone(context)) {
        ModelPicker.estimate(context, level, PhotoKind.SCENE)?.let { parts += AppLang.str(R.string.e_models_answers_in, ModelPicker.spoken(it)) }
    }
    parts += AppLang.str(R.string.e_models_accuracy, level.score)
    return parts.joinToString(" ")
}

@Composable
private fun ModelsChooser(onDone: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val states by ModelDownloader.states.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") states; refresh
    // Nothing downloads and nothing is deleted without a yes first (Matt, 11/08).
    var askDownload by remember { mutableStateOf<ModelLevel?>(null) }
    var askDelete by remember { mutableStateOf<ModelLevel?>(null) }
    var askStop by remember { mutableStateOf<ModelLevel?>(null) }
    var askAutomatic by remember { mutableStateOf<List<ModelLevel>?>(null) }

    fun say(text: String) { A11yAnnounce.say(view, text) }
    val choice = ModelPicker.manualLevel(context)
    val priority = ModelPicker.priority(context)

    /** After a choice, Automatic may want levels that are not here: ask before fetching them (as iOS). */
    fun offerAutomatic() {
        val want = ModelDownloader.missingWanted(context).filter {
            val st = ModelDownloader.state(context, it)
            st !is ModelDownloader.State.Downloading && st !is ModelDownloader.State.Queued && st !is ModelDownloader.State.Verifying
        }
        if (want.isNotEmpty()) askAutomatic = want
    }

    fun stop(level: ModelLevel) {
        ModelDownloader.remove(context, level)
        say(AppLang.str(R.string.e_models_stopped_gone, level.title))
        refresh++
    }

    fun delete(level: ModelLevel) {
        val freed = ModelLevel.sizeText(level.bytesOnPhone(context))
        val wasChoice = ModelPicker.manualLevel(context) == level
        val wasScene = level == ModelPicker.level(context, PhotoKind.SCENE)
        val wasPage = level == ModelPicker.level(context, PhotoKind.PAGE)
        val wasInUse = wasScene || wasPage
        ModelDownloader.remove(context, level)
        // The one in use is gone: fall back to the best one still on the phone, and stay there.
        if (wasChoice) ModelPicker.setManualLevel(context, ModelPicker.bestInstalled(context, PhotoKind.SCENE))
        // Name the one that now does the job the deleted one did.
        val now = ModelPicker.level(context, if (wasScene || !wasPage) PhotoKind.SCENE else PhotoKind.PAGE)
        // No engine call here: every pass picks its own level (and select waits for a pass).
        val line = AppLang.str(R.string.e_models_deleted, level.title, freed)
        say(if (wasInUse) line + " " + AppLang.str(R.string.e_models_now_using, now.title) else line)
        refresh++
    }

    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // A dialog is its own window and resets LocalContext to the phone's language: put the
        // app's language back, or a Spanish app shows this sheet in English (Cricket, 11/05).
        val dialogContext = androidx.compose.ui.platform.LocalContext.current
        val appLang = com.mattmacosko.realtimeaicam.AppLang.code()
        val localized = remember(dialogContext, appLang) { com.mattmacosko.realtimeaicam.AppLang.localized(dialogContext) }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalContext provides localized,
        ) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(stringResource(R.string.e_models), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    modifier = Modifier.weight(1f).semantics { heading() })
                Text(
                    stringResource(R.string.e_done), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = IosColors.Blue,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onDone)
                        .padding(12.dp),
                )
            }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            ) {
                // One line on what is here, then ONE list of every model with its status in words.
                item {
                    Text(
                        onPhoneSummary(context), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                item {
                    Text(
                        stringResource(R.string.e_models_intro),
                        fontSize = 16.sp, color = Color.White, modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                item { SectionTitle(stringResource(R.string.e_models_which)) }
                item {
                    val auto = choice == null
                    ModelRow(
                        title = stringResource(R.string.e_models_automatic),
                        tags = if (auto) listOf(stringResource(R.string.e_models_tag_using) to Teal) else emptyList(),
                        detail = modelsSummary(context),
                        spoken = listOfNotNull(
                            stringResource(R.string.e_models_automatic),
                            if (auto) stringResource(R.string.e_models_spoken_using) else null,
                        ).joinToString(", ") + ". " + modelsSummary(context),
                        primary = if (auto) null else stringResource(R.string.e_models_use_this) to IosColors.Blue,
                        highlighted = auto,
                    ) {
                        ModelPicker.setManualLevel(context, null)
                        ModelPicker.setPending(context, null)
                        say(AppLang.str(R.string.e_models_automatic_selected, modelsSummary(context)))
                        offerAutomatic()
                        refresh++
                    }
                }
                val inUse = setOf(ModelPicker.level(context, PhotoKind.SCENE), ModelPicker.level(context, PhotoKind.PAGE))
                for (level in ModelLevel.entries) item(key = "level-${level.key}") {
                    val state = ModelDownloader.state(context, level)
                    val busy = state is ModelDownloader.State.Downloading || state is ModelDownloader.State.Queued ||
                        state is ModelDownloader.State.Verifying
                    val installed = level.isInstalled(context)
                    val fits = level.fitsThisPhone(context)
                    val using = installed && level in inUse
                    val size = ModelLevel.sizeText(if (installed) level.bytesOnPhone(context) else level.bytes)
                    val tags = buildList {
                        when {
                            installed && level.isBundled -> add(stringResource(R.string.e_models_tag_builtin) to Teal)
                            installed -> add(stringResource(R.string.e_models_tag_on_phone) to Teal)
                            busy -> {}
                            else -> add(stringResource(R.string.e_models_tag_not_downloaded, level.sizeText()) to IosColors.Gray)
                        }
                        if (using) add(stringResource(R.string.e_models_tag_using) to IosColors.Green)
                    }
                    val spoken = buildList {
                        add(level.title)
                        add(
                            when {
                                installed && level.isBundled -> AppLang.str(R.string.e_models_spoken_builtin)
                                installed -> AppLang.str(R.string.e_models_spoken_on_phone)
                                else -> AppLang.str(R.string.e_models_spoken_not_downloaded)
                            }
                        )
                        if (using) add(AppLang.str(R.string.e_models_spoken_using))
                        add(spokenSize(if (installed) level.bytesOnPhone(context) else level.bytes))
                    }.joinToString(", ") + ". " + rowSentence(context, level) + " " + level.technicalLine()
                    // The one thing a tap does, also the visible button: use it, get it, or stop it.
                    val primary: Pair<String, Color>? = when {
                        !fits -> null
                        busy -> stringResource(R.string.e_models_stop_button) to IosColors.Red
                        !installed -> stringResource(R.string.e_models_download_button) to Teal
                        using && choice == level -> null
                        choice == level -> null
                        else -> stringResource(R.string.e_models_use_this) to IosColors.Blue
                    }
                    val actions = buildList {
                        if (!level.isBundled && installed) add(
                            CustomAccessibilityAction(AppLang.str(R.string.e_models_delete_action, level.title, size)) {
                                askDelete = level; true
                            },
                        )
                        if (busy) add(
                            CustomAccessibilityAction(AppLang.str(R.string.e_models_stop_action, level.title)) {
                                askStop = level; true
                            },
                        )
                    }
                    ModelRow(
                        title = level.title,
                        tags = tags,
                        detail = rowSentence(context, level),
                        note = level.technicalLine(),
                        spoken = spoken,
                        dimmed = !fits,
                        progress = (state as? ModelDownloader.State.Downloading)?.progress,
                        primary = primary,
                        // A busy row's Stop asks first; a tap on the row itself only says where it is.
                        onPrimary = if (busy) ({ askStop = level }) else null,
                        secondary = if (!level.isBundled && installed && !busy)
                            stringResource(R.string.e_models_delete_word) to { askDelete = level } else null,
                        actions = actions,
                        highlighted = using,
                    ) {
                        when {
                            !fits -> say(AppLang.str(R.string.e_models_level_too_big, level.title))
                            busy -> say(rowSentence(context, level))
                            installed -> {
                                ModelPicker.setManualLevel(context, level)
                                ModelPicker.setPending(context, null)
                                say(AppLang.str(R.string.e_models_level_selected_ready, level.title))
                            }
                            else -> askDownload = level
                        }
                        refresh++
                    }
                }
                item { SectionTitle(stringResource(R.string.e_models_what_matters)) }
                for (p in ModelPriority.entries) item {
                    BigRow(p.title, p.explanation, selected = p == priority) {
                        ModelPicker.setPriority(context, p)
                        say(AppLang.str(R.string.e_models_selected, p.title))
                        offerAutomatic()
                        refresh++
                    }
                }
                // Clears the gesture bar.
                item { Spacer(Modifier.heightIn(min = 72.dp)) }
            }
        }
        askDownload?.let { level ->
            ConfirmDialog(
                title = AppLang.str(R.string.e_models_download_title, level.title),
                body = AppLang.str(R.string.e_models_download_body, level.sizeText()),
                confirm = AppLang.str(R.string.e_models_download_word),
                confirmColor = Teal,
                onConfirm = {
                    askDownload = null
                    // The downloader says the rest ("Getting Sharp, 2 GB…"), once.
                    ModelDownloader.requestByUser(context, level)
                    refresh++
                },
                onCancel = { askDownload = null },
            )
        }
        askAutomatic?.let { levels ->
            val names = if (levels.size == 1) levels[0].title
                else AppLang.str(R.string.e_models_and, levels[0].title, levels[1].title)
            ConfirmDialog(
                title = AppLang.str(R.string.e_models_download_title, names),
                body = AppLang.str(R.string.e_models_auto_download_body, ModelLevel.sizeText(levels.sumOf { it.bytes })),
                confirm = AppLang.str(R.string.e_models_download_word),
                confirmColor = Teal,
                onConfirm = {
                    askAutomatic = null
                    levels.forEach { ModelDownloader.startApproved(context, it) }
                    refresh++
                },
                // Not now (or closing the question) means no: Automatic leaves them alone from here on.
                onCancel = {
                    askAutomatic = null
                    levels.forEach { ModelPicker.markRemoved(context, it) }
                    refresh++
                },
                cancel = AppLang.str(R.string.e_models_not_now),
            )
        }
        askStop?.let { level ->
            ConfirmDialog(
                title = AppLang.str(R.string.e_models_stop_title, level.title),
                body = AppLang.str(R.string.e_models_stop_body),
                confirm = AppLang.str(R.string.e_models_stop_button),
                confirmColor = IosColors.Red,
                onConfirm = { askStop = null; stop(level) },
                onCancel = { askStop = null },
                cancel = AppLang.str(R.string.e_models_keep_downloading),
            )
        }
        askDelete?.let { level ->
            ConfirmDialog(
                title = AppLang.str(R.string.e_models_delete_title, level.title),
                body = AppLang.str(R.string.e_models_delete_body, ModelLevel.sizeText(level.bytesOnPhone(context))),
                confirm = AppLang.str(R.string.e_models_delete_word),
                confirmColor = IosColors.Red,
                onConfirm = { askDelete = null; delete(level) },
                onCancel = { askDelete = null },
            )
        }
        }
    }
}

/** A yes/no question in its own window; TalkBack reads the title as the window opens. */
@Composable
private fun ConfirmDialog(
    title: String,
    body: String,
    confirm: String,
    confirmColor: Color,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    cancel: String = AppLang.str(R.string.e_models_cancel_word),
) {
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.semantics { paneTitle = title },
        containerColor = IosColors.Material,
        title = { Text(title, color = Color.White, fontWeight = FontWeight.SemiBold) },
        text = { Text(body, color = Color.White, fontSize = 16.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(confirm, color = confirmColor, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(cancel, color = IosColors.Blue, fontSize = 17.sp)
            }
        },
    )
}

/** A real, thumb-sized button inside a row (the row itself carries it for TalkBack). */
@Composable
private fun RowButton(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.5.dp, color, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = IosColors.Gray,
        modifier = Modifier.padding(top = 12.dp).semantics { heading() })
}

/** Full width, at least 64 dp, ONE TalkBack stop that reads the whole sentence and "selected". */
@Composable
private fun BigRow(
    title: String,
    detail: String,
    selected: Boolean,
    dimmed: Boolean = false,
    note: String? = null,
    progress: Float? = null,
    actions: List<CustomAccessibilityAction> = emptyList(),
    visibleAction: Pair<String, () -> Boolean>? = null,
    onPick: () -> Unit,
) {
    val selectedWord = stringResource(R.string.e_selected)
    val notSelectedWord = stringResource(R.string.e_not_selected)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = if (selected) 0.16f else 0.08f))
            .clickable(role = Role.RadioButton, onClick = onPick)
            .clearAndSetSemantics {
                contentDescription = if (note != null) "$title. $detail $note" else "$title. $detail"
                stateDescription = if (selected) selectedWord else notSelectedWord
                this.selected = selected
                role = Role.RadioButton
                onClick { onPick(); true }
                if (actions.isNotEmpty()) customActions = actions
            }
            .padding(14.dp),
    ) {
        Icon(
            if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null,
            tint = if (selected) Teal else IosColors.Gray, modifier = Modifier.size(26.dp),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                color = if (dimmed) IosColors.Gray else Color.White)
            Text(detail, fontSize = 14.sp, color = IosColors.Gray)
            if (note != null) Text(note, fontSize = 12.sp, color = IosColors.Gray)
            if (progress != null) LinearProgressIndicator(progress = { progress }, color = Teal,
                modifier = Modifier.fillMaxWidth())
        }
        if (visibleAction != null) RowButton(visibleAction.first, IosColors.Red) { visibleAction.second() }
    }
}


/** "On this phone: Balanced (built in), Quick." / only the built-in one / none at all. */
private fun onPhoneSummary(context: Context): String {
    val here = ModelLevel.entries.filter { it.isInstalled(context) }
    return when {
        here.isEmpty() -> AppLang.str(R.string.e_models_summary_none)
        here.all { it.isBundled } -> AppLang.str(R.string.e_models_only_builtin)
        else -> AppLang.str(
            R.string.e_models_summary_on_phone,
            here.joinToString(", ") {
                if (it.isBundled) AppLang.str(R.string.e_models_builtin_name, it.title) else it.title
            },
        )
    }
}

/** A size as TalkBack should say it: "1.4 gigabytes", never "GB". */
private fun spokenSize(bytes: Long): String =
    if (bytes >= 1_000_000_000L) AppLang.str(R.string.e_models_gigabytes, String.format(AppLang.locale(), "%.1f", bytes / 1e9))
    else AppLang.str(R.string.e_models_megabytes, String.format(AppLang.locale(), "%.0f", bytes / 1e6))

/**
 * One model, one row, one TalkBack stop: its status as highlighted words ("On this phone",
 * "Built in", "Not downloaded · 1.12 GB", "Using now"), the plain sentence, and at most two
 * buttons ([primary] is also what a tap on the row does unless [onPrimary] gives it its own
 * action, as Stop does; [secondary] is Delete).
 */
@Composable
private fun ModelRow(
    title: String,
    tags: List<Pair<String, Color>>,
    detail: String,
    spoken: String,
    note: String? = null,
    dimmed: Boolean = false,
    progress: Float? = null,
    primary: Pair<String, Color>? = null,
    onPrimary: (() -> Unit)? = null,
    secondary: Pair<String, () -> Unit>? = null,
    actions: List<CustomAccessibilityAction> = emptyList(),
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = if (highlighted) 0.16f else 0.08f))
            .border(1.5.dp, if (highlighted) IosColors.Green else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = spoken
                role = Role.Button
                onClick(if (onPrimary == null) primary?.first else null) { onClick(); true }
                val all = actions + listOfNotNull(
                    secondary?.takeIf { s -> actions.none { it.label.startsWith(s.first) } }?.let { s ->
                        CustomAccessibilityAction(s.first) { s.second(); true }
                    },
                )
                if (all.isNotEmpty()) customActions = all
            }
            .padding(14.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                color = if (dimmed) IosColors.Gray else Color.White)
            if (tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((text, color) in tags) Tag(text, color)
            }
            Text(detail, fontSize = 14.sp, color = IosColors.Gray)
            if (note != null) Text(note, fontSize = 12.sp, color = IosColors.Gray)
            if (progress != null) LinearProgressIndicator(progress = { progress }, color = Teal,
                modifier = Modifier.fillMaxWidth())
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(start = 10.dp)) {
            if (primary != null) RowButton(primary.first, primary.second, onPrimary ?: onClick)
            if (secondary != null) RowButton(secondary.first, IosColors.Red, secondary.second)
        }
    }
}

/** A highlighted status word on a model row. */
@Composable
private fun Tag(text: String, color: Color) {
    Text(
        text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.Black,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * No model at all on the phone: say so plainly and offer the download once (ever). The
 * smallest level that fits is offered; Not now never asks again.
 */
@Composable
internal fun NoModelOffer(onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("model_picker", Context.MODE_PRIVATE) }
    if (prefs.getBoolean(NO_MODEL_OFFERED, false)) { androidx.compose.runtime.LaunchedEffect(Unit) { onDone() }; return }
    val level = ModelLevel.entries.lastOrNull { !it.isBundled && it.fitsThisPhone(context) } ?: run {
        androidx.compose.runtime.LaunchedEffect(Unit) { onDone() }; return
    }
    fun close() { prefs.edit().putBoolean(NO_MODEL_OFFERED, true).apply(); onDone() }
    ConfirmDialog(
        title = AppLang.str(R.string.e_models_none_title),
        body = AppLang.str(R.string.e_models_none_body, level.title, level.sizeText()),
        confirm = AppLang.str(R.string.e_models_download_word),
        confirmColor = Teal,
        onConfirm = { ModelDownloader.requestByUser(context, level); close() },
        onCancel = { close() },
        cancel = AppLang.str(R.string.e_models_not_now),
    )
}

private const val NO_MODEL_OFFERED = "no_model_offered"
