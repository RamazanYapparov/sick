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
import app.i18n.Language
import app.i18n.language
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
            modifier = Modifier.size(width = 620.dp, height = 560.dp),
            backgroundColor = Palette.ThemeSurface,
            shape = RoundedCornerShape(20.dp),
            elevation = 12.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(language.text("Настройки игры", "Game Settings"), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (!editable) Text(
                        language.text(
                            "Только просмотр. Чтобы изменить настройки, создайте новую игру.",
                            "View only. Create a new game to change settings.",
                        ),
                        color = Palette.InfoText,
                    )
                }
                TabRow(selectedTabIndex = tab, backgroundColor = Palette.AccentBlue, contentColor = Color.White) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(language.text("Таймеры", "Timers")) })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(language.text("Финал", "Final")) })
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (tab == 0) {
                            Text(language.text("Время указано в целых секундах.", "Times are in whole seconds."), color = Palette.InfoText)
                            for (group in TimerGroup.entries) {
                                Text(group.title, fontWeight = FontWeight.Bold, color = Palette.AccentGold)
                                for (timer in group.timers) TimerRow(timer, draft, editable)
                            }
                            TextButton(onClick = { advanced = !advanced }) {
                                Text(language.text("Дополнительно", "Advanced"), color = Palette.AccentGold)
                                Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null, tint = Palette.AccentGold)
                            }
                            if (advanced) {
                                Text(
                                    language.text("Укажите 0 для перехода без задержки.", "Set a delay to 0 for an immediate transition."),
                                    color = Palette.InfoText,
                                )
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
                    val section = if (invalid in delays) language.text("Таймеры · Дополнительно", "Timers · Advanced")
                        else language.text("Таймеры", "Timers")
                    val range = "${invalid.range.first}–${invalid.range.last}"
                    Text(
                        if (language == Language.Russian) "$section: «${invalid.label}» — укажите время в пределах $range с."
                        else "$section: ${invalid.label} must be $range seconds.",
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
                        color = Palette.TimerColor,
                    )
                }
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editable) {
                        OutlinedButton(onClick = draft::defaults) {
                            Text(language.text("По умолчанию", "Defaults"), color = Palette.ThemeOnSurface)
                        }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = onDismiss) {
                            Text(language.text("Отмена", "Cancel"), color = Palette.ThemeOnSurface)
                        }
                        Button(enabled = invalid == null, onClick = { onApply(draft.settings()) }) {
                            Text(language.text("Применить", "Apply"))
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Button(onClick = onDismiss) { Text(language.text("Закрыть", "Close")) }
                    }
                }
            }
        }
    }
}

private enum class TimerGroup(private val ru: String, private val en: String, vararg val timers: GameTimerSetting) {
    Basic("Основные", "Basic", QUESTION, ANSWER),
    Special("Особые вопросы", "Special questions", AUCTION_BID, SECRET_RECIPIENT, SECRET_PRICE, SOLO_ANSWER),
    Group("Вопросы для всех", "Group questions", GROUP_STAKE, GROUP_ANSWER),
    Final("Финал", "Final", FINAL_THEME, FINAL_STAKE, FINAL_ANSWER);

    val title get() = language.text(ru, en)
}

private val delays = listOf(ANNOUNCEMENT, QUESTION_OFFSET, AUCTION_WINNER, WRONG_OPTION, SHOW_ANSWER, INTRODUCTION)

