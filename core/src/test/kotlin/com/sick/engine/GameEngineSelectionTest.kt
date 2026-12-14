package com.sick.engine

import com.sick.event.*
import com.sick.state.GamePhase
import com.sick.test.QUESTION_IDS
import com.sick.test.minimalPackage
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class GameEngineSelectionTest {
    private fun choosing(): GameEngine = GameEngine(minimalPackage(rounds = 2, questionsPerTheme = 3)).also {
        it.process(PlayerJoined("Alice"))
        it.process(PlayerJoined("Bob"))
        it.process(StartGame)
        it.process(SelectActivePlayer(it.state.players.first().id))
    }

    @Test fun `both selection paths validate round played status identity and turn without mutation`() {
        val engine = choosing()
        val alice = engine.state.players.first().id
        val bob = engine.state.players.last().id
        val turn = engine.state.selectionTurn
        fun rejected(event: GameEvent, error: kotlin.reflect.KClass<out GameError>) {
            val before = engine.snapshot()
            val result = engine.process(event)
            assertTrue(result.isLeft())
            assertTrue(error.isInstance(result.leftOrNull()))
            assertEquals(before, engine.snapshot())
        }
        rejected(PlayerSelectedQuestion(bob, QUESTION_IDS[0][0], turn), GameError.ForbiddenSelection::class)
        rejected(PlayerSelectedQuestion(UUID.randomUUID(), QUESTION_IDS[0][0], turn), GameError.PlayerError::class)
        rejected(PlayerSelectedQuestion(alice, QUESTION_IDS[0][0], turn - 1), GameError.StaleSelection::class)
        rejected(QuestionSelected(QUESTION_IDS[1][0]), GameError.QuestionUnavailable::class)
        rejected(PlayerSelectedQuestion(alice, QUESTION_IDS[1][0], turn), GameError.QuestionUnavailable::class)
        engine.process(AdjustPlayerScore(alice, 10))
        assertEquals(turn, engine.state.selectionTurn)
        assertTrue(engine.process(PlayerSelectedQuestion(alice, QUESTION_IDS[0][0], turn)).isRight())
        assertEquals(GamePhase.RevealingQuestion, engine.phase)
        rejected(QuestionSelected(QUESTION_IDS[0][1]), GameError.InvalidEvent::class)
        rejected(PlayerSelectedQuestion(alice, QUESTION_IDS[0][0], turn), GameError.InvalidEvent::class)
        engine.process(SkipQuestion)
        engine.process(AnswerShown)
        assertEquals(turn + 1, engine.state.selectionTurn)
        rejected(PlayerSelectedQuestion(alice, QUESTION_IDS[0][1], turn), GameError.StaleSelection::class)
        rejected(QuestionSelected(QUESTION_IDS[0][0]), GameError.QuestionUnavailable::class)
        rejected(PlayerSelectedQuestion(alice, QUESTION_IDS[0][0], turn + 1), GameError.QuestionUnavailable::class)
        assertTrue(engine.process(QuestionSelected(QUESTION_IDS[0][1])).isRight())
        assertTrue(engine.state.buzzes.isEmpty())
        assertTrue(engine.state.failedBuzzPlayerIds.isEmpty())
        assertTrue(engine.state.skipVotePlayerIds.isEmpty())
    }

    @Test fun `concurrent host and phone selection accepts exactly one question`() {
        repeat(30) {
            val engine = choosing()
            val player = engine.state.players.first().id
            val turn = engine.state.selectionTurn
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val commands = listOf(QuestionSelected(QUESTION_IDS[0][0]), PlayerSelectedQuestion(player, QUESTION_IDS[0][1], turn))
                val futures = commands.map { event -> pool.submit<Boolean> { start.await(); engine.process(event).isRight() } }
                start.countDown()
                assertEquals(1, futures.count { it.get(3, TimeUnit.SECONDS) })
                assertEquals(1, engine.state.playedQuestionIds.size)
                assertEquals(GamePhase.RevealingQuestion, engine.phase)
            } finally { pool.shutdownNow() }
        }
    }

    @Test fun `mobile selection follows judging chooser transfer and new round rules`() {
        val engine = choosing()
        val alice = engine.state.players.first().id
        val bob = engine.state.players.last().id
        engine.process(PlayerSelectedQuestion(alice, QUESTION_IDS[0][0], engine.state.selectionTurn))
        engine.process(QuestionRevealed)
        engine.process(PlayerBuzzed(bob))
        engine.process(HostRejected)
        assertEquals(alice, engine.state.activePlayerId)
        engine.process(PlayerBuzzed(alice))
        engine.process(HostAccepted())
        engine.process(AnswerShown)
        engine.process(PlayerSelectedQuestion(alice, QUESTION_IDS[0][1], engine.state.selectionTurn))
        engine.process(QuestionRevealed)
        engine.process(PlayerBuzzed(bob))
        engine.process(HostAccepted())
        assertEquals(bob, engine.state.activePlayerId)
        engine.process(AnswerShown)
        engine.process(SkipRound)
        engine.process(NextRound)
        assertEquals(GamePhase.ChoosingPlayer, engine.phase)
    }
}
