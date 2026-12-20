package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import com.sick.test.minimalPackage
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class AuctionTest {
    private class Room(
        vararg scores: Int,
        price: Int = 500,
        answer: Answer = Answer.Simple(listOf("Yes"), emptyList()),
        extra: Int? = null,
        settings: GameSettings? = null,
    ) {
        val question = Question(price = price, type = Question.Type.Stake,
            contents = listOf(Content.Text("Hidden")), answer = answer)
        val other = extra?.let { Question(price = it, type = Question.Type.Simple, contents = question.contents, answer = answer) }
        private val theme = Theme("Topic", listOfNotNull(question, other))
        val engine = GameEngine(minimalPackage().copy(rounds = listOf(
            Round("Auction", RoundType.Simple, listOf(theme)),
            minimalPackage().rounds.single().copy(type = RoundType.Final),
        )))
        val state get() = engine.state
        val auction get() = checkNotNull(state.auction)
        val turn get() = auction.turnId
        val attempt get() = checkNotNull(state.answerAttempt).id
        fun id(i: Int) = state.players[i].id
        fun play(event: GameEvent) = assertTrue(engine.process(event).isRight(), "$event in ${engine.phase}")
        fun reject(event: GameEvent) {
            val before = engine.snapshot()
            assertTrue(engine.process(event).isLeft(), "$event in ${engine.phase}")
            assertEquals(before, engine.snapshot())
        }
        fun expire() = play(AuctionExpired(turn))
        fun bid(i: Int, amount: Int) = play(AuctionBid(id(i), turn, amount))
        fun pass(i: Int) = play(AuctionPass(id(i), turn))
        fun pause(vararg blocked: GameEvent) {
            play(PauseTimer)
            blocked.forEach(::reject)
            play(ResumeTimer)
        }
        init {
            scores.forEachIndexed { i, score ->
                play(PlayerJoined("Player $i"))
                play(AdjustPlayerScore(id(i), score))
            }
            if (settings != null) play(ConfigureGame(settings))
            play(StartGame)
            play(SelectActivePlayer(id(0)))
            play(PlayerSelectedQuestion(id(0), question.id, state.selectionTurn))
        }
    }

    @Test fun `each bid and tie gets the full configured turn then the winner delay precedes the solo clock`() {
        val settings = GameSettings(mapOf(
            GameTimerSetting.AUCTION_BID to 2, GameTimerSetting.AUCTION_WINNER to 4,
            GameTimerSetting.SOLO_ANSWER to 7, GameTimerSetting.ANNOUNCEMENT to 9,
        ))
        with(Room(600, 900, 900, settings = settings)) {
            assertEquals(2, state.timerRemaining)
            play(AuctionTick(turn))
            bid(0, 500)
            assertEquals(AuctionStage.TIE, auction.stage)
            assertEquals(2, state.timerRemaining)
            play(AuctionTick(turn))
            play(ChooseBidder(id(1), turn))
            assertEquals(2, state.timerRemaining)
            bid(1, 900)
            assertEquals(AuctionStage.WINNER, auction.stage)
            assertEquals(4, state.timerRemaining)
            expire()
            assertEquals(GamePhase.PlayerAnswering, engine.phase)
            assertEquals(7, state.answerTimerRemaining)
            assertEquals(id(1), state.answeringPlayerId)
        }
    }

    @Test fun `zero winner delay opens a held attempt immediately on forced opening or winning bid`() {
        val settings = GameSettings(mapOf(GameTimerSetting.AUCTION_WINNER to 0, GameTimerSetting.SOLO_ANSWER to 6))
        for (winner in 0..1) with(if (winner == 0) Room(0, settings = settings) else Room(0, 900, settings = settings)) {
            if (winner == 1) bid(1, 900)
            assertEquals(GamePhase.PlayerAnswering, engine.phase)
            assertEquals(AuctionStage.ANSWER, auction.stage)
            assertEquals(id(winner), state.answeringPlayerId)
            assertEquals(id(winner), state.activePlayerId)
            assertEquals(6, state.answerTimerRemaining)
            reject(AuctionExpired(turn))
            reject(AnswerTimerExpired(attempt))
            play(QuestionRevealed)
            play(AnswerTimerExpired(attempt))
            assertEquals(if (winner == 0) -500 else 0, state.players[winner].score)
        }
    }

    @Test fun `step uses smallest positive round price and rounds the opening and raises up`() {
        for ((price, step) in listOf(1 to 1, 9 to 1, 10 to 10, 50 to 10, 200 to 100, 500 to 100, 1000 to 1000)) {
            assertEquals(step, Room(1000, price = 2000, extra = price).auction.step)
        }
        assertEquals(100, Room(1000, extra = 0).auction.step)
        with(Room(900, 1100, price = 525)) {
            assertEquals(600, auction.minimum)
            reject(AuctionBid(id(0), turn, 525))
            expire()
            assertEquals(525, auction.bid)
            assertEquals(700, auction.minimum)
            reject(AuctionBid(id(1), turn, 600))
            bid(1, 700)
        }
    }

    @Test fun `negative zero and equal scores force nominal but never all in`() {
        for (score in listOf(-200, 0, 200, 500)) with(Room(score, 500, 800)) {
            assertEquals(500, auction.bid)
            assertFalse(auction.allIn)
            assertEquals(id(2), auction.bidderId)
            bid(2, 600)
            assertEquals(AuctionStage.WINNER, auction.stage)
            assertEquals(id(2), state.activePlayerId)
            assertEquals(800, state.players[2].score)
        }
        with(Room(0)) {
            assertEquals(AuctionStage.WINNER, auction.stage)
            assertEquals(500, auction.bid)
        }
        with(Room(950, 500)) {
            reject(AuctionPass(id(0), turn))
            bid(0, 900)
            assertEquals(AuctionStage.WINNER, auction.stage)
            reject(AuctionBid(id(0), turn, 950))
        }
    }

    @Test fun `ties resolved once and permanent passes preserve the remaining circuit and frozen limits`() {
        with(Room(2000, 1800, 1800, 2100)) {
            assertEquals(30, state.timerRemaining)
            pause(AuctionExpired(turn), AuctionTick(turn))
            val opening = turn
            reject(AuctionPass(id(2), turn))
            reject(AuctionBid(id(2), turn, 500))
            bid(0, 500)
            assertEquals(listOf(id(1), id(2)), auction.tiedIds)
            assertEquals(30, state.timerRemaining)
            reject(ChooseBidder(id(3), turn))
            pause(ChooseBidder(id(1), turn), AuctionExpired(turn))
            play(AdjustPlayerScore(id(2), -1700))
            play(ChooseBidder(id(2), turn))
            assertEquals(1800, auction.maximum)
            bid(2, 600)
            bid(1, 700)
            bid(3, 800)
            assertEquals(id(0), auction.bidderId)
            reject(AuctionBid(id(0), opening, 900))
            reject(AuctionExpired(opening))
            bid(0, 900)
            bid(2, 1000)
            pass(1)
            bid(3, 1100)
            pass(0)
            bid(2, 1200)
            assertEquals(id(3), auction.bidderId)
            expire()
            assertEquals(id(2), state.activePlayerId)
            assertTrue(state.players.all { it.stats.skipVotes == 0 })
            assertEquals(3, auction.history.count { it.amount == null })
            assertEquals(3, state.timerRemaining)
            pause(AuctionExpired(turn))
            expire()
            play(HostRejected)
            assertEquals(-1100, state.players[2].score)
        }
    }

    @Test fun `random tie timeout selects a tied player and gives them a full new turn`() {
        with(Room(600, 900, 900, 1100)) {
            play(AdjustPlayerScore(id(0), 500))
            assertEquals(600, auction.maximum)
            expire()
            val tie = turn
            play(AuctionTick(turn))
            assertEquals(29, state.timerRemaining)
            expire()
            assertTrue(auction.bidderId in listOf(id(1), id(2)))
            assertEquals(30, state.timerRemaining)
            reject(ChooseBidder(id(1), tie))
            val first = auction.bidderId
            expire()
            assertNotEquals(first, auction.bidderId)
            assertEquals(900, auction.maximum)
        }
    }

    @Test fun `only larger all in beats voluntary maximum and equal limits are eliminated`() {
        with(Room(500, 550, 550, 900, 1400)) {
            play(ChooseBidder(id(1), turn))
            assertEquals(550, auction.minimum)
            reject(AuctionBid(id(1), turn, 500))
            reject(AuctionBid(id(1), turn, 600))
            bid(1, 550)
            assertTrue(auction.allIn)
            assertEquals(900, auction.minimum)
            reject(AuctionBid(id(3), turn, 700))
            bid(3, 900)
            assertEquals(1400, auction.minimum)
            pass(4)
            assertEquals(id(3), state.activePlayerId)
            assertEquals(900, auction.bid)
        }
        with(Room(800, 1200)) {
            reject(AuctionBid(id(0), turn, 650))
            bid(0, 800)
            reject(AuctionBid(id(1), turn, 900))
            bid(1, 1200)
            assertEquals(AuctionStage.WINNER, auction.stage)
        }
    }

    @Test fun `late bid at zero cannot overtake expiry and a timed out bidder stays out`() {
        with(Room(900, 1100, 1200)) {
            repeat(30) { play(AuctionTick(turn)) }
            reject(AuctionBid(id(0), turn, 800))
            expire()
            assertEquals(500, auction.bid)
            expire()
            bid(2, 600)
            bid(0, 700)
            assertEquals(id(2), auction.bidderId)
        }
    }

    @Test fun `host phone and deadline race commits exactly once and stale commands miss a new game`() {
        with(Room(900, 1200)) {
            val events = listOf(AuctionBid(id(0), turn, 600), AuctionBid(id(0), turn, 700), AuctionExpired(turn))
            pause(*events.toTypedArray())
            val start = CountDownLatch(1)
            Executors.newFixedThreadPool(3).use { pool ->
                val replies = events.map { event -> pool.submit<Boolean> { start.await(); engine.process(event).isRight() } }
                start.countDown()
                assertEquals(1, replies.count { it.get() })
            }
            assertEquals(1, auction.history.size)
            assertEquals(id(1), auction.bidderId)
            val replacement = Room(900, 1200)
            replacement.reject(AuctionExpired(turn))
        }
    }

    @Test fun `single attempt scores odd bid on actual score without a reaction or second chance`() {
        for ((verdict, delta) in listOf(HostAccepted(ScoreMultiplier.HALF) to 351, HostAccepted() to 701,
            HostAccepted(ScoreMultiplier.DOUBLE) to 1402, HostRejected to -701, null to -701)) {
            with(Room(0, 701, extra = 100)) {
                bid(1, 701)
                expire()
                assertEquals(25, state.answerTimerRemaining)
                assertEquals(id(1), state.answeringPlayerId)
                assertTrue(state.buzzes.isEmpty())
                assertEquals(500, state.currentQuestion?.price)
                reject(PlayerBuzzed(id(0)))
                reject(PlayerSkipped(id(0)))
                reject(HostSkippedAnswer)
                val timeout = AnswerTimerExpired(attempt)
                reject(timeout)
                pause(QuestionRevealed, HostRejected)
                play(QuestionRevealed)
                val oldTick = AnswerTimerTick(attempt)
                pause(oldTick, timeout, HostAccepted())
                reject(oldTick)
                reject(timeout)
                play(AnswerTimerTick(attempt))
                assertEquals(24, state.answerTimerRemaining)
                play(AdjustPlayerScore(id(1), 10))
                play(verdict ?: AnswerTimerExpired(attempt))
                assertEquals(GamePhase.ShowingAnswer, engine.phase)
                assertEquals(701, auction.bid)
                assertEquals(delta, auction.delta)
                assertEquals(711 + delta, state.players[1].score)
                assertEquals(if (delta > 0) 100 else 0, state.players[1].stats.accuracyPercent)
                assertNull(state.players[1].stats.averageReactionMillis)
                reject(timeout)
                reject(HostAccepted())
                reject(SkipQuestion)
                pause(AnswerShown)
                play(AnswerShown)
                assertNull(state.auction)
                assertEquals(id(1), state.activePlayerId)
                play(QuestionSelected(other!!.id))
                play(QuestionRevealed)
                play(PlayerBuzzed(id(0)))
                play(HostAccepted())
                play(AnswerShown)
                assertEquals(GamePhase.RoundEnd, engine.phase)
                play(NextRound)
                assertIs<GamePhase.Final>(engine.phase)
                assertNull(state.auction)
            }
        }
    }

    @Test fun `winner alone can submit options during hold and both outcomes settle at full bid`() {
        val options = Answer.Select(listOf(Answer.Select.Option("A", "Yes", true), Answer.Select.Option("B", "No", false)))
        for (choice in 0..1) with(Room(100, 900, answer = options)) {
            bid(1, 800)
            expire()
            val submit = SubmitOption(id(1), question.id, attempt, choice)
            reject(submit.copy(playerId = id(0)))
            reject(HostRejected)
            reject(HostAccepted())
            pause(submit)
            reject(submit)
            play(submit.copy(attemptId = attempt))
            reject(submit)
            assertEquals(GamePhase.ShowingAnswer, engine.phase)
            assertEquals(if (choice == 0) 800 else -800, auction.delta)
            assertEquals(options.options[choice], state.submittedOption)
        }
    }

    @Test fun `point freezes attempt until judgment and supports all multipliers`() {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("point.jpg")))
        val point = Answer.Point(image, 0.3, 0.4, 1.0, 0.1)
        for ((multiplier, delta) in listOf(ScoreMultiplier.HALF to 351, ScoreMultiplier.FULL to 701, ScoreMultiplier.DOUBLE to 1402)) {
            with(Room(701, 0, answer = point)) {
                bid(0, 701)
                expire()
                val submit = SubmitPoint(id(0), question.id, attempt, ImagePoint(0.2, 0.4))
                reject(submit.copy(playerId = id(1)))
                pause(submit)
                reject(submit)
                play(submit.copy(attemptId = attempt))
                play(QuestionRevealed)
                reject(AnswerTimerExpired(attempt))
                reject(AnswerTimerTick(attempt))
                reject(submit)
                play(HostAccepted(multiplier))
                assertEquals(delta, auction.delta)
                assertEquals(submit.point, state.answerAttempt?.point)
                assertNull(state.answeringPlayerId)
            }
        }
    }

    @Test fun `skipping every unsettled stage retains the right chooser and consumes only the auction`() {
        for (stage in 1..4) with(Room(0, 800, 800)) {
            if (stage >= 2) play(ChooseBidder(id(1), turn))
            if (stage >= 3) bid(1, 800)
            if (stage >= 4) expire()
            play(PauseTimer)
            play(SkipQuestion)
            assertEquals(GamePhase.RoundEnd, engine.phase)
            assertEquals(id(if (stage >= 3) 1 else 0), state.activePlayerId)
            assertNull(state.auction)
            assertNull(state.currentQuestion)
            assertFalse(state.isTimerPaused)
            assertEquals(setOf(question.id), state.playedQuestionIds)
            assertEquals(listOf(0, 800, 800), state.players.map { it.score })
            assertTrue(state.players.all { it.stats == PlayerStats() })
        }
    }
}