private val GameTimerSetting.label: String
    get() = when (this) {
        QUESTION -> language.text("Время на нажатие кнопки", "Time to buzz")
        ANSWER -> language.text("Ответ после нажатия кнопки", "Answer after buzzing")
        AUCTION_BID -> language.text("Ставка на аукционе", "Auction bid")
        SECRET_RECIPIENT -> language.text("Выбор получателя «Кота в мешке»", "Choose a secret recipient")
        SECRET_PRICE -> language.text("Выбор стоимости «Кота в мешке»", "Choose a secret price")
        SOLO_ANSWER -> language.text("Индивидуальный ответ", "Individual answer")
        GROUP_STAKE -> language.text("Ставки всех игроков", "Group stakes")
        GROUP_ANSWER -> language.text("Ответы всех игроков", "Group answers")
        FINAL_THEME -> language.text("Выбор или удаление темы", "Choose or eliminate a theme")
        FINAL_STAKE -> language.text("Ставки в финале", "Final stakes")
        FINAL_ANSWER -> language.text("Ответы в финале", "Final answers")
        ANNOUNCEMENT -> language.text("Объявление вопроса", "Question announcement")
        QUESTION_OFFSET -> language.text("Задержка перед запуском таймера вопроса", "Delay before the question timer starts")
        AUCTION_WINNER -> language.text("Объявление победителя аукциона", "Auction winner announcement")
        WRONG_OPTION -> language.text("Показ неверного варианта", "Show the wrong option")
        SHOW_ANSWER -> language.text("Показ верного ответа", "Show the correct answer")
        INTRODUCTION -> language.text("Представление игрока перед проверкой ответа", "Introduce the player before review")
    }

@Composable
private fun TimerRow(timer: GameTimerSetting, draft: GameSettingsDraft, editable: Boolean) {
    val text = draft.seconds(timer)
    val seconds = text.toIntOrNull()
    val range = timer.range
    val label = timer.label
    val russian = language == Language.Russian
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        if (editable) {
            IconButton(enabled = seconds != null && seconds > range.first,
                onClick = { draft.edit(timer, (text.toInt() - 1).coerceAtMost(range.last).toString()) }) {
                Icon(Icons.Default.Remove, contentDescription = if (russian) "Уменьшить время: $label" else "Decrease $label")
            }
            OutlinedTextField(
                value = text,
                onValueChange = { draft.edit(timer, it) },
                modifier = Modifier.width(86.dp).semantics {
                    contentDescription = if (russian) "$label, в секундах" else "$label in seconds"
                },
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
                Icon(Icons.Default.Add, contentDescription = if (russian) "Увеличить время: $label" else "Increase $label")
            }
        } else {
            Text(if (russian) "$text с" else "$text s", color = Palette.InfoText)
        }
    }
}

@Composable
private fun FinalSettings(draft: GameSettingsDraft, editable: Boolean) {
    val rules = draft.rules
    FinalOption(
        language.text("Играть все темы финала", "Play all final themes"),
        language.text(
            "Игроки выбирают следующую тему. Если отключить, игроки по очереди убирают темы и играют только последнюю оставшуюся.",
            "Choose each next theme directly. When off, eliminate themes until one remains and play only that one.",
        ),
        rules.playAllThemes, editable, draft::playAllThemes,
    )
    FinalOption(
        language.text("Разрешить всем играть в финале", "Let everyone play in the final"),
        language.text(
            "Если отключить, в каждом вопросе участвуют только игроки с положительным счётом. Если таких нет, финал заканчивается.",
            "When off, only players with a positive score can play each question. The final ends if nobody qualifies.",
        ),
        rules.everyonePlays, editable, draft::everyonePlays,
    )
    FinalOption(
        if (rules.playAllThemes) language.text("Разрешить всем выбирать темы", "Let everyone choose themes")
        else language.text("Разрешить всем убирать темы", "Let everyone eliminate themes"),
        if (rules.everyonePlays) language.text(
            "Если отключить, ходят только игроки с положительным счётом. Если таких нет, ходят все по очереди.",
            "When off, only players with a positive score take turns. If nobody has one, everyone takes turns.",
        ) else language.text(
            "Ходят только игроки с положительным счётом. Чтобы право хода получили все, разрешите всем играть в финале.",
            "Only players with a positive score take turns. To include everyone, let everyone play in the final.",
        ),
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
