package com.sick.engine

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.ensure
import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID

/** Pure transitions evaluated under GameEngine's lock. Automatic steps publish only their end state. */
internal class FinalRound(private val chooseTheme: (List<Int>) -> Int) {
    fun enter(state: GameState): GameState {
        val final = FinalRoundState(
            roster = state.players.map { it.id },
            themes = checkNotNull(state.currentRound).themes.indices.toList(),
            order = ThemeEliminationOrder.freeze(state.players),
        )
        return state.nextTurn(final)
    }

    private fun GameState.nextTurn(final: FinalRoundState): GameState {
        if (final.themes.size > 1) {
            return move(final, GamePhase.FinalThemeElimination, if (final.remover == null) 0 else 30)
        }
        val limits = players.associate { it.id to it.score.coerceAtLeast(1) }
        val betting = final.copy(limits = limits, stakes = limits.filterValues { it == 1 })
        return if (betting.stakes.size == players.size) reveal(betting) else move(betting, GamePhase.FinalBetting, 30)
    }

    private fun GameState.move(final: FinalRoundState, phase: GamePhase.Final, seconds: Int = 0) =
        copy(finalRound = final.copy(phase = phase, step = UUID.randomUUID(), seconds = seconds))

    private fun GameState.reveal(final: FinalRoundState) = move(
        final.copy(stakes = final.roster.associateWith { final.stakes[it] ?: 1 }),
        GamePhase.RevealingFinalQuestion, 3,
    )

    private fun GameState.review(final: FinalRoundState) = introducePlayer(
        final.copy(
            answers = final.roster.associateWith { (final.answers[it] ?: FinalAnswer()).copy(locked = true) },
            reviewOrder = players.sortedBy { it.score }.map { it.id },
        ),
        cursor = 0,
    )

    private fun GameState.introducePlayer(final: FinalRoundState, cursor: Int) = move(
        final.copy(cursor = cursor, stage = ReviewStage.Name, scoreChange = null),
        GamePhase.FinalReview, seconds = 1,
    )

    private fun GameState.settle(
        final: FinalRoundState,
        correct: Boolean,
        multiplier: ScoreMultiplier = ScoreMultiplier.FULL,
    ): GameState {
        val stake = final.stakes.getValue(final.reviewing)
        val delta = if (correct) multiplier.applyTo(stake) else -stake
        val scored = players.map {
            if (it.id != final.reviewing) it
            else it.copy(score = it.score + delta, stats = it.stats.recordAnswer(correct))
        }
        return copy(players = scored).move(
            final.copy(stage = ReviewStage.Outcome, scoreChange = delta), GamePhase.FinalReview,
        )
    }

    private fun GameState.finish() = copy(
        currentQuestion = null, finalRound = null, isTimerPaused = false,
        playedQuestionIds = playedQuestionIds + checkNotNull(currentRound).themes.flatMap { it.questions }.map { it.id },
    )

