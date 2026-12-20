@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.ui.components

import app.i18n.language

import app.ui.theme.Palette
import app.session.DesktopSessionController
import app.state.HostControls
import app.state.ProxyBid
import app.state.QuestionDisplayItem
import app.state.TimerView
import app.ui.media.loadBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sick.event.GameEvent
import com.sick.service.ScoreMultiplier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun PhaseControls(controls: HostControls, controller: DesktopSessionController) {
    SectionCard(language.text("Управление", "Controls")) {
        when (controls) {
            is HostControls.Final -> {
                var settling by rememberDecisionGuard()
                fun dispatch(event: GameEvent) {
                    settling = true
                    controller.finalAction(event)
                }
                Text(controls.prompt)
                controls.secretPrice?.let { price ->
                    key(price.step) {
                        var text by remember { mutableStateOf(price.minimum.toString()) }
                        val amount = text.toIntOrNull()
                        Text("${language.text("Выберите цену за игрока", "Choose price for")} ${price.player}")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !settling && price.enabled, onClick = { text = price.minimum.toString() }) {
                                Text("${language.text("Минимум", "Minimum")} ${price.minimum}")
                            }
                            OutlinedTextField(
                                value = text, onValueChange = { text = it.filter(Char::isDigit) },
                                modifier = Modifier.width(140.dp), singleLine = true,
                                enabled = !settling && price.enabled,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                isError = amount == null || !price.accepts(amount),
                            )
                            Button(enabled = !settling && price.enabled, onClick = { text = price.highestChoice.toString() }) {
                                Text("${language.text("Максимум", "Maximum")} ${price.highestChoice}")
                            }
                            if (price.priceStep > 0) Text("${language.text("Шаг", "Step")} ${price.priceStep}")
                            Button(enabled = !settling && price.enabled && amount != null && price.accepts(amount),
                                onClick = { dispatch(price.choose(checkNotNull(amount))) }) { Text(language.text("Подтвердить цену", "Confirm price")) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    controls.judgment?.let { judgment ->
                        VerdictButtons(
                            enabled = !settling,
                            onAccept = { dispatch(judgment.accept(it)) },
                            onReject = { dispatch(judgment.reject()) },
                        )
                    }
                    controls.actions.forEach { action ->
                        Button(enabled = !settling, onClick = { dispatch(action.event) }) { Text(action.label) }
                    }
                    controls.skipMedia?.let {
                        Button(enabled = !settling, onClick = { controller.skipFinalMedia(it) }) { Text(language.skipMedia) }
                    }
                    controls.replayStep?.let {
                        Button(enabled = !settling, onClick = { controller.replayFinalMedia(it) }) { Text(language.replayMedia) }
                    }
                }
            }
            is HostControls.Lobby -> {
                Text(language.text("Загрузите пакет, дождитесь подключения игроков и начните игру.",
                    "Load a pack, add players, then start the game."))
                Spacer(Modifier.height(8.dp))
                Button(onClick = controller::startGame, enabled = controls.canStart) {
                    Text(language.text("Начать игру", "Start Game"))
                }
            }
            is HostControls.ChoosingPlayer -> {
                Text(language.text("Выберите, кто из игроков с наименьшим счётом будет ходить.",
                    "Name the Chooser (players with the lowest score)."))
                Spacer(Modifier.height(8.dp))
                PlayerChipRow(choices = controls.candidates, onClick = controller::selectActivePlayer)
            }
            is HostControls.ChoosingQuestion -> {
                Text("${language.text("Выбирает вопрос", "Chooser")}: ${controls.chooserName ?: language.text("не назначен", "No chooser")}")
                Spacer(Modifier.height(8.dp))
                Button(onClick = controller::skipRound) {
                    Text(language.text("Пропустить раунд", "Skip Round"))
                }
            }
            HostControls.Revealing -> {
                Text(language.text("Объявление вопроса…", "Revealing question…"))
                Spacer(Modifier.height(8.dp))
                Button(onClick = controller::skipQuestion) {
                    Text(language.text("Пропустить", "Skip"))
                }
            }
            is HostControls.Auction -> {
                val timer = controls.timer
                Text(timerLabel(timer))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PauseButton(timer.paused, controller)
                    Button(onClick = controller::skipQuestion) { Text(language.skipQuestion) }
                }
                var settling by rememberDecisionGuard()
                val enabled = !timer.paused && !settling
                if (controls.tied.isNotEmpty()) {
                    Text(language.text("Счёт равный. Выберите, кто сделает следующую ставку.", "Tied scores. Choose the next bidder."))
                    PlayerChipRow(
                        choices = controls.tied,
                        enabled = enabled,
                        onClick = { settling = true; controller.chooseBidder(it, controls.turnId) },
                    )
                }
                controls.bidder?.let { bid ->
                    key(controls.turnId) {
                        BidControls(
                            bid, enabled,
                            onBid = { settling = true; controller.bid(bid.player.id, controls.turnId, it) },
                            onPass = { settling = true; controller.pass(bid.player.id, controls.turnId) },
                        )
                    }
                }
            }
            is HostControls.Question -> {
                Text("${language.text("Вопрос открыт.", "Question is live.")} ${timerLabel(controls.timer)}")
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PauseButton(controls.timer.paused, controller)
                    if (controls.canSkipMedia) {
                        Button(onClick = controller::skipMedia) {
                            Text(language.skipMedia)
                        }
                    }
                    if (controls.canReplayMedia) {
                        Button(onClick = controller::replayMedia) {
                            Text(language.replayMedia)
                        }
                    }
                    Button(onClick = controller::skipQuestion) {
                        Text(language.skipQuestion)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(language.text("Выберите отвечающего или дождитесь нажатия кнопки на телефоне.",
                    "Choose answering player manually or wait for a phone buzz."))
                Spacer(Modifier.height(8.dp))
                PlayerChipRow(
                    choices = controls.picks,
                    onClick = controller::chooseAnsweringPlayer,
                    enabled = controls.canPick,
                )
            }
            is HostControls.Answering -> {
                val prompt = if (controls.canJudge) "${language.text("Отвечает", "Answering player")}: ${controls.playerName}"
                    else "${controls.playerName} ${language.text("выбирает ответ на телефоне", "is choosing an answer on their phone")}"
                Text(if (controls.timer == null) "${controls.playerName} · ${language.text("Точка отправлена", "Point submitted")}"
                    else "$prompt. ${timerLabel(controls.timer)}")
                Spacer(Modifier.height(8.dp))
                val auction = controls.auction
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (auction?.paused ?: controls.timer?.paused)?.let { PauseButton(it, controller) }
                    if (auction != null) {
                        if (auction.canSkipMedia) Button(onClick = controller::skipMedia) { Text(language.skipMedia) }
                        if (auction.canReplayMedia) Button(onClick = controller::replayMedia) { Text(language.replayMedia) }
                        Button(onClick = controller::skipQuestion) { Text(language.skipQuestion) }
                    }
                    if (controls.canJudge) {
                        VerdictButtons(
                            onAccept = controller::markAnswerCorrect, onReject = controller::markAnswerWrong,
                            enabled = auction?.paused != true,
                        )
                    }
                    if (auction == null) Button(onClick = controller::skipAnswer) { Text(language.text("Пропустить ответ", "Skip Answer")) }
                }
            }
            HostControls.ShowingRejectedOption -> Text(language.text("Неверно. Скоро можно будет снова нажать кнопку.",
                "Wrong answer. Buzz Window reopens shortly."))
            is HostControls.ShowingAnswer -> {
                Text(language.text("Ответ показан.", "Answer revealed."))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    controls.auctionPaused?.let { PauseButton(it, controller) }
                    Button(onClick = controller::showAnswer, enabled = controls.auctionPaused != true) {
                        Text(language.proceed)
                    }
                }
            }
            is HostControls.RoundEnd -> {
                Text(language.text("Раунд завершён.", "Round complete."))
                Spacer(Modifier.height(8.dp))
                Button(onClick = controller::nextRound) {
                    Text(if (controls.lastRound) language.text("Завершить игру", "Finish Game") else language.text("Следующий раунд", "Next Round"))
                }
            }
            HostControls.GameOver -> {
                Text(language.text("Игра окончена.", "Game over."))
                Spacer(Modifier.height(8.dp))
                Button(onClick = controller::resetGame) {
                    Text(language.text("Новая игра", "New Game"))
                }
            }
        }
    }
}

