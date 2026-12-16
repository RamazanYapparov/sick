package com.sick.engine

import com.sick.event.*
import com.sick.model.PlayerStats
import com.sick.service.ScoreMultiplier
import com.sick.test.QUESTION_IDS
import com.sick.test.minimalPackage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GameEngineStatsTest {
    private var millis = 0L
    private val engine = GameEngine(minimalPackage(rounds = 2)) { millis * 1_000_000 }

    private fun play(vararg events: GameEvent) {
        events.forEach { assertTrue(engine.process(it).isRight(), "$it rejected in ${engine.phase}") }
    }

    @Test
    fun `judged answers accumulate across rounds with the Reaction Time of the Answering Player`() {
        play(PlayerJoined("Alice"), PlayerJoined("Bob"), StartGame)
        val (alice, bob) = engine.state.players.map { it.id }
        play(SelectActivePlayer(alice), QuestionSelected(QUESTION_IDS[0][0]), QuestionRevealed)
        millis = 120
        play(PlayerBuzzed(alice))
        millis = 150
        play(PlayerBuzzed(bob), HostRejected)
        millis = 400
        play(PlayerBuzzed(bob), HostAccepted(ScoreMultiplier.DOUBLE), AnswerShown, NextRound)
        play(SelectActivePlayer(alice), QuestionSelected(QUESTION_IDS[1][0]), QuestionRevealed)
        millis = 600
        play(PlayerBuzzed(alice), HostAccepted(), AnswerShown, NextRound, AdjustPlayerScore(bob, -50))

        val (a, b) = engine.state.players
        assertEquals(PlayerStats(correct = 1, wrong = 1, totalReactionMillis = 320), a.stats)
        assertEquals(50, a.stats.accuracyPercent)
        assertEquals(160L, a.stats.averageReactionMillis)
        assertEquals(150, b.score)
        assertEquals(PlayerStats(correct = 1, totalReactionMillis = 250), b.stats)
    }

    @Test
    fun `expiry counts as wrong and dismissed answers do not count as attempts or skips`() {
        play(PlayerJoined("Alice"), PlayerJoined("Bob"), StartGame)
        val (alice, bob) = engine.state.players.map { it.id }
        play(SelectActivePlayer(alice), QuestionSelected(QUESTION_IDS[0][0]), QuestionRevealed)
        millis = 300
        play(PlayerBuzzed(alice))
        play(AnswerTimerExpired(engine.state.answerAttempt!!.id), PlayerBuzzed(bob), HostSkippedAnswer, AnswerShown)
        val (a, b) = engine.state.players
        assertEquals(PlayerStats(wrong = 1, totalReactionMillis = 300), a.stats)
        assertEquals(0, a.stats.accuracyPercent)
        assertEquals(PlayerStats(), b.stats)
        assertNull(b.stats.averageReactionMillis)
        assertNull(b.stats.accuracyPercent)
    }

    @Test
    fun `each accepted skip vote counts once including the one ending the question`() {
        play(PlayerJoined("Alice"), PlayerJoined("Bob"), StartGame)
        val (alice, bob) = engine.state.players.map { it.id }
        play(SelectActivePlayer(alice), QuestionSelected(QUESTION_IDS[0][0]), QuestionRevealed)
        play(PlayerSkipped(alice))
        assertTrue(engine.process(PlayerSkipped(alice)).isLeft())
        play(PlayerSkipped(bob), AnswerShown, NextRound, SkipRound, NextRound)
        engine.state.players.forEach { assertEquals(PlayerStats(skipVotes = 1), it.stats) }
    }
}
