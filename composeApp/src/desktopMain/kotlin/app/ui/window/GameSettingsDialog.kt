package app.ui.window

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Card
import androidx.compose.material.Checkbox
import androidx.compose.material.Divider
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.OutlinedButton
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Tab
import androidx.compose.material.TabRow
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.ui.theme.Palette
import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting
import com.sick.model.GameTimerSetting.*

/** Keep incomplete timer input across tabs without putting it in the game's settings. */
internal class GameSettingsDraft(initial: GameSettings) {
    private val edits = mutableStateMapOf<GameTimerSetting, String>()
    var rules by mutableStateOf(initial)
        private set

    fun seconds(timer: GameTimerSetting) = edits[timer] ?: rules[timer].toString()

    fun edit(timer: GameTimerSetting, text: String) {
        if (text.all(Char::isDigit)) edits[timer] = text
    }

    val invalidTimer: GameTimerSetting?
        get() = edits.entries.firstOrNull { (timer, text) ->
            val seconds = text.toIntOrNull()
            seconds == null || seconds !in timer.range
        }?.key

    fun playAllThemes(enabled: Boolean) { rules = rules.copy(playAllThemes = enabled) }
    fun everyonePlays(enabled: Boolean) {
        rules = rules.copy(everyonePlays = enabled, everyoneChooses = enabled && rules.everyoneChooses)
    }
    fun everyoneChooses(enabled: Boolean) { rules = rules.copy(everyoneChooses = enabled) }

    fun defaults() {
        edits.clear()
        rules = GameSettings()
    }

    fun settings(): GameSettings = if (edits.isEmpty()) rules else rules.copy(timers = buildMap {
        putAll(rules.timers)
        for ((timer, text) in edits) {
            val value = text.toInt()
            if (value == timer.defaultSeconds) remove(timer) else put(timer, value)
        }
    })
}

@Composable
internal fun GameSettingsDialog(
    settings: GameSettings,
    editable: Boolean,
    onDismiss: () -> Unit,
    onApply: (GameSettings) -> Unit,
) {
    val draft = remember(settings, editable) { GameSettingsDraft(settings) }
    var tab by remember { mutableStateOf(0) }
    var advanced by remember { mutableStateOf(false) }
    val timerScroll = rememberScrollState()
    val finalScroll = rememberScrollState()
    val scroll = if (tab == 0) timerScroll else finalScroll
    val invalid = draft.invalidTimer
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(
            modifier = Modifier.size(width = 560.dp, height = 560.dp),
            backgroundColor = Palette.ThemeSurface,
            shape = RoundedCornerShape(20.dp),
            elevation = 12.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text("Game Settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (!editable) Text("View only. Create a new game to change settings.", color = Palette.InfoText)
                }
                TabRow(selectedTabIndex = tab, backgroundColor = Palette.AccentBlue, contentColor = Color.White) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Timers") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Final") })
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (tab == 0) {
                            Text("Times are in whole seconds.", color = Palette.InfoText)
                            for ((title, timers) in timerGroups) {
                                Text(title, fontWeight = FontWeight.Bold, color = Palette.AccentGold)
                                for (timer in timers) TimerRow(timer, draft, editable)
                            }
                            TextButton(onClick = { advanced = !advanced }) {
                                Text("Advanced", color = Palette.AccentGold)
                                Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null, tint = Palette.AccentGold)
                            }
                            if (advanced) {
                                Text("Set a delay to 0 for an immediate transition.", color = Palette.InfoText)
                                for (timer in delays) TimerRow(timer, draft, editable)
                            }
                        } else {
                            FinalSettings(draft, editable)
                        }
                    }
                    VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
                Divider(color = Palette.DividerColor)
                if (invalid != null) {
                    val section = if (invalid in delays) "Timers · Advanced" else "Timers"
                    Text("$section: ${invalid.label} must be ${invalid.range.first}–${invalid.range.last} seconds.",
                        modifier = Modifier.padding(start = 20.dp, top = 8.dp), color = Palette.TimerColor)
                }
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editable) {
                        OutlinedButton(onClick = draft::defaults) { Text("Defaults", color = Palette.ThemeOnSurface) }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = onDismiss) { Text("Cancel", color = Palette.ThemeOnSurface) }
                        Button(enabled = invalid == null, onClick = { onApply(draft.settings()) }) { Text("Apply") }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Button(onClick = onDismiss) { Text("Close") }
                    }
                }
            }
        }
    }
}

