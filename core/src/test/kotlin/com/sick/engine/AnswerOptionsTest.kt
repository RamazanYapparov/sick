package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID
import kotlin.test.*

class AnswerOptionsTest {
    private var millis = 0L
    private val options = Answer.Select(listOf(
        Answer.Select.Option("A", "Same", false), Answer.Select.Option("B", "Same", true),
    ))
    private val q = Question(price = 100, type = Question.Type.Simple, contents = emptyList(), answer = options)

    private fun GameEngine.accept(event: GameEvent) = assertTrue(process(event).isRight(), event::class.simpleName)
    private fun GameEngine.reject(event: GameEvent) {
        val before = snapshot()
        assertTrue(process(event).isLeft(), event::class.simpleName)
        assertEquals(before, snapshot())
    }

    private fun game(type: RoundType = RoundType.Simple, answer: Answer = options): GameEngine {
        val round = Round("R", type, listOf(Theme("T", listOf(q.copy(answer = answer)))))
        return GameEngine(Package("P", "", emptyList(), "", listOf(round))) { millis * 1_000_000 }.apply {
            accept(PlayerJoined("A"))
            accept(PlayerJoined("B"))
            accept(StartGame)
            if (type == RoundType.Simple) {
                accept(SelectActivePlayer(state.players.first().id))
                accept(QuestionSelected(q.id))
                accept(QuestionRevealed)
            } else {
                repeat(3) { accept(FinalTick(final.step, final.seconds)) }
            }
        }
    }

    private val GameEngine.final get() = state.finalRound!!

    @Test fun `only the Answering Player can submit and the Pack scores each attempt exactly once`() = with(game()) {
        val (a, b) = state.players.map { it.id }
        millis = 80
        accept(PlayerBuzzed(a))
        val first = SubmitOption(a, q.id, state.answerAttempt!!.id, 0)
        millis = 120
        accept(PlayerBuzzed(b))
        reject(first.copy(playerId = b))
        reject(first.copy(questionId = UUID.randomUUID()))
        reject(first.copy(attemptId = UUID.randomUUID()))
        reject(first.copy(optionId = -1))
        reject(first.copy(optionId = 2))
        reject(HostAccepted())
        reject(HostAccepted(ScoreMultiplier.DOUBLE))
        reject(HostRejected)
        accept(PauseTimer)
        reject(first)
        accept(ResumeTimer)
        accept(first)
        reject(first.copy(optionId = 1))
        reject(AnswerTimerTick(first.attemptId))
        reject(AnswerTimerExpired(first.attemptId))
        assertEquals(0, state.answerAttempt!!.optionId)
        assertEquals(listOf(80L, 120L), state.buzzes.map { it.reactionMillis })
        assertEquals(listOf(-100, 0), state.players.map { it.score })
        assertNull(state.answeringPlayerId)
        assertEquals(false, state.submittedOption?.correct)
        assertEquals(GamePhase.ShowingRejectedOption, phase)
        reject(HostRejected)
        reject(PlayerBuzzed(b))
        reject(RejectedOptionShown(UUID.randomUUID()))
        millis = 2120
        accept(RejectedOptionShown(first.attemptId))
        assertNull(state.answerAttempt)
        millis = 2150
        accept(PlayerBuzzed(b))
        reject(first)
        reject(first.copy(playerId = b))
        reject(AnswerTimerTick(first.attemptId))
        reject(AnswerTimerExpired(first.attemptId))
        val second = SubmitOption(b, q.id, state.answerAttempt!!.id, 1)
        accept(second)
        assertEquals(GamePhase.ShowingAnswer, phase)
        reject(second)
        reject(HostAccepted())
        reject(HostRejected)
        reject(AnswerTimerExpired(second.attemptId))
        assertNull(state.answeringPlayerId)
        assertEquals(true, state.submittedOption?.correct)
        assertEquals(b, state.activePlayerId)
        assertEquals(listOf(-100, 100), state.players.map { it.score })
        assertEquals(listOf(80L, 30L), state.players.map { it.stats.averageReactionMillis })
        accept(AnswerShown)
        assertNull(state.answerAttempt)
    }