    fun apply(state: GameState, event: FinalEvent): Either<GameError, GameState> = either {
        val f = checkNotNull(state.finalRound)
        val phase = f.phase
        fun invalid() = GameError.InvalidEvent(event, phase)
        ensure(f.step == event.step) { invalid() }
        ensure(!state.isTimerPaused || event is PauseFinal || event is SkipFinal) { invalid() }
        if (event is FinalPlayerEvent) ensure(event.playerId in f.roster) { invalid() }
        val canSkip = phase != GamePhase.FinalReview && phase != GamePhase.ShowingFinalAnswer
        fun remove(id: Int) = state.nextTurn(f.copy(themes = f.themes - id))

        when (event) {
            is SkipFinal -> {
                ensure(canSkip) { invalid() }
                state.finish()
            }
            is PauseFinal -> {
                ensure(event.paused != state.isTimerPaused && (f.seconds > 0 || phase == GamePhase.ShowingFinalAnswer)) { invalid() }
                state.copy(isTimerPaused = event.paused).move(f, phase, f.seconds)
            }
            is PickRemover -> {
                ensure(phase == GamePhase.FinalThemeElimination && f.remover == null && event.playerId in f.candidates) { invalid() }
                state.nextTurn(f.copy(order = f.order.pick(f.themes.size - 1, event.playerId)))
            }
            is HostRemoveTheme, is RemoveTheme -> {
                ensure(phase == GamePhase.FinalThemeElimination && f.remover != null) { invalid() }
                val id = if (event is RemoveTheme) {
                    ensure(event.playerId == f.remover) { invalid() }
                    event.themeId
                } else (event as HostRemoveTheme).themeId
                ensure(id in f.themes) { invalid() }
                remove(id)
            }
            is ConfirmStake -> {
                ensure(phase == GamePhase.FinalBetting && event.playerId !in f.stakes) { invalid() }
                ensure(event.amount in 1..f.limits.getValue(event.playerId)) { invalid() }
                val updated = f.copy(stakes = f.stakes + (event.playerId to event.amount))
                if (updated.stakes.size == f.roster.size) state.reveal(updated) else state.copy(finalRound = updated)
            }
            is CloseBetting -> {
                ensure(phase == GamePhase.FinalBetting) { invalid() }
                state.reveal(f)
            }
            is FinalAnswerEvent -> {
                ensure(phase == GamePhase.FinalAnswering) { invalid() }
                val previous = f.answers[event.playerId] ?: FinalAnswer()
                ensure(!previous.locked && event.version == previous.version + 1) { invalid() }
                val answer = when (event) {
                    is SubmitFinalPoint -> {
                        ensure(state.acceptsPoint(event.questionId, event.point)) { invalid() }
                        FinalAnswer(version = event.version, locked = true, point = event.point)
                    }
                    is SubmitFinalOption -> {
                        ensure(state.option(event.questionId, event.optionId) != null) { invalid() }
                        FinalAnswer(version = event.version, locked = true, optionId = event.optionId)
                    }
                    is WriteFinalAnswer -> {
                        ensure(state.currentQuestion?.answer is Answer.Simple && event.text.length <= MAX_FINAL_TEXT) { invalid() }
                        FinalAnswer(event.text, event.version, event.submit)
                    }
                }
                val updated = f.copy(answers = f.answers + (event.playerId to answer))
                if (updated.roster.all { updated.answers[it]?.locked == true }) state.review(updated)
                else state.copy(finalRound = updated)
            }
            is CloseAnswers -> {
                ensure(phase == GamePhase.FinalAnswering) { invalid() }
                state.review(f)
            }
            is FinalTick -> {
                ensure(f.seconds > 0 && f.seconds == event.fromSeconds) { invalid() }
                if (f.seconds > 1) state.copy(finalRound = f.copy(seconds = f.seconds - 1))
                else when (phase) {
                    GamePhase.FinalThemeElimination -> remove(chooseTheme(f.themes))
                    GamePhase.FinalBetting -> state.reveal(f)
                    GamePhase.RevealingFinalQuestion -> {
                        val question = checkNotNull(state.currentRound).themes[f.themes.single()].questions.first()
                        state.copy(currentQuestion = question).move(f, GamePhase.FinalAnswering, 45)
                    }
                    GamePhase.FinalAnswering -> state.review(f)
                    GamePhase.FinalReview -> {
                        val answer = f.answers.getValue(f.reviewing)
                        val key = state.currentQuestion?.answer
                        when {
                            answer.missing -> state.settle(f, correct = false)
                            key is Answer.Select -> state.settle(f, key.options[checkNotNull(answer.optionId)].correct)
                            else -> state.move(f.copy(stage = ReviewStage.Answer), phase)
                        }
                    }
                    GamePhase.ShowingFinalAnswer -> error("Untimed final phase")
                }
            }
            is JudgeFinalAnswer -> {
                ensure(phase == GamePhase.FinalReview && f.stage == ReviewStage.Answer) { invalid() }
                state.settle(f, event.correct, event.multiplier)
            }
            is AdvanceReview -> {
                ensure(phase == GamePhase.FinalReview && f.stage == ReviewStage.Outcome) { invalid() }
                if (f.cursor == f.reviewOrder.lastIndex) {
                    state.move(f.copy(answers = emptyMap(), stakes = emptyMap(), scoreChange = null), GamePhase.ShowingFinalAnswer)
                } else {
                    state.introducePlayer(f, f.cursor + 1)
                }
            }
            is EndFinal -> {
                ensure(phase == GamePhase.ShowingFinalAnswer) { invalid() }
                state.finish()
            }
        }
    }
}