private val timerGroups = listOf(
    "Basic" to listOf(QUESTION, ANSWER),
    "Special questions" to listOf(AUCTION_BID, SECRET_RECIPIENT, SECRET_PRICE, SOLO_ANSWER),
    "Group questions" to listOf(GROUP_STAKE, GROUP_ANSWER),
    "Final" to listOf(FINAL_THEME, FINAL_STAKE, FINAL_ANSWER),
)
private val delays = listOf(ANNOUNCEMENT, QUESTION_OFFSET, AUCTION_WINNER, WRONG_OPTION, SHOW_ANSWER, INTRODUCTION)

private val GameTimerSetting.label: String
    get() = when (this) {
        QUESTION -> "Time to buzz"
        ANSWER -> "Answer after buzzing"
        AUCTION_BID -> "Auction bid"
        SECRET_RECIPIENT -> "Choose a secret recipient"
        SECRET_PRICE -> "Choose a secret price"
        SOLO_ANSWER -> "Individual answer"
        GROUP_STAKE -> "Group stakes"
        GROUP_ANSWER -> "Group answers"
        FINAL_THEME -> "Choose or eliminate a theme"
        FINAL_STAKE -> "Final stakes"
        FINAL_ANSWER -> "Final answers"
        ANNOUNCEMENT -> "Question announcement"
        QUESTION_OFFSET -> "Delay before the question timer starts"
        AUCTION_WINNER -> "Auction winner announcement"
        WRONG_OPTION -> "Show the wrong option"
        SHOW_ANSWER -> "Show the correct answer"
        INTRODUCTION -> "Introduce the player before review"
    }

@Composable
private fun TimerRow(timer: GameTimerSetting, draft: GameSettingsDraft, editable: Boolean) {
    val text = draft.seconds(timer)
    val seconds = text.toIntOrNull()
    val range = timer.range
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(timer.label, Modifier.weight(1f))
        if (editable) {
            IconButton(enabled = seconds != null && seconds > range.first,
                onClick = { draft.edit(timer, (text.toInt() - 1).coerceAtMost(range.last).toString()) }) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease ${timer.label}")
            }
            OutlinedTextField(
                value = text,
                onValueChange = { draft.edit(timer, it) },
                modifier = Modifier.width(86.dp).semantics { contentDescription = "${timer.label} in seconds" },
                textStyle = TextStyle(textAlign = TextAlign.Center),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = seconds == null || seconds !in range,
                colors = TextFieldDefaults.outlinedTextFieldColors(
                    focusedBorderColor = Palette.AccentGold, cursorColor = Palette.AccentGold,
                    unfocusedBorderColor = Palette.SecondaryText, errorBorderColor = Palette.TimerColor,
                ),
            )
            IconButton(enabled = seconds != null && seconds < range.last,
                onClick = { draft.edit(timer, (text.toInt() + 1).toString()) }) {
                Icon(Icons.Default.Add, contentDescription = "Increase ${timer.label}")
            }
        } else {
            Text("$text s", color = Palette.InfoText)
        }
    }
}

@Composable
private fun FinalSettings(draft: GameSettingsDraft, editable: Boolean) {
    val rules = draft.rules
    FinalOption(
        "Play all final themes",
        "Choose each next theme directly. When off, eliminate themes until one remains and play only that one.",
        rules.playAllThemes, editable, draft::playAllThemes,
    )
    FinalOption(
        "Let everyone play in the final",
        "When off, only players with a positive score can play each question. The final ends if nobody qualifies.",
        rules.everyonePlays, editable, draft::everyonePlays,
    )
    val action = if (rules.playAllThemes) "choose" else "eliminate"
    FinalOption(
        "Let everyone $action themes",
        if (rules.everyonePlays) "When off, only players with a positive score take turns. If nobody has one, everyone takes turns."
        else "Only players with a positive score take turns. To include everyone, let everyone play in the final.",
        rules.everyoneChooses, editable && rules.everyonePlays, draft::everyoneChooses,
    )
}

@Composable
private fun FinalOption(title: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = if (enabled) Palette.ThemeOnSurface else Palette.SubtleText)
            Text(detail, fontSize = 14.sp, color = Palette.InfoText)
        }
    }
}
