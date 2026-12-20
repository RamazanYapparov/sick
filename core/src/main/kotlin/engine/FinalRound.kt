package com.sick.engine

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.ensure
import arrow.core.raise.ensureNotNull
import com.sick.event.*
import com.sick.model.*
import com.sick.model.GameTimerSetting.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID

/** Pure transitions evaluated under GameEngine's lock. Automatic steps publish only their end state. */
internal class FinalRound(private val chooseTheme: (List<Int>) -> Int) {
    fun enter(state: GameState) = state.startQuestion(checkNotNull(state.currentRound).themes.indices.toList())

    private fun GameState.startQuestion(themes: List<Int>, previous: ThemeSelectionOrder? = null): GameState {
        val participants = if (settings.everyonePlays) players else players.filter { it.score > 0 }
        if (participants.isEmpty()) return finish()
        val eligible = if (settings.everyoneChooses || !settings.everyonePlays) participants
            else participants.filter { it.score > 0 }.ifEmpty { participants }
        val total = if (settings.playAllThemes) checkNotNull(currentRound).themes.size else 1
        val order = if (settings.playAllThemes) {
            previous?.advance(eligible) ?: ThemeSelectionOrder.freeze(eligible)
        } else ThemeEliminationOrder.freeze(eligible, themes.size - 1)
        return nextTurn(FinalRoundState(
            roster = participants.map { it.id }, themes = themes, order = order,
            totalQuestions = total, questionNumber = if (settings.playAllThemes) total - themes.size + 1 else 1,
        ))
    }

    private fun GameState.playTheme(final: FinalRoundState, id: Int) = nextTurn(when (val order = final.order) {
        is ThemeEliminationOrder -> final.copy(themes = final.themes - id, order = order.advance())
        is ThemeSelectionOrder -> final.copy(themes = listOf(id), remainingThemes = final.themes - id)
    })

    private fun GameState.completeQuestion(final: FinalRoundState): GameState {
        if (final.remainingThemes.isEmpty()) return finish()
        val question = checkNotNull(currentRound).themes[final.themes.single()].questions.first()
        return copy(
            currentQuestion = null, isTimerPaused = false, playedQuestionIds = playedQuestionIds + question.id,
        ).startQuestion(final.remainingThemes, final.order as ThemeSelectionOrder)
    }

    private fun GameState.nextTurn(final: FinalRoundState): GameState {
        if (final.themes.size > 1) {
            return move(final, GamePhase.FinalThemeElimination, if (final.remover == null) 0 else settings[FINAL_THEME])
        }
        val limits = PrivateCollection.limits(players, final.roster)
        val betting = final.copy(limits = limits, stakes = limits.filterValues { it == 1 })
        return if (betting.stakes.size == final.roster.size) reveal(betting)
            else move(betting, GamePhase.FinalBetting, settings[FINAL_STAKE])
    }

    private fun GameState.move(final: FinalRoundState, phase: GamePhase.Final, seconds: Int = 0) =
        copy(finalRound = final.copy(phase = phase, step = UUID.randomUUID(), seconds = seconds))

    private fun GameState.reveal(final: FinalRoundState): GameState {
        val committed = final.copy(stakes = PrivateCollection.commitments(final.roster, final.stakes))
        val seconds = settings[ANNOUNCEMENT]
        return if (seconds == 0) openAnswers(committed) else move(committed, GamePhase.RevealingFinalQuestion, seconds)
    }

    private fun GameState.openAnswers(final: FinalRoundState): GameState {
        val question = checkNotNull(currentRound).themes[final.themes.single()].questions.first()
        return copy(currentQuestion = question).move(final, GamePhase.FinalAnswering, settings[FINAL_ANSWER])
    }

    private fun GameState.review(final: FinalRoundState) = introducePlayer(
        final.copy(
            answers = PrivateCollection.lock(final.roster, final.answers),
            reviewOrder = PrivateCollection.order(players, final.roster),
        ),
        cursor = 0,
    )

    private fun GameState.introducePlayer(final: FinalRoundState, cursor: Int): GameState {
        val next = final.copy(cursor = cursor, stage = ReviewStage.Name, scoreChange = null)
        val seconds = settings[INTRODUCTION]
        return if (seconds == 0) showAnswer(next) else move(next, GamePhase.FinalReview, seconds)
    }

    private fun GameState.showAnswer(final: FinalRoundState): GameState {
        val answer = final.answers.getValue(final.reviewing)
        val key = currentQuestion?.answer
        return when {
            answer.missing -> settle(final, correct = false)
            key is Answer.Select -> settle(final, key.options[checkNotNull(answer.optionId)].correct)
            else -> move(final.copy(stage = ReviewStage.Answer), GamePhase.FinalReview)
        }
    }

    private fun GameState.settle(
        final: FinalRoundState,
        correct: Boolean,
        multiplier: ScoreMultiplier = ScoreMultiplier.FULL,
    ): GameState {
        val stake = final.stakes.getValue(final.reviewing)
        val (scored, delta) = PrivateCollection.settle(players, final.reviewing, stake, correct, multiplier)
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
        ensure(!state.isTimerPaused || event is PauseFinal || event is SkipFinal || event is SkipFinalQuestion) { invalid() }
        if (event is FinalPlayerEvent) ensure(event.playerId in f.roster) { invalid() }
        val canSkip = phase != GamePhase.FinalReview && phase != GamePhase.ShowingFinalAnswer

        when (event) {
            is SkipFinal -> {
                ensure(canSkip) { invalid() }
                state.finish()
            }
            is SkipFinalQuestion -> {
                ensure(state.settings.playAllThemes && canSkip && phase != GamePhase.FinalThemeElimination) { invalid() }
                state.completeQuestion(f)
            }
            is PauseFinal -> {
                ensure(event.paused != state.isTimerPaused && (f.seconds > 0 || phase == GamePhase.ShowingFinalAnswer)) { invalid() }
                state.copy(isTimerPaused = event.paused).move(f, phase, f.seconds)
            }
            is PickRemover -> {
                ensure(phase == GamePhase.FinalThemeElimination && f.remover == null && event.playerId in f.candidates) { invalid() }
                state.nextTurn(f.copy(order = f.order.pick(event.playerId)))
            }
            is FinalThemeEvent -> {
                ensure(phase == GamePhase.FinalThemeElimination && f.remover != null) { invalid() }
                if (event is FinalPlayerEvent) ensure(event.playerId == f.remover) { invalid() }
                val selecting = event is HostSelectFinalTheme || event is SelectFinalTheme
                ensure(selecting == state.settings.playAllThemes && event.themeId in f.themes) { invalid() }
                state.playTheme(f, event.themeId)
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
                val answer = ensureNotNull(PrivateCollection.answer(state, previous, event)) { invalid() }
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
                    GamePhase.FinalThemeElimination -> state.playTheme(f, chooseTheme(f.themes))
                    GamePhase.FinalBetting -> state.reveal(f)
                    GamePhase.RevealingFinalQuestion -> state.openAnswers(f)
                    GamePhase.FinalAnswering -> state.review(f)
                    GamePhase.FinalReview -> state.showAnswer(f)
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
                state.completeQuestion(f)
            }
        }
    }
}
