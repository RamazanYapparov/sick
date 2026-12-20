package app.session

import app.state.*
import com.sick.engine.GameEngine
import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import java.nio.file.Path
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AuctionPlaybackTest {
    private val audio = Content.Media(Content.Type.Audio, Content.Media.Source.Local(Path.of("song.mp3")))
    private val video = Content.Media(Content.Type.Video, Content.Media.Source.Local(Path.of("clip.mp4")))
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("map.png")))
    private val plain = Answer.Simple(listOf("Pack solution"), emptyList())

    private class Table(test: TestScope, val question: Question<*>, scores: List<Int>, settings: GameSettings = GameSettings()) {
        val next = Question(price = 200, type = Question.Type.Simple, contents = listOf(Content.Text("Next")), answer = question.answer)
        val engine = GameEngine(Package("Pack", "", emptyList(), "", listOf(
            Round("R", RoundType.Simple, listOf(Theme("Theme", listOf(question, next))))
        )))
        val playback = QuestionPlayback(engine, test.backgroundScope)
        val state get() = engine.state
        val views get() = audienceViews(state, engine.phase, playback.view, "", false)
        val room get() = assertIs<Panel.Auction>(views.sharedDisplay.panel)
        val controls get() = assertIs<HostControls.Auction>(views.host.controls)
        val bidder get() = assertNotNull(controls.bidder)
        val panels get() = views.let { listOf(it.host.panel, it.sharedDisplay.panel) }

        init {
            engine.addListener(playback::onTransition)
            send(ConfigureGame(settings))
            scores.forEachIndexed { i, score ->
                send(PlayerJoined("P$i"))
                if (score != 0) send(AdjustPlayerScore(state.players.last().id, score))
            }
            send(StartGame)
            send(SelectActivePlayer(state.players.first().id))
            send(QuestionSelected(question.id))
        }

        fun send(event: GameEvent) = assertTrue(engine.process(event).isRight(), event::class.simpleName)
        fun bid(amount: Int) = send(AuctionBid(bidder.player.id, controls.turnId, amount))
        fun end(slot: MediaSlot = playback.view.media!!) = playback.onMediaEnded(slot.generation, slot.index)
    }

    private fun TestScope.table(
        vararg media: Content, answer: Answer = plain, scores: List<Int> = listOf(0),
    ) = Table(this, Question(price = 100, type = Question.Type.Stake,
        contents = listOf(Content.Text("Hidden prompt")) + media, answer = answer), scores)

    private fun TestScope.seconds(n: Int) {
        advanceTimeBy(n * 1_000L)
        runCurrent()
    }

    @Test fun `instant forced win still starts media and waits to spend solo answer time`() = runTest {
        val t = Table(this, specialQuestion(Question.Type.Stake, plain, audio), listOf(0), GameSettings(mapOf(
            GameTimerSetting.AUCTION_WINNER to 0, GameTimerSetting.SOLO_ANSWER to 2,
        )))
        assertEquals(GamePhase.PlayerAnswering, t.engine.phase)
        assertTrue(t.playback.view.mediaHold)
        seconds(5)
        assertEquals(2, t.state.answerTimerRemaining)
        t.end()
        seconds(2)
        assertEquals(GamePhase.ShowingAnswer, t.engine.phase)
        assertEquals(-300, t.state.players.single().score)
    }

    @Test fun `each auction turn and tie gets a fresh pausable clock then a direct 25 second attempt`() = runTest {
        val t = table(scores = listOf(900, 1000, 1000))
        fun elapse(stage: AuctionStage, duration: Int) {
            val turn = t.controls.turnId
            assertEquals(stage, t.room.stage)
            assertEquals(TimerView(duration, false), t.room.timer)
            seconds(1)
            t.send(PauseTimer)
            seconds(40)
            assertEquals(TimerView(duration - 1, true), t.room.timer)
            t.send(ResumeTimer)
            seconds(duration - 2)
            assertEquals(1, t.controls.timer.seconds)
            assertEquals(turn, t.controls.turnId)
            seconds(1)
        }
        assertFalse(t.bidder.canPass)
        elapse(AuctionStage.BIDDING, 30)
        assertEquals(100, t.room.bid)
        val tied = t.controls.tied.map { it.id }.toSet()
        assertEquals(t.state.players.drop(1).map { it.id }.toSet(), tied)
        elapse(AuctionStage.TIE, 30)
        val first = t.bidder.player.id
        assertTrue(first in tied)
        elapse(AuctionStage.BIDDING, 30)
        assertEquals((tied - first).single(), t.bidder.player.id)
        elapse(AuctionStage.BIDDING, 30)
        elapse(AuctionStage.WINNER, 3)
        val controls = assertIs<HostControls.Answering>(t.views.host.controls)
        assertTrue(controls.canJudge)
        assertNotNull(controls.auction)
        assertEquals(TimerView(25, false), controls.timer)
        seconds(24)
        t.send(PauseTimer)
        seconds(40)
        assertEquals(1, t.state.answerTimerRemaining)
        t.send(ResumeTimer)
        seconds(1)
        assertEquals(Verdict.TimedOut, t.views.sharedDisplay.feedback?.verdict)
        t.panels.forEach { assertEquals(AuctionResult("P0", 100, -100, false), assertIs<Panel.Answer>(it).result) }
        seconds(3)
        t.send(PauseTimer)
        seconds(40)
        assertTrue(assertIs<Panel.Answer>(t.views.sharedDisplay.panel).result!!.paused)
        t.send(ResumeTimer)
        seconds(1)
        assertEquals(GamePhase.ChoosingQuestion, t.engine.phase)
        assertEquals(800, t.views.host.players.single { it.isChooser }.score)
    }

    @Test fun `no preview or playback until the winner announcement ends and history is public but bounded`() = runTest {
        val t = table(audio, answer = plain.copy(contents = listOf(image)), scores = listOf(950, 1050, 1050))
        fun hidden() {
            val views = t.views
            assertIs<Panel.Auction>(views.host.panel)
            assertIs<Panel.Auction>(views.sharedDisplay.panel)
            assertNull(views.host.answerSummary)
            assertTrue(views.host.answerImages.isEmpty())
            assertTrue(t.playback.view.items.isEmpty())
            assertNull(t.playback.view.media)
        }
        hidden()
        val opening = t.bidder
        assertEquals(200, opening.higher(100))
        assertEquals(900, opening.lower(950))
        assertNull(opening.higher(900))
        assertFalse(opening.accepts(850))
        assertTrue(opening.accepts(950))
        t.bid(100)
        hidden()
        t.send(ChooseBidder(t.state.players.last().id, t.controls.turnId))
        t.bid(200)
        t.bid(300)
        t.bid(400)
        hidden()
        val full = assertIs<Panel.Auction>(t.views.host.panel)
        assertEquals(listOf(400, 300, 200, 100), full.history.map { it.amount })
        assertEquals(full.history.take(3), t.room.history)
        assertEquals("P2", t.room.bidder)
        assertEquals("P0", t.room.leader)
        t.bid(1050)
        assertTrue(t.room.allIn)
        seconds(2)
        hidden()
        seconds(1)
        val host = assertIs<Panel.Question>(t.views.host.panel)
        val display = assertIs<Panel.Question>(t.views.sharedDisplay.panel)
        assertEquals("P2", display.winner)
        assertEquals(1050, display.price)
        assertEquals(host.items, display.items)
        assertFalse(host.ownsSound)
        assertTrue(display.ownsSound)
        assertEquals(TimerView(25, false, mediaHold = true), display.timer)
        assertEquals(1, t.views.host.answerImages.size)
        val old = assertNotNull(t.playback.view.media)
        t.send(HostAccepted(ScoreMultiplier.DOUBLE))
        t.end(old)
        t.panels.forEach { assertEquals(AuctionResult("P2", 1050, 2100, false), assertIs<Panel.Answer>(it).result) }
    }

    @Test fun `proxy limits and the remaining turn survive score edits after an off-step All in`() = runTest {
        val t = table(scores = listOf(550, 975))
        t.bid(550)
        seconds(17)
        val turn = t.controls.turnId
        t.send(AdjustPlayerScore(t.bidder.player.id, -900))
        assertEquals(turn, t.controls.turnId)
        assertEquals(13, t.room.timer.seconds)
        val bid = t.bidder
        assertTrue(bid.allInOnly)
        assertTrue(bid.canPass)
        assertEquals(975, bid.minimum)
        assertNull(bid.lower(bid.maximum))
        assertFalse(bid.accepts(800))
        assertTrue(bid.accepts(975))
        seconds(13)
        assertEquals(AuctionStage.WINNER, t.room.stage)
        assertEquals("P0", t.room.leader)
    }

    @Test fun `a media failure queued while paused is consumed on resume and replay spends answer time`() = runTest {
        val t = table(audio, video)
        seconds(3)
        val first = assertNotNull(t.playback.view.media)
        assertFalse(first.paused)
        t.send(PauseTimer)
        t.end(first)
        seconds(30)
        assertEquals(first.copy(paused = true), t.playback.view.media)
        t.send(ResumeTimer)
        assertEquals(1, t.playback.view.media?.index)
        seconds(30)
        assertEquals(25, t.state.answerTimerRemaining)
        t.end()
        seconds(1)
        assertTrue(t.playback.view.canReplayMedia)
        t.playback.replayMedia()
        t.end(first)
        assertEquals(0, t.playback.view.media?.index)
        seconds(4)
        t.playback.skipMedia()
        assertEquals(20, t.state.answerTimerRemaining)
        assertNull(t.playback.view.media)
        seconds(20)
        assertEquals(Verdict.TimedOut, t.views.host.feedback?.verdict)
    }

    @Test fun `point during first playback stops the clock and paused result media cannot advance the board`() = runTest {
        val target = Answer.Point(image, 0.5, 0.5, 1.0, 0.1)
        val t = table(image, audio, answer = target)
        seconds(3)
        val point = ImagePoint(0.48, 0.51)
        t.send(SubmitPoint(t.state.players.single().id, t.question.id, t.state.answerAttempt!!.id, point))
        t.playback.skipMedia()
        t.send(PauseTimer)
        t.send(ResumeTimer)
        seconds(35)
        assertNull(assertIs<HostControls.Answering>(t.views.host.controls).timer)
        assertNull(assertIs<Panel.Question>(t.views.sharedDisplay.panel).items[1].submittedPoint)
        assertEquals(point, assertIs<Panel.Question>(t.views.host.panel).items[1].submittedPoint)
        t.send(HostAccepted(ScoreMultiplier.HALF))
        t.panels.forEach {
            val answer = assertIs<Panel.Answer>(it)
            assertEquals(point, answer.items.single().submittedPoint)
            assertEquals(50, answer.result?.delta)
        }

        val spoken = table(audio, answer = plain.copy(contents = listOf(video)))
        seconds(3)
        spoken.playback.skipMedia()
        seconds(1)
        assertEquals(24, spoken.state.answerTimerRemaining)
        spoken.send(HostRejected)
        spoken.send(PauseTimer)
        spoken.end()
        seconds(30)
        assertEquals(GamePhase.ShowingAnswer, spoken.engine.phase)
        spoken.send(ResumeTimer)
        runCurrent()
        assertEquals(GamePhase.ChoosingQuestion, spoken.engine.phase)
    }

    @Test fun `skip and reset invalidate old timers and callbacks on both sides of the win`() = runTest {
        for (elapsed in listOf(1, 3, 6)) {
            val t = table(audio, scores = listOf(0, 500))
            seconds(elapsed.coerceAtMost(3))
            if (elapsed >= 3) t.bid(500)
            if (elapsed == 6) seconds(3)
            val slot = t.playback.view.media
            t.send(PauseTimer)
            t.send(SkipQuestion)
            assertEquals(if (elapsed == 1) "P0" else "P1", t.views.host.players.single { it.isChooser }.name)
            assertEquals(listOf(0, 500), t.views.host.players.map { it.score })
            t.send(QuestionSelected(t.next.id))
            slot?.let { t.end(it) }
            seconds(2)
            assertIs<Panel.Revealing>(t.views.sharedDisplay.panel)
            seconds(1)
            assertNull(assertIs<Panel.Question>(t.views.sharedDisplay.panel).winner)
            assertIs<HostControls.Question>(t.views.host.controls)
        }
        val closed = table()
        closed.playback.close()
        seconds(60)
        assertEquals(AuctionStage.WINNER, closed.state.auction?.stage)
    }
}
