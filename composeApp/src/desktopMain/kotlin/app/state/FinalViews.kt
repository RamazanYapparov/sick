package app.state

import app.i18n.language
import app.session.PlaybackView
import com.sick.event.*
import com.sick.model.Answer
import com.sick.model.FinalRoundState
import com.sick.model.GameState
import com.sick.model.ReviewStage
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID

data class FinalAction(val label: String, val event: GameEvent)

data class FinalJudgment(val step: UUID, val direct: Boolean = false) {
    fun accept(multiplier: ScoreMultiplier): GameEvent =
        if (direct) DirectVerdict(step, correct = true, multiplier = multiplier)
        else JudgeFinalAnswer(step, correct = true, multiplier = multiplier)
    fun reject(): GameEvent =
        if (direct) DirectVerdict(step, correct = false) else JudgeFinalAnswer(step, correct = false)
}

internal fun FinalRoundState.isReady(player: UUID): Boolean = when (phase) {
    GamePhase.FinalBetting -> player in stakes
    GamePhase.FinalAnswering -> answers[player]?.locked == true
    else -> false
}

private val GameState.themeTurn get() = if (settings.playAllThemes) language.text("выбирает тему", "selects a theme")
    else language.text("исключает тему", "removes a theme")

private fun GameState.themeLabel(index: Int) = "${index + 1}. ${checkNotNull(currentRound).themes[index].name}"

internal fun GameState.finalPanel(host: Boolean, picture: PointPicture?): Panel? {
    val f = finalRound ?: return null
    val timer = if (f.seconds > 0) TimerView(f.seconds, isTimerPaused) else null
    return when (f.phase) {
        GamePhase.FinalThemeElimination -> Panel.FinalSetup(
            "${f.remover?.let { findPlayer(it)!!.name } ?: language.text("Ведущий решает, кто", "Host chooses who")} $themeTurn",
            f.themes.map(::themeLabel), timer,
        )
        GamePhase.FinalBetting, GamePhase.RevealingFinalQuestion -> Panel.FinalSetup(
            if (f.phase == GamePhase.FinalBetting) language.placeStakes else language.getReady,
            listOf(checkNotNull(currentRound).themes[f.themes.single()].name), timer,
        )
        GamePhase.FinalReview -> {
            val revealed = f.answers.getValue(f.reviewing).takeUnless { f.stage == ReviewStage.Name }
            Panel.FinalReview(
                player = findPlayer(f.reviewing)!!.name,
                answer = revealed?.takeIf { it.point == null }?.let {
                    it.optionId?.let(::optionText) ?: it.text.ifBlank { language.noAnswer }
                },
                image = revealed?.point?.let { submitted ->
                    val target = checkNotNull(currentQuestion).answer as Answer.Point
                    ShownItem(target.image.toDisplayItem(), point = target.takeIf { host },
                        submittedPoint = submitted, picture = picture)
                },
                stake = if (f.stage == ReviewStage.Outcome) f.stakes.getValue(f.reviewing) else null,
                scoreChange = f.scoreChange.takeIf { f.stage == ReviewStage.Outcome },
            )
        }
        GamePhase.FinalAnswering, GamePhase.ShowingFinalAnswer -> null // Use the regular media panels.
    }
}

internal fun GameState.finalControls(playback: PlaybackView): HostControls.Final {
    val f = checkNotNull(finalRound)
    val step = f.step
    val actions = mutableListOf<FinalAction>()
    var judgment: FinalJudgment? = null
    fun action(label: String, event: FinalHostEvent) {
        if (!isTimerPaused || event is PauseFinal || event is SkipFinal || event is SkipFinalQuestion) {
            actions.add(FinalAction(label, event))
        }
    }
    fun readiness() = language.readiness(f.roster.count { f.isReady(it) }, f.roster.size)
    val prompt = when (f.phase) {
        GamePhase.FinalThemeElimination -> {
            val player = f.remover
            if (player == null) {
                f.candidates.forEach { action(findPlayer(it)!!.name, PickRemover(step, it)) }
                "${language.text("Счёт равный. Решите, кто", "Tied scores. Choose who")} $themeTurn."
            } else {
                val selecting = settings.playAllThemes
                f.themes.forEach {
                    action(themeLabel(it), if (selecting) HostSelectFinalTheme(step, it) else HostRemoveTheme(step, it))
                }
                val prompt = if (selecting) language.text("Выберите тему за игрока", "Select a theme for")
                    else language.text("Исключите тему за игрока", "Remove a theme for")
                "$prompt ${findPlayer(player)!!.name}"
            }
        }
        GamePhase.FinalBetting -> {
            action(language.closeBetting, CloseBetting(step))
            "${language.text("Ставки", "Stakes")} · ${readiness()}"
        }
        GamePhase.RevealingFinalQuestion -> language.getReady
        GamePhase.FinalAnswering -> {
            action(language.closeAnswers, CloseAnswers(step))
            "${language.text("Ответы", "Answers")} · ${readiness()}"
        }
        GamePhase.FinalReview -> {
            val player = "${findPlayer(f.reviewing)!!.name} · ${f.cursor + 1} / ${f.roster.size}"
            when (f.stage) {
                ReviewStage.Name -> "$player · ${language.reviewTimer(isTimerPaused, f.seconds)}"
                ReviewStage.Answer -> {
                    judgment = FinalJudgment(step)
                    player
                }
                ReviewStage.Outcome -> {
                    action(
                        language.advanceReview(f.cursor == f.reviewOrder.lastIndex),
                        AdvanceReview(step),
                    )
                    player
                }
            }
        }
        GamePhase.ShowingFinalAnswer -> {
            action(language.proceed, EndFinal(step))
            language.correctAnswer
        }
    }
    if (isTimerPaused || f.seconds > 0 || playback.canSkipMedia) {
        action(if (isTimerPaused) language.resume else language.pause, PauseFinal(step, !isTimerPaused))
    }
    if (f.phase != GamePhase.FinalReview && f.phase != GamePhase.ShowingFinalAnswer) {
        if (settings.playAllThemes && f.phase != GamePhase.FinalThemeElimination) {
            action(language.skipQuestion, SkipFinalQuestion(step))
        }
        action(language.text("Пропустить финал", "Skip Final"), SkipFinal(step))
    }
    return HostControls.Final(
        prompt, actions, judgment,
        skipMedia = playback.media.takeIf { playback.canSkipMedia && !isTimerPaused },
        replayStep = step.takeIf { playback.canReplayMedia },
    )
}
