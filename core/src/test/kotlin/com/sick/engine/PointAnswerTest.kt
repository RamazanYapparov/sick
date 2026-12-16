package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class PointAnswerTest {
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("map.png")))
    private val target = Answer.Point(image, 0.5, 0.5, 1.0, 0.1)
    private val question = Question(price = 100, type = Question.Type.Simple, contents = listOf(image), answer = target)
    private val corner = ImagePoint(0.0, 1.0)
    private val invalid = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -0.01, 1.001)

    private fun GameEngine.accept(event: GameEvent) = assertTrue(process(event).isRight(), event::class.simpleName)
    private fun GameEngine.reject(event: GameEvent) {
        val before = snapshot()
        assertTrue(process(event).isLeft(), event::class.simpleName)
        assertEquals(before, snapshot())
    }

    private fun game(type: RoundType = RoundType.Simple, answer: Answer = target): GameEngine {
        val round = Round("R", type, listOf(Theme("T", listOf(question.copy(answer = answer)))))
        return GameEngine(Package("P", "", emptyList(), "", listOf(round))).apply {
            accept(PlayerJoined("A"))
            accept(PlayerJoined("B"))
            accept(StartGame)
            if (type == RoundType.Simple) {
                accept(SelectActivePlayer(state.players.first().id))
                accept(QuestionSelected(question.id))
                accept(QuestionRevealed)
                accept(PlayerBuzzed(state.players.first().id))
            } else {
                repeat(3) { accept(FinalTick(final.step, final.seconds)) }
            }
        }
    }

    private val GameEngine.final get() = state.finalRound!!
    private fun GameEngine.submit() = SubmitPoint(state.answeringPlayerId!!, question.id, state.answerAttempt!!.id, corner)

    @Test fun `only one point can beat expiry and only the host settles it`() = with(game()) {
        val (a, b) = state.players.map { it.id }
        val first = submit()
        accept(PlayerBuzzed(b))
        reject(first.copy(playerId = b))
        reject(first.copy(questionId = UUID.randomUUID()))
        reject(first.copy(attemptId = UUID.randomUUID()))
        for (bad in invalid) {
            reject(first.copy(point = ImagePoint(bad, 0.5)))
            reject(first.copy(point = ImagePoint(0.5, bad)))
        }
        accept(PauseTimer)
        reject(first)
        accept(ResumeTimer)
        val buzzes = state.buzzes
        accept(first)
        reject(first.copy(point = ImagePoint(1.0, 0.0)))
        reject(PauseTimer)
        reject(AnswerTimerTick(first.attemptId))
        reject(AnswerTimerExpired(first.attemptId))
        assertEquals(buzzes, state.buzzes)
        assertEquals(a, state.answeringPlayerId)
        assertEquals(0, state.players.first().score)
        accept(HostRejected)
        assertEquals(GamePhase.ShowingQuestion, phase)
        assertNull(state.answerAttempt)
        accept(PlayerBuzzed(b))
        reject(first.copy(playerId = b))
        assertNull(state.answerAttempt!!.point)
        accept(submit())
        accept(HostAccepted(ScoreMultiplier.DOUBLE))
        reject(HostRejected)
        assertEquals(listOf(-100, 200), state.players.map { it.score })
        assertEquals(b, state.activePlayerId)
    }

    @Test fun `expiry and spoken judgment close the attempt without waiting for a point`() = with(game()) {
        val first = submit()
        accept(AnswerTimerExpired(first.attemptId))
        reject(first)
        accept(PlayerBuzzed(state.players.last().id))
        val second = submit()
        accept(HostAccepted())
        reject(second)
        assertEquals(listOf(-100, 100), state.players.map { it.score })
    }

    @Test fun `final points require the right step version and kind and cannot be edited`() = with(game(RoundType.Final)) {
        val (a, b) = final.roster
        val initial = SubmitFinalPoint(final.step, a, 1, question.id, corner)
        reject(WriteFinalAnswer(final.step, a, 1, "text", false))
        reject(WriteFinalAnswer(final.step, a, 1, "text", true))
        reject(SubmitFinalOption(final.step, a, 1, question.id, 0))
        reject(initial.copy(version = 2))
        reject(initial.copy(playerId = UUID.randomUUID()))
        reject(initial.copy(questionId = UUID.randomUUID()))
        for (bad in invalid) reject(initial.copy(point = ImagePoint(0.0, bad)))
        accept(PauseFinal(final.step, true))
        reject(initial.copy(step = final.step))
        accept(PauseFinal(final.step, false))
        reject(initial)
        val submit = initial.copy(step = final.step)
        accept(submit)
        reject(submit.copy(version = 2))
        accept(submit.copy(playerId = b))
        assertEquals(GamePhase.FinalReview, phase)
        assertTrue(state.players.all { it.score == 0 })
        reject(JudgeFinalAnswer(final.step, true))
        accept(FinalTick(final.step, 1))
        val judge = JudgeFinalAnswer(final.step, true, ScoreMultiplier.DOUBLE)
        accept(judge)
        reject(judge)
        reject(judge.copy(step = final.step))
        assertEquals(2, state.players.first().score)
    }

    @Test fun `text questions cannot take a point`() {
        val text = Answer.Simple(listOf("yes"), emptyList())
        with(game(answer = text)) { reject(submit()) }
        with(game(RoundType.Final, text)) {
            reject(SubmitFinalPoint(final.step, final.roster.first(), 1, question.id, corner))
        }
    }
}
