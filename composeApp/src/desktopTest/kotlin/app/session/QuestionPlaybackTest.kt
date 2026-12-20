package app.session

import app.state.QuestionDisplayItem
import com.sick.engine.GameEngine
import com.sick.event.AdjustPlayerScore
import com.sick.event.ConfigureGame
import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting.*
import com.sick.event.HostAccepted
import com.sick.event.HostRejected
import com.sick.event.PauseTimer
import com.sick.event.PlayerBuzzed
import com.sick.event.PlayerJoined
import com.sick.event.PlayerSelectedQuestion
import com.sick.event.QuestionSelected
import com.sick.event.ResumeTimer
import com.sick.event.SelectActivePlayer
import com.sick.event.StartGame
import com.sick.event.SubmitOption
import com.sick.event.SubmitPoint
import com.sick.model.ImagePoint
import app.state.HostControls
import app.state.Panel
import app.state.audienceViews
import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.Package
import com.sick.model.Question
import com.sick.model.Round
import com.sick.model.RoundType
import com.sick.model.Theme
import com.sick.state.GamePhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class QuestionPlaybackTest {

    @Test
    fun `a submitted point stops the clock and is visible only to the host until judgment`() = runTest {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(java.nio.file.Path.of("map.png")))
        val target = Answer.Point(image, 0.5, 0.5, 1.0, 0.1)
        val q = question(image, image).copy(answer = target)
        val game = Game(this, q)
        val engine = game.engine
        fun views() = audienceViews(engine.state, engine.phase, game.playback.view, "", false)
        game.reveal()
        val (a, b) = game.players
        engine.process(PlayerBuzzed(a))
        advanceSeconds(19)
        val point = ImagePoint(0.1, 0.9)
        engine.process(SubmitPoint(a, q.id, engine.state.answerAttempt!!.id, point))
        advanceSeconds(30)
        assertEquals(GamePhase.PlayerAnswering, engine.phase)
        assertNull((views().host.controls as HostControls.Answering).timer)
        val host = views().host.panel as Panel.Question
        assertEquals(listOf(point, null), host.items.map { it.submittedPoint })
        assertEquals(target, host.items.first().point)
        val room = views().sharedDisplay.panel as Panel.Question
        assertNull(room.timer)
        assertTrue(room.items.all { it.point == null && it.submittedPoint == null })
        engine.process(HostRejected)
        engine.process(PlayerBuzzed(b))
        assertTrue((views().host.panel as Panel.Question).items.all { it.submittedPoint == null })
        advanceSeconds(20)
        assertEquals(Verdict.TimedOut, views().sharedDisplay.feedback?.verdict)
        assertEquals(target, (views().sharedDisplay.panel as Panel.Answer).items.single().point)
    }

    @Test
    fun `an option stops the answer clock and a rejection holds the Buzz Window for two seconds`() = runTest {
        val q = question(audio("a")).copy(answer = Answer.Select(listOf(
            Answer.Select.Option("A", "Cat", false), Answer.Select.Option("B", "Dog", true),
        )))
        val game = Game(this, q)
        val engine = game.engine
        fun views() = audienceViews(engine.state, engine.phase, game.playback.view, "", false)
        game.reveal()
        val (alice, bob) = game.players
        engine.process(PlayerBuzzed(alice))
        advanceSeconds(19)
        val controls = views().host.controls as HostControls.Answering
        assertFalse(controls.canJudge)
        assertEquals(1, assertNotNull(controls.timer).seconds)
        assertNull(views().sharedDisplay.feedback)
        assertNull((views().sharedDisplay.panel as Panel.Question).rejectedOptionId)
        engine.process(SubmitOption(alice, q.id, engine.state.answerAttempt!!.id, 0))
        assertEquals(GamePhase.ShowingRejectedOption, engine.phase)
        assertEquals(-100, engine.state.findPlayer(alice)!!.score)
        assertEquals(Verdict.Wrong, views().sharedDisplay.feedback?.verdict)
        assertNull((views().sharedDisplay.panel as Panel.Question).timer)
        assertEquals("A · Cat", views().sharedDisplay.feedback?.choice)
        assertEquals(0, (views().sharedDisplay.panel as Panel.Question).rejectedOptionId)
        assertTrue((views().sharedDisplay.panel as Panel.Question).options!!.none { it.correct })
        assertTrue(game.playback.view.media!!.paused)
        advanceTimeBy(1999)
        assertTrue(engine.process(PlayerBuzzed(bob)).isLeft())
        advanceTimeBy(1)
        runCurrent()
        assertNull(views().sharedDisplay.feedback)
        assertFalse(game.playback.view.media!!.paused)
        assertTrue(engine.process(PlayerBuzzed(bob)).isRight())
        assertFalse((views().host.controls as HostControls.Answering).canJudge)
        assertNull((views().sharedDisplay.panel as Panel.Question).rejectedOptionId)
        advanceSeconds(20)
        assertEquals(Verdict.TimedOut, views().host.feedback?.verdict)
    }

    @Test
    fun `the answer timer gives the last player timeout feedback without delaying the answer`() = runTest {
        val game = Game(this, question())
        game.reveal()
        game.engine.process(PlayerBuzzed(game.players[0]))
        game.engine.process(HostRejected)
        game.engine.process(PlayerBuzzed(game.players[1]))
        advanceSeconds(20)
        assertEquals(GamePhase.ShowingAnswer, game.engine.phase)
        assertEquals(AnswerFeedback(game.engine.state.revision, "Bob", Verdict.TimedOut), game.playback.view.feedback)
        advanceSeconds(4)
        assertEquals(GamePhase.ChoosingQuestion, game.engine.phase)
    }

    @Test
    fun `mobile selection uses normal reveal media timer and audience transitions`() = runTest {
        val question = question(Content.Text("Question"), audio("a"))
        val game = Game(this, question)
        assertTrue(game.engine.process(PlayerSelectedQuestion(game.players[0], question.id, game.engine.state.selectionTurn)).isRight())
        assertEquals(GamePhase.RevealingQuestion, game.engine.phase)
        assertTrue(game.playback.view.items.isEmpty())
        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(GamePhase.RevealingQuestion, game.engine.phase)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(GamePhase.ShowingQuestion, game.engine.phase)
        val (host, shared) = app.state.audienceViews(game.engine.state, game.engine.phase, game.playback.view, "http://test", false)
        val hostQuestion = host.panel as app.state.Panel.Question
        val sharedQuestion = shared.panel as app.state.Panel.Question
        assertEquals(hostQuestion.items, sharedQuestion.items)
        assertEquals(hostQuestion.timer, sharedQuestion.timer)
        assertFalse(hostQuestion.ownsSound)
        assertTrue(sharedQuestion.ownsSound)
        val slot = assertNotNull(game.playback.view.media)
        advanceSeconds(10)
        assertEquals(30, game.engine.state.timerRemaining)
        game.playback.onMediaEnded(slot.generation, slot.index)
        advanceSeconds(1)
        assertEquals(29, game.engine.state.timerRemaining)
        game.engine.process(PlayerBuzzed(game.players[1]))
        game.engine.process(HostAccepted())
        assertEquals(game.players[1], game.engine.state.activePlayerId)
        advanceSeconds(4)
        assertEquals(GamePhase.ChoosingQuestion, game.engine.phase)
    }

    @Test
    fun `question media holds the timer until it ends`() = runTest {
        val game = Game(this, question(audio("a")))
        game.reveal()
        val slot = assertNotNull(game.playback.view.media)
        assertEquals(0, slot.index)

        advanceSeconds(60)
        assertEquals(30, game.engine.state.timerRemaining)

        game.playback.onMediaEnded(slot.generation, 0)
        advanceSeconds(2)
        assertEquals(28, game.engine.state.timerRemaining)
    }

    @Test
    fun `media play one after another and the hold ends after the last`() = runTest {
        val game = Game(this, question(audio("a"), video("b")))
        game.reveal()
        val generation = game.playback.view.media!!.generation

        game.playback.onMediaEnded(generation, 0)
        game.playback.onMediaEnded(generation, 0) // the other window reports the same end
        assertEquals(1, game.playback.view.media?.index)
        advanceSeconds(10)
        assertEquals(30, game.engine.state.timerRemaining)

        game.playback.onMediaEnded(generation, 1)
        advanceSeconds(1)
        assertEquals(29, game.engine.state.timerRemaining)
    }

    @Test
    fun `replay restarts the queue while the timer runs and its end starts nothing`() = runTest {
        val game = Game(this, question(audio("a"), audio("b")))
        game.reveal()
        val first = game.playback.view.media!!.generation
        game.playback.onMediaEnded(first, 0)
        game.playback.onMediaEnded(first, 1)
        assertTrue(game.playback.view.canReplayMedia)

        game.playback.replayMedia()
        val replay = assertNotNull(game.playback.view.media)
        assertEquals(0, replay.index)
        game.playback.onMediaEnded(first, 0) // late duplicate from the first pass
        assertEquals(0, game.playback.view.media?.index)

        advanceSeconds(5)
        game.playback.onMediaEnded(replay.generation, 0)
        game.playback.onMediaEnded(replay.generation, 1)
        advanceSeconds(5)
        assertEquals(20, game.engine.state.timerRemaining)
        assertEquals(GamePhase.ShowingQuestion, game.engine.phase)
    }

    @Test
    fun `skip media ends the hold and starts the timer`() = runTest {
        val game = Game(this, question(audio("a"), audio("b")))
        game.reveal()
        assertTrue(game.playback.view.canSkipMedia)

        game.playback.skipMedia()
        assertNull(game.playback.view.media)
        advanceSeconds(1)
        assertEquals(29, game.engine.state.timerRemaining)
    }

    @Test
    fun `a buzz pauses the media and a wrong answer resumes it with the hold kept`() = runTest {
        val game = Game(this, question(audio("a")))
        game.reveal()

        game.engine.process(PlayerBuzzed(game.players[0]))
        assertEquals(true, game.playback.view.media?.paused)

        game.engine.process(HostRejected)
        assertEquals(GamePhase.ShowingQuestion, game.engine.phase)
        assertEquals(false, game.playback.view.media?.paused)
        advanceSeconds(10)
        assertEquals(30, game.engine.state.timerRemaining)
    }

    @Test
    fun `host pause stops the answer timer and resume continues it`() = runTest {
        val game = Game(this, question())
        game.reveal()
        game.engine.process(PlayerBuzzed(game.players[0]))
        advanceSeconds(5)
        assertEquals(15, game.engine.state.answerTimerRemaining)

        game.engine.process(PauseTimer)
        advanceSeconds(10)
        assertEquals(15, game.engine.state.answerTimerRemaining)

        game.engine.process(ResumeTimer)
        advanceSeconds(2)
        assertEquals(13, game.engine.state.answerTimerRemaining)
    }

    @Test
    fun `a score adjustment during the reveal does not delay it`() = runTest {
        val game = Game(this, question())
        game.select()
        advanceTimeBy(2_000)
        runCurrent()
        game.engine.process(AdjustPlayerScore(game.players[0], 100))

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(GamePhase.ShowingQuestion, game.engine.phase)
    }

    @Test
    fun `answer media replaces the question's content and ends the answer, an answer without media ends after 4 s`() = runTest {
        val withMedia = Game(this, question(answerContents = listOf(video("v"))))
        withMedia.reveal()
        withMedia.engine.process(PlayerBuzzed(withMedia.players[0]))
        withMedia.engine.process(HostAccepted())
        assertEquals(listOf(QuestionDisplayItem.RemoteVideo(URL("http://media.test/v.mp4"))), withMedia.playback.view.items)
        val slot = assertNotNull(withMedia.playback.view.media)
        advanceSeconds(30)
        assertEquals(GamePhase.ShowingAnswer, withMedia.engine.phase)
        withMedia.playback.onMediaEnded(slot.generation, slot.index)
        assertEquals(GamePhase.ChoosingQuestion, withMedia.engine.phase)
        assertTrue(withMedia.playback.view.items.isEmpty())

        val plain = Game(this, question())
        plain.reveal()
        plain.engine.process(PlayerBuzzed(plain.players[0]))
        plain.engine.process(HostAccepted())
        advanceSeconds(4)
        assertEquals(GamePhase.ChoosingQuestion, plain.engine.phase)
    }

    @Test
    fun `a closed playback stops its timers and ignores reports`() = runTest {
        val game = Game(this, question(audio("a")))
        game.reveal()
        val generation = game.playback.view.media!!.generation

        game.playback.close()
        game.playback.onMediaEnded(generation, 0)
        advanceSeconds(10)
        assertEquals(30, game.engine.state.timerRemaining)
        assertFalse(game.playback.view.canReplayMedia)
    }

    @Test fun `custom delays do not consume question time and zero holds advance on the next dispatch`() = runTest {
        val q = question().copy(answer = Answer.Select(listOf(
            Answer.Select.Option("A", "No", false), Answer.Select.Option("B", "Yes", true),
        )))
        val game = Game(this, q, GameSettings(mapOf(
            ANNOUNCEMENT to 1, QUESTION_OFFSET to 2, QUESTION to 2, ANSWER to 1,
            WRONG_OPTION to 0, SHOW_ANSWER to 0,
        )))
        val engine = game.engine
        game.select()
        advanceSeconds(1)
        assertEquals(GamePhase.ShowingQuestion, engine.phase)
        advanceSeconds(2)
        assertEquals(2, engine.state.timerRemaining)
        advanceSeconds(1)
        assertEquals(1, engine.state.timerRemaining)
        val (a, b) = game.players
        engine.process(PlayerBuzzed(a))
        engine.process(SubmitOption(a, q.id, engine.state.answerAttempt!!.id, 0))
        runCurrent()
        assertTrue(engine.process(PlayerBuzzed(b)).isRight())
        advanceSeconds(1)
        assertEquals(GamePhase.ChoosingQuestion, engine.phase)
        assertEquals(listOf(-100, -100), engine.state.players.map { it.score })
    }

    @Test fun `zero announcement and offset open immediately without bypassing media hold`() = runTest {
        val settings = GameSettings(mapOf(ANNOUNCEMENT to 0, QUESTION_OFFSET to 0, QUESTION to 1, SHOW_ANSWER to 2))
        for (q in listOf(question(), question(audio("intro")))) {
            val game = Game(this, q, settings)
            game.select()
            runCurrent()
            assertEquals(GamePhase.ShowingQuestion, game.engine.phase)
            if (q.contents.isNotEmpty()) {
                advanceSeconds(5)
                assertEquals(1, game.engine.state.timerRemaining)
                game.playback.skipMedia()
            }
            advanceSeconds(1)
            assertEquals(GamePhase.ShowingAnswer, game.engine.phase)
            advanceSeconds(2)
            assertEquals(GamePhase.ChoosingQuestion, game.engine.phase)
        }
    }

    private fun TestScope.advanceSeconds(seconds: Int) {
        advanceTimeBy(seconds * 1_000L)
        runCurrent()
    }

    /** Two players in a one-theme pack whose first question is [question]; playback runs on [test]'s virtual time. */
    private class Game(private val test: TestScope, question: Question<*>, settings: GameSettings = GameSettings()) {
        val engine = GameEngine(
            Package(
                name = "p",
                logo = "",
                tags = emptyList(),
                author = "",
                rounds = listOf(
                    Round("R", RoundType.Simple, listOf(Theme("T", listOf(question, question.copy(id = java.util.UUID.randomUUID()))))),
                ),
            ),
        )
        val playback = QuestionPlayback(engine, test.backgroundScope)
        private val questionId = question.id

        init {
            engine.addListener(playback::onTransition)
            engine.process(ConfigureGame(settings))
            engine.process(PlayerJoined("Alice"))
            engine.process(PlayerJoined("Bob"))
            engine.process(StartGame)
            engine.process(SelectActivePlayer(engine.state.players[0].id))
        }

        val players get() = engine.state.players.map { it.id }

        fun select() {
            engine.process(QuestionSelected(questionId))
        }

        /** Selects the question and lets the 3 s reveal pass. */
        fun reveal() {
            select()
            test.advanceTimeBy(3_000)
            test.runCurrent()
        }
    }

    private fun question(vararg contents: Content, answerContents: List<Content> = emptyList()) = Question(
        price = 100,
        type = Question.Type.Simple,
        contents = contents.toList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList(), contents = answerContents),
    )

    private fun audio(name: String) = Content.Media(Content.Type.Audio, Content.Media.Source.Remote(URL("http://media.test/$name.mp3")))
    private fun video(name: String) = Content.Media(Content.Type.Video, Content.Media.Source.Remote(URL("http://media.test/$name.mp4")))
}