    @Test fun `each accepted alternative earns the full price even when another player has skipped`() {
        val alternatives = Answer.Select(listOf(
            Answer.Select.Option("A", "29", true), Answer.Select.Option("B", "30", false),
            Answer.Select.Option("C", "31", true),
        ))
        for (optionId in listOf(0, 2)) with(game(answer = alternatives)) {
            val (a, b) = state.players.map { it.id }
            accept(PlayerSkipped(a))
            accept(PlayerBuzzed(b))
            accept(SubmitOption(b, q.id, state.answerAttempt!!.id, optionId))
            assertEquals(GamePhase.ShowingAnswer, phase)
            assertEquals(100, state.findPlayer(b)!!.score)
            assertEquals(1, state.findPlayer(b)!!.stats.correct)
        }
    }

    @Test fun `expiry and Skip Answer invalidate pending choices`() = with(game()) {
        val (a, b) = state.players.map { it.id }
        accept(PlayerBuzzed(a))
        val stale = SubmitOption(a, q.id, state.answerAttempt!!.id, 0)
        accept(AnswerTimerExpired(stale.attemptId))
        reject(stale)
        accept(PlayerBuzzed(b))
        val pending = SubmitOption(b, q.id, state.answerAttempt!!.id, 1)
        accept(HostSkippedAnswer)
        reject(pending)
        assertNull(state.answerAttempt)
        assertEquals(GamePhase.ShowingAnswer, phase)
        assertEquals(listOf(-100, 0), state.players.map { it.score })
        assertEquals(PlayerStats(), state.players.last().stats)
    }

    @Test fun `delayed timeout after Skip Answer cannot penalize the next Answering Player`() = with(game()) {
        val (a, b) = state.players.map { it.id }
        accept(PlayerBuzzed(a))
        val first = state.answerAttempt!!.id
        accept(HostSkippedAnswer)
        accept(PlayerBuzzed(b))
        reject(AnswerTimerTick(first))
        reject(AnswerTimerExpired(first))
        accept(SubmitOption(b, q.id, state.answerAttempt!!.id, 0))
        reject(HostSkippedAnswer)
        assertEquals(GamePhase.ShowingAnswer, phase)
        assertEquals(listOf(0, -100), state.players.map { it.score })
    }

    @Test fun `spoken verdict closes the attempt and simple answers cannot take option IDs`() {
        with(game(answer = Answer.Simple(listOf("A"), emptyList()))) {
            val a = state.players.first().id
            accept(PlayerBuzzed(a))
            val submit = SubmitOption(a, q.id, state.answerAttempt!!.id, 0)
            reject(submit)
            accept(HostAccepted())
            reject(submit)
            assertEquals(100, state.players.first().score)
        }
    }

    @Test fun `identical final options settle independently on reveal without a host verdict`() = with(game(RoundType.Final)) {
        val (a, b) = final.roster
        val first = SubmitFinalOption(final.step, a, 1, q.id, 0)
        reject(WriteFinalAnswer(final.step, a, 1, "A", false))
        reject(WriteFinalAnswer(final.step, a, 1, "A", true))
        reject(first.copy(version = 2))
        reject(first.copy(questionId = UUID.randomUUID()))
        reject(first.copy(optionId = 2))
        accept(PauseFinal(final.step, true))
        reject(first.copy(step = final.step))
        accept(PauseFinal(final.step, false))
        reject(first)
        val submit = first.copy(step = final.step)
        accept(submit)
        reject(submit.copy(optionId = 1, version = 2))
        assertEquals(setOf(a), final.answers.keys)
        accept(submit.copy(playerId = b))
        assertEquals(GamePhase.FinalReview, phase)
        assertEquals(listOf(0, 0), final.answers.values.map { it.optionId })
        assertTrue(state.players.all { it.score == 0 })
        for (id in listOf(a, b)) {
            assertEquals(id, final.reviewing)
            reject(JudgeFinalAnswer(final.step, true))
            val reveal = FinalTick(final.step, 1)
            accept(reveal)
            assertEquals(ReviewStage.Outcome, final.stage)
            assertEquals(-1, final.scoreChange)
            reject(reveal)
            reject(JudgeFinalAnswer(final.step, true, ScoreMultiplier.DOUBLE))
            accept(AdvanceReview(final.step))
        }
        assertEquals(listOf(-1, -1), state.players.map { it.score })
        assertTrue(state.players.all { it.stats.averageReactionMillis == null && it.stats.correct + it.stats.wrong == 1 })
        assertTrue(final.answers.isEmpty())
    }
}
