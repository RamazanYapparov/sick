package app.state

import app.session.PlaybackView
import com.sick.event.*
import com.sick.model.Answer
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

internal fun GameState.finalReady(): Set<UUID> {
    val f = finalRound ?: return emptySet()
    return when (f.phase) {
        GamePhase.FinalBetting -> f.stakes.keys
        GamePhase.FinalAnswering -> f.answers.filterValues { it.locked }.keys
        else -> emptySet()
    }
}

private fun GameState.themeLabel(index: Int) = "${index + 1}. ${checkNotNull(currentRound).themes[index].name}"

internal fun GameState.finalPanel(host: Boolean, picture: PointPicture?): Panel? {
    val f = finalRound ?: return null
    val timer = if (f.seconds > 0) TimerView(f.seconds, isTimerPaused) else null
    return when (f.phase) {
        GamePhase.FinalThemeElimination -> Panel.FinalSetup(
            f.remover?.let { "${findPlayer(it)!!.name} removes a theme" } ?: "Host chooses who goes next",
            f.themes.map(::themeLabel), timer,
        )
        GamePhase.FinalBetting, GamePhase.RevealingFinalQuestion -> Panel.FinalSetup(
            if (f.phase == GamePhase.FinalBetting) "Place your stakes" else "Get ready",
            listOf(checkNotNull(currentRound).themes[f.themes.single()].name), timer,
        )
        GamePhase.FinalReview -> {
            val revealed = f.answers.getValue(f.reviewing).takeUnless { f.stage == ReviewStage.Name }
            Panel.FinalReview(
                player = findPlayer(f.reviewing)!!.name,
                answer = revealed?.takeIf { it.point == null }?.let {
                    it.optionId?.let(::optionText) ?: it.text.ifBlank { "No answer" }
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
        if (!isTimerPaused || event is PauseFinal || event is SkipFinal) actions.add(FinalAction(label, event))
    }
    val ready = "${finalReady().size} / ${f.roster.size} ready"
    val prompt = when (f.phase) {
        GamePhase.FinalThemeElimination -> {
            val player = f.remover
            if (player == null) {
                f.candidates.forEach { action(findPlayer(it)!!.name, PickRemover(step, it)) }
                "Tied scores. Choose who removes a theme."
            } else {
                f.themes.forEach { action(themeLabel(it), HostRemoveTheme(step, it)) }
                "Remove a theme for ${findPlayer(player)!!.name}"
            }
        }
        GamePhase.FinalBetting -> {
            action("Close betting", CloseBetting(step))
            "Stakes · $ready"
        }
        GamePhase.RevealingFinalQuestion -> "Get ready"
        GamePhase.FinalAnswering -> {
            action("Close answers", CloseAnswers(step))
            "Answers · $ready"
        }
        GamePhase.FinalReview -> {
            val player = "${findPlayer(f.reviewing)!!.name} · ${f.cursor + 1} / ${f.roster.size}"
            when (f.stage) {
                ReviewStage.Name -> if (isTimerPaused) "$player · Paused" else "$player · Answer in ${f.seconds}s"
                ReviewStage.Answer -> {
                    judgment = FinalJudgment(step)
                    player
                }
                ReviewStage.Outcome -> {
                    action(
                        if (f.cursor == f.reviewOrder.lastIndex) "Show correct answer" else "Next player",
                        AdvanceReview(step),
                    )
                    player
                }
            }
        }
        GamePhase.ShowingFinalAnswer -> {
            action("Continue", EndFinal(step))
            "Correct answer"
        }
    }
    if (isTimerPaused || f.seconds > 0 || playback.canSkipMedia) {
        action(if (isTimerPaused) "Resume" else "Pause", PauseFinal(step, !isTimerPaused))
    }
    if (f.phase != GamePhase.FinalReview && f.phase != GamePhase.ShowingFinalAnswer) {
        action("Skip round", SkipFinal(step))
    }
    return HostControls.Final(
        prompt, actions, judgment,
        skipMedia = playback.media.takeIf { playback.canSkipMedia && !isTimerPaused },
        replayStep = step.takeIf { playback.canReplayMedia },
    )
}
