package com.sick.engine

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.ensure
import arrow.core.raise.ensureNotNull
import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID

internal fun GameState.startGroup(kind: GroupKind): GameState {
    val roster = players.map { it.id }
    val limits = if (kind == GroupKind.StakeAll) PrivateCollection.limits(players, roster) else emptyMap()
    val stakes = if (kind == GroupKind.StakeAll) limits.filterValues { it == 1 } else {
        val price = checkNotNull(currentQuestion).price
        roster.associateWith { price }
    }
    val phase = if (stakes.size < roster.size) GamePhase.GroupBetting else groupRevealPhase()
    return copy(
        groupQuestion = GroupQuestionState(
            kind, roster, checkNotNull(activePlayerId), phase, groupSeconds(phase), limits = limits, stakes = stakes,
        ),
        timerRemaining = 0, answerTimerRemaining = 0,
    )
}

private fun GameState.groupRevealPhase() = if (settings[GameTimerSetting.ANNOUNCEMENT] == 0)
    GamePhase.GroupAnswering else GamePhase.RevealingGroupQuestion

private fun GameState.groupSeconds(phase: GamePhase.Group) = when (phase) {
    GamePhase.GroupBetting -> settings[GameTimerSetting.GROUP_STAKE]
    GamePhase.RevealingGroupQuestion -> settings[GameTimerSetting.ANNOUNCEMENT]
    GamePhase.GroupAnswering -> settings[GameTimerSetting.GROUP_ANSWER]
    GamePhase.GroupReview, GamePhase.ShowingGroupAnswer -> 0
}

private fun GameState.moveGroup(g: GroupQuestionState, phase: GamePhase.Group, seconds: Int = groupSeconds(phase)) =
    copy(groupQuestion = g.copy(phase = phase, step = UUID.randomUUID(), seconds = seconds))

private fun GameState.revealGroup(g: GroupQuestionState): GameState {
    val ready = if (g.stakes.size == g.roster.size) g else g.copy(stakes = PrivateCollection.commitments(g.roster, g.stakes))
    return moveGroup(ready, groupRevealPhase())
}

private fun GameState.closeGroup(g: GroupQuestionState): GameState {
    val race = g.kind == GroupKind.FirstCorrect
    val winner = g.submissionOrder.firstOrNull { g.verdicts[it]?.correct == true }
    val order = if (!race) PrivateCollection.order(players, g.roster)
        else if (winner == null) g.submissionOrder else g.submissionOrder.take(g.submissionOrder.indexOf(winner) + 1)
    val closed = g.copy(collectionClosed = true, answers = PrivateCollection.lock(g.roster, g.answers), reviewOrder = order)
    val state = if (winner == null) this else copy(activePlayerId = winner)
    return if (order.isEmpty()) state.showGroupAnswer(closed) else state.introduceGroup(closed, 0)
}

private fun GameState.introduceGroup(g: GroupQuestionState, cursor: Int): GameState {
    val next = g.copy(cursor = cursor, stage = ReviewStage.Name, scoreChange = null)
    val seconds = settings[GameTimerSetting.INTRODUCTION]
    return if (seconds == 0) revealGroupAnswer(next) else moveGroup(next, GamePhase.GroupReview, seconds)
}

private fun GameState.revealGroupAnswer(g: GroupQuestionState): GameState {
    val id = checkNotNull(g.reviewing)
    val answer = g.answers.getValue(id)
    val key = currentQuestion?.answer
    val verdict = g.verdicts[id] ?: when {
        answer.missing -> GroupVerdict(false)
        key is Answer.Select -> GroupVerdict(key.options[checkNotNull(answer.optionId)].correct)
        else -> null
    }
    return if (verdict == null) moveGroup(g.copy(stage = ReviewStage.Answer), GamePhase.GroupReview)
        else settleGroup(g, verdict)
}

private fun GameState.showGroupAnswer(g: GroupQuestionState) = moveGroup(
    g.copy(answers = emptyMap(), stakes = emptyMap(), verdicts = emptyMap(), scoreChange = null), GamePhase.ShowingGroupAnswer,
)

private fun GameState.settleGroup(g: GroupQuestionState, verdict: GroupVerdict): GameState {
    val id = checkNotNull(g.reviewing)
    val (scored, delta) = PrivateCollection.settle(players, id, g.stakes.getValue(id), verdict.correct, verdict.multiplier)
    val raceWinner = g.kind == GroupKind.FirstCorrect && verdict.correct
    return copy(players = scored, activePlayerId = if (raceWinner) id else activePlayerId).moveGroup(
        g.copy(stage = ReviewStage.Outcome, scoreChange = delta,
            reviewOrder = if (raceWinner) g.reviewOrder.take(g.cursor + 1) else g.reviewOrder), GamePhase.GroupReview,
    )
}