/** A second physical click can land on the next turn's controls after recomposition. */
@Composable
private fun rememberDecisionGuard(): androidx.compose.runtime.MutableState<Boolean> {
    val settling = remember { mutableStateOf(false) }
    LaunchedEffect(settling.value) {
        if (settling.value) {
            delay(350)
            settling.value = false
        }
    }
    return settling
}

private fun timerLabel(timer: TimerView): String {
    val label = "${language.text("Таймер", "Timer")}: ${language.seconds(timer.seconds)}"
    return when {
        timer.paused -> "$label (${language.text("пауза", "paused")})"
        timer.mediaHold -> "$label (${language.mediaHold})"
        else -> label
    }
}

@Composable
private fun BidControls(bid: ProxyBid, enabled: Boolean, onBid: (Int) -> Unit, onPass: () -> Unit) {
    var text by remember { mutableStateOf(bid.minimum.toString()) }
    val amount = text.toIntOrNull()
    val lower = amount?.let(bid::lower)
    val higher = amount?.let(bid::higher)
    val limits = if (bid.allInOnly) "${language.text("Только ва-банк", "All in only")} · ${bid.maximum}"
        else "${bid.minimum}–${bid.maximum} · ${language.text("шаг", "step")} ${bid.step}"
    Text("${language.text("Ставка за игрока", "Bid for")} ${bid.player.name} · $limits")
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = enabled && lower != null, onClick = { text = lower.toString() }) { Text("−") }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter(Char::isDigit) },
            modifier = Modifier.width(140.dp),
            enabled = enabled && !bid.allInOnly,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = amount == null || !bid.accepts(amount),
        )
        Button(enabled = enabled && higher != null, onClick = { text = higher.toString() }) { Text("+") }
        Button(enabled = enabled, onClick = { text = bid.maximum.toString() }) { Text(language.allIn) }
        Button(enabled = enabled && amount != null && bid.accepts(amount), onClick = { onBid(checkNotNull(amount)) }) {
            Text(language.text("Сделать ставку", "Bid"))
        }
        if (bid.canPass) Button(enabled = enabled, onClick = onPass) { Text(language.pass) }
    }
}