/** Resolve options in acceptance order, never skipping an earlier host-judged submission. */
private fun GameState.resolveRaceOptions(g: GroupQuestionState): GameState {
    var next = g
    val key = currentQuestion?.answer as? Answer.Select
    if (key != null) {
        while (true) {
            val id = next.pending ?: break
            val correct = key.options[checkNotNull(next.answers[id]?.optionId)].correct
            next = next.copy(verdicts = next.verdicts + (id to GroupVerdict(correct)))
            if (correct) return closeGroup(next)
        }
    }
    return if (next.roster.all { next.answers[it]?.locked == true }) closeGroup(next) else copy(groupQuestion = next)
}

internal fun GameState.applyGroup(event: FinalEvent, phase: GamePhase): Either<GameError, GameState> = either {
    val g = checkNotNull(groupQuestion)
    fun invalid() = GameError.InvalidEvent(event, phase)
    ensure(event.step == g.step) { invalid() }
    ensure(!isTimerPaused || event is PauseFinal || event is SkipFinal) { invalid() }
    if (event is FinalPlayerEvent) ensure(event.playerId in g.roster) { invalid() }
    when (event) {
        is PauseFinal -> {
            ensure(event.paused != isTimerPaused && (g.seconds > 0 || g.phase == GamePhase.ShowingGroupAnswer)) { invalid() }
            copy(isTimerPaused = event.paused).moveGroup(g, g.phase, g.seconds)
        }
        is SkipFinal -> {
            ensure(!g.collectionClosed) { invalid() }
            exitRegularQuestion()
        }
        is ConfirmStake -> {
            ensure(g.phase == GamePhase.GroupBetting && event.playerId !in g.stakes && event.amount in 1..g.limits.getValue(event.playerId)) { invalid() }
            val next = g.copy(stakes = g.stakes + (event.playerId to event.amount))
            if (next.stakes.size == next.roster.size) revealGroup(next) else copy(groupQuestion = next)
        }
        is CloseBetting -> {
            ensure(g.phase == GamePhase.GroupBetting) { invalid() }
            revealGroup(g)
        }
        is FinalAnswerEvent -> {
            ensure(g.phase == GamePhase.GroupAnswering) { invalid() }
            val answer = ensureNotNull(PrivateCollection.answer(this@applyGroup, g.answers[event.playerId] ?: FinalAnswer(), event)) { invalid() }
            val race = g.kind == GroupKind.FirstCorrect
            ensure(!race || !answer.locked || !answer.missing) { invalid() }
            val next = g.copy(answers = g.answers + (event.playerId to answer),
                submissionOrder = if (race && answer.locked) g.submissionOrder + event.playerId else g.submissionOrder)
            if (race) resolveRaceOptions(next)
            else if (next.roster.all { next.answers[it]?.locked == true }) closeGroup(next) else copy(groupQuestion = next)
        }
        is CloseAnswers -> {
            ensure(g.phase == GamePhase.GroupAnswering) { invalid() }
            closeGroup(g)
        }
        is JudgeFinalAnswer -> {
            val verdict = GroupVerdict(event.correct, event.multiplier)
            if (g.phase == GamePhase.GroupAnswering && g.kind == GroupKind.FirstCorrect) {
                val id = ensureNotNull(g.pending) { invalid() }
                ensure(currentQuestion?.answer !is Answer.Select) { invalid() }
                val next = g.copy(verdicts = g.verdicts + (id to verdict), step = UUID.randomUUID())
                if (event.correct) closeGroup(next) else resolveRaceOptions(next)
            } else {
                ensure(g.phase == GamePhase.GroupReview && g.stage == ReviewStage.Answer && currentQuestion?.answer !is Answer.Select) { invalid() }
                settleGroup(g, verdict)
            }
        }
        is AdvanceReview -> {
            ensure(g.phase == GamePhase.GroupReview && g.stage == ReviewStage.Outcome) { invalid() }
            if (g.cursor == g.reviewOrder.lastIndex) showGroupAnswer(g) else introduceGroup(g, g.cursor + 1)
        }
        is EndFinal -> {
            ensure(g.phase == GamePhase.ShowingGroupAnswer) { invalid() }
            exitRegularQuestion()
        }
        is FinalTick -> {
            ensure(g.seconds > 0 && g.seconds == event.fromSeconds) { invalid() }
            if (g.seconds > 1) copy(groupQuestion = g.copy(seconds = g.seconds - 1))
            else when (g.phase) {
                GamePhase.GroupBetting -> revealGroup(g)
                GamePhase.RevealingGroupQuestion -> moveGroup(g, GamePhase.GroupAnswering)
                GamePhase.GroupAnswering -> closeGroup(g)
                GamePhase.GroupReview -> revealGroupAnswer(g)
                GamePhase.ShowingGroupAnswer -> error("Untimed group phase")
            }
        }
        is PickRemover, is HostRemoveTheme, is RemoveTheme, is SelectFinalTheme, is HostSelectFinalTheme,
        is SkipFinalQuestion -> raise(invalid())
    }
}