@Composable
private fun PauseButton(paused: Boolean, controller: DesktopSessionController) {
    if (paused) {
        Button(onClick = controller::resumeTimer) {
            Text(language.resume)
        }
    } else {
        Button(onClick = controller::pauseTimer) {
            Text(language.pause)
        }
    }
}

/** Joined `[x0.5 | Correct | x2]` buttons; the scaled variants are tinted lighter than Correct. */
@Composable
private fun VerdictButtons(
    onAccept: (ScoreMultiplier) -> Unit,
    onReject: () -> Unit,
    enabled: Boolean = true,
) {
    val corner = 4.dp
    @Composable
    fun segment(multiplier: ScoreMultiplier, label: String, shape: Shape, alpha: Float) {
        Button(
            onClick = { onAccept(multiplier) },
            enabled = enabled,
            shape = shape,
            elevation = null,
            colors = ButtonDefaults.buttonColors(
                backgroundColor = Palette.Success.copy(alpha = alpha),
                contentColor = Color.White,
            ),
        ) {
            Text(label)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        segment(ScoreMultiplier.HALF, language.text("x0,5", "x0.5"), RoundedCornerShape(topStart = corner, bottomStart = corner), alpha = 0.6f)
        segment(ScoreMultiplier.FULL, language.correct, RectangleShape, alpha = 1f)
        segment(ScoreMultiplier.DOUBLE, "x2", RoundedCornerShape(topEnd = corner, bottomEnd = corner), alpha = 0.6f)
    }
    Button(
        onClick = onReject,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(backgroundColor = Palette.Error, contentColor = Color.White),
    ) {
        Text(language.wrong)
    }
}

@Composable
internal fun HostAnswerCard(summary: List<String>?, images: List<QuestionDisplayItem.Image>) {
    SectionCard(language.text("Ответ для ведущего", "Host Answer")) {
        if (summary == null) {
            Text(language.text("Нет активного вопроса.", "No active question."))
        } else {
            summary.forEach { line ->
                Text(line)
            }
            if (images.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    images.forEach { image ->
                        AnswerImage(image, Modifier.weight(1f).height(220.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AnswerImage(image: QuestionDisplayItem.Image, modifier: Modifier) {
    val result by produceState<Result<ImageBitmap>?>(null, image) {
        value = withContext(Dispatchers.IO) { image.loadBitmap() }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val bitmap = result?.getOrNull()
        when {
            bitmap != null -> Image(bitmap, language.correctAnswer, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            result == null -> Text(language.loadingImage)
            else -> Text(language.text("Изображение недоступно", "Image unavailable"), color = Palette.Error)
        }
    }
}
