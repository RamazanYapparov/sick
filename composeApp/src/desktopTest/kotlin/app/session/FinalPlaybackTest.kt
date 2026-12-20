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
class FinalPlaybackTest {
    private val audio = Content.Media(Content.Type.Audio, Content.Media.Source.Local(Path.of("song.mp3")))
    private val video = Content.Media(Content.Type.Video, Content.Media.Source.Local(Path.of("clip.mp4")))
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("map.png")))
    private val plain = Answer.Simple(listOf("Pack solution"), emptyList())

    private class Table(test: TestScope, question: Question<*>, count: Int, scores: List<Int>) {
        val engine = GameEngine(Package("Pack", "", emptyList(), "", listOf(
            Round("Final", RoundType.Final, List(count) { Theme("Repeated", listOf(question)) })
        )))
        val playback = QuestionPlayback(engine, test.backgroundScope)
        val f get() = engine.state.finalRound!!
        val views get() = audienceViews(engine.state, engine.phase, playback.view, "", false)
        val controls get() = assertIs<HostControls.Final>(views.host.controls)
        val panels get() = views.let { listOf(it.host.panel, it.sharedDisplay.panel) }

        init {
            engine.addListener(playback::onTransition)
            scores.forEachIndexed { i, score ->
                send(PlayerJoined("P$i"))
                send(AdjustPlayerScore(engine.state.players.last().id, score))
            }
            send(StartGame)
        }

        fun send(event: GameEvent) = assertTrue(engine.process(event).isRight(), event::class.simpleName)
        fun pause() = send(PauseFinal(f.step, true))
        fun resume() = send(PauseFinal(f.step, false))
        fun endTrack() = playback.view.media!!.let { playback.onMediaEnded(it.generation, it.index) }
        fun write(i: Int, text: String, submit: Boolean = false) {
            val id = f.roster[i]
            send(WriteFinalAnswer(f.step, id, (f.answers[id]?.version ?: 0) + 1, text, submit))
        }
    }

    private fun TestScope.table(
        vararg media: Content, answer: Answer = plain, themes: Int = 1, scores: List<Int> = listOf(0),
    ) = Table(this, Question(price = 10, type = Question.Type.Simple,
        contents = listOf(Content.Text("Prompt")) + media, answer = answer), themes, scores)

    private fun TestScope.seconds(n: Int) {
        advanceTimeBy(n * 1000L)
        runCurrent()
    }

    @Test fun `each clock waits for a resolved turn and resumes independently with no regular offsets`() = runTest {
        val t = table(themes = 3, scores = listOf(5, 5))
        seconds(50)
        assertEquals(0, t.f.seconds)
        t.send(PickRemover(t.f.step, t.f.roster.first()))
        for ((phase, duration) in listOf(
            GamePhase.FinalThemeElimination to 30, GamePhase.FinalThemeElimination to 30,
            GamePhase.FinalBetting to 30, GamePhase.RevealingFinalQuestion to 3, GamePhase.FinalAnswering to 45,
        )) {
            assertEquals(phase, t.engine.phase)
            assertEquals(duration, t.f.seconds)
            seconds(1)
            t.pause()
            seconds(50)
            assertEquals(duration - 1, t.f.seconds)
            t.resume()
            seconds(duration - 2)
            assertEquals(1, t.f.seconds)
            seconds(1)
        }
        assertEquals(GamePhase.FinalReview, t.engine.phase)
        assertTrue(t.f.stakes.values.all { it == 1 })
    }

    @Test fun `media failure hold pause repeated drafts and replay leave the full 45 seconds after hold`() = runTest {
        val t = table(audio, video)
        seconds(3)
        t.write(0, "during hold")
        seconds(50)
        assertEquals(45, t.f.seconds)
        t.endTrack()
        val slot = t.playback.view.media!!
        assertEquals(1, slot.index)
        t.pause()
        assertTrue(t.playback.view.media!!.paused)
        t.resume()
        t.write(0, "second")
        assertEquals(slot, t.playback.view.media)
        t.endTrack()
        seconds(3)
        t.playback.replayMedia()
        val replay = t.playback.view.media
        repeat(10) {
            advanceTimeBy(500)
            t.write(0, "draft $it")
        }
        runCurrent()
        assertEquals(replay, t.playback.view.media)
        assertEquals(37, t.f.seconds)
        seconds(37)
        assertEquals(GamePhase.FinalReview, t.engine.phase)
        assertNull(t.playback.view.media)
        assertTrue(t.playback.view.items.isEmpty())
        assertEquals("draft 9", t.f.answers.values.single().text)
    }

    @Test fun `early submit during hold stops media and answer media never advances the round`() = runTest {
        val t = table(audio, answer = plain.copy(contents = listOf(video)))
        seconds(3)
        val old = t.playback.view.media!!
        t.write(0, "lock", submit = true)
        assertNull(t.playback.view.media)
        seconds(1)
        t.send(JudgeFinalAnswer(t.f.step, true))
        t.send(AdvanceReview(t.f.step))
        val answer = t.playback.view.media!!
        t.playback.onMediaEnded(old.generation, old.index)
        assertEquals(answer, t.playback.view.media)
        t.pause()
        assertTrue(t.playback.view.media!!.paused)
        t.resume()
        t.endTrack()
        seconds(90)
        assertEquals(GamePhase.ShowingFinalAnswer, t.engine.phase)
        assertFalse(assertIs<Panel.Answer>(t.views.host.panel).ownsSound)
        assertTrue(assertIs<Panel.Answer>(t.views.sharedDisplay.panel).ownsSound)
        t.send(EndFinal(t.f.step))
        assertEquals(GamePhase.RoundEnd, t.engine.phase)
        t.panels.forEach { assertIs<Panel.FinalStandings>(it) }
        t.send(NextRound)
        assertEquals(GamePhase.GameOver, t.engine.phase)
    }

    @Test fun `skip media releases hold and reset retires both clock and native callbacks`() = runTest {
        val t = table(audio)
        seconds(3)
        val slot = t.playback.view.media!!
        t.playback.skipMedia()
        seconds(1)
        assertEquals(44, t.f.seconds)
        t.playback.close()
        val replacement = table(audio)
        seconds(3)
        replacement.playback.onMediaEnded(slot.generation, slot.index)
        seconds(60)
        assertEquals(44, t.f.seconds)
        assertEquals(45, replacement.f.seconds)
    }

    @Test fun `desktop audiences receive readiness and only the current revealed text then the stake`() = runTest {
        val t = table(scores = listOf(1000, 1000))
        t.send(ConfirmStake(t.f.step, t.f.roster.first(), 783))
        assertNull(t.views.host.answerSummary)
        assertFalse(t.views.toString().contains("Prompt"))
        assertEquals(QuestionRole.Ready, t.views.host.players.first().role)
        t.send(CloseBetting(t.f.step))
        assertNull(t.views.host.answerSummary)
        seconds(3)
        t.write(0, "private A")
        t.write(1, "private B", submit = true)
        assertFalse(t.views.toString().contains("private"))
        assertTrue(t.views.host.answerSummary!!.single().contains("Pack solution"))
        assertFalse(t.views.sharedDisplay.toString().contains("Pack solution"))
        for (players in listOf(t.views.host.players, t.views.sharedDisplay.players)) {
            assertEquals(listOf(null, QuestionRole.Ready), players.map { it.role })
        }
        t.send(CloseAnswers(t.f.step))
        fun checkReview(name: String, text: String?, stake: Int? = null, delta: Int? = null) {
            for (panel in t.panels) assertEquals(Panel.FinalReview(name, text, stake, delta), panel)
        }
        checkReview("P0", null)
        assertFalse(t.views.toString().contains("private"))
        assertNull(t.controls.judgment)
        assertIs<PauseFinal>(t.controls.actions.single().event)
        advanceTimeBy(500)
        t.send(AdjustPlayerScore(t.f.reviewing, 10))
        advanceTimeBy(499)
        runCurrent()
        checkReview("P0", null)
        advanceTimeBy(1)
        runCurrent()
        checkReview("P0", "private A")
        assertFalse(t.views.toString().contains("private B"))
        t.send(assertNotNull(t.controls.judgment).accept(ScoreMultiplier.HALF))
        seconds(10)
        checkReview("P0", "private A", 783, 392)
        t.send(AdvanceReview(t.f.step))
        checkReview("P1", null)
        t.pause()
        seconds(5)
        checkReview("P1", null)
        t.resume()
        seconds(1)
        checkReview("P1", "private B")
        t.send(assertNotNull(t.controls.judgment).reject())
        checkReview("P1", "private B", 1, -1)
        t.send(AdvanceReview(t.f.step))
        seconds(10)
        t.panels.forEach { assertEquals(plain, assertIs<Panel.Answer>(it).answer) }
    }

    @Test fun `closing playback during the introduction cancels the reveal`() = runTest {
        val t = table()
        seconds(3)
        t.send(CloseAnswers(t.f.step))
        advanceTimeBy(999)
        t.playback.close()
        seconds(5)
        assertEquals(ReviewStage.Name, t.f.stage)
        assertEquals(0, t.engine.state.players.single().stats.wrong)
    }

    @Test fun `option review automatically settles only the currently revealed choice`() = runTest {
        val t = table(answer = Answer.Select(listOf(
            Answer.Select.Option("A", "Cat", false), Answer.Select.Option("B", "Dog", true)
        )), scores = listOf(0, 0, 0))
        seconds(3)
        val q = t.engine.state.currentQuestion!!.id
        val (alice, bob) = t.f.roster
        t.send(SubmitFinalOption(t.f.step, alice, 1, q, 1))
        seconds(10)
        assertEquals(35, t.f.seconds)
        assertEquals(QuestionRole.Ready, t.views.sharedDisplay.players.first().role)
        assertFalse(t.views.toString().contains("B · Dog"))
        t.send(SubmitFinalOption(t.f.step, bob, 1, q, 0))
        seconds(35)
        t.panels.forEach { assertEquals(Panel.FinalReview("P0", null, null, null), it) }
        assertTrue(t.engine.state.players.all { it.score == 0 })
        seconds(1)
        t.panels.forEach { assertEquals(Panel.FinalReview("P0", "B · Dog", 1, 1), it) }
        assertNull(t.controls.judgment)
        assertEquals(listOf(1, 0, 0), t.engine.state.players.map { it.score })
        t.send(AdvanceReview(t.f.step))
        seconds(1)
        t.panels.forEach { assertEquals(Panel.FinalReview("P1", "A · Cat", 1, -1), it) }
        assertNull(t.controls.judgment)
        t.send(AdvanceReview(t.f.step))
        seconds(1)
        t.panels.forEach { assertEquals(Panel.FinalReview("P2", "Нет ответа", 1, -1), it) }
        assertNull(t.controls.judgment)
    }

    @Test fun `private points reveal one at a time and the target follows the last outcome`() = runTest {
        val target = Answer.Point(image, 0.5, 0.5, 1.0, 0.1)
        val t = table(image, answer = target, scores = listOf(0, 0, 0))
        seconds(3)
        val q = t.engine.state.currentQuestion!!.id
        val points = listOf(ImagePoint(0.125, 0.25), ImagePoint(0.75, 0.875))
        points.forEachIndexed { i, point ->
            t.send(SubmitFinalPoint(t.f.step, t.f.roster[i], 1, q, point))
            seconds(2)
            assertEquals(QuestionRole.Ready, t.views.sharedDisplay.players[i].role)
            assertTrue(t.panels.all { (it as Panel.Question).items.none { item -> item.submittedPoint != null } })
        }
        assertEquals(41, t.f.seconds)
        seconds(41)
        for ((index, point) in points.withIndex()) {
            t.panels.forEach { assertEquals(Panel.FinalReview("P$index", null, null, null), it) }
            seconds(1)
            fun checkPoint() {
                val host = assertIs<Panel.FinalReview>(t.views.host.panel)
                val room = assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel)
                assertEquals(point, host.image!!.submittedPoint)
                assertEquals(target, host.image.point)
                assertEquals(host.image.copy(point = null), room.image)
            }
            checkPoint()
            assertNull((t.views.host.panel as Panel.FinalReview).stake)
            val judge = assertNotNull(t.controls.judgment)
            t.send(if (index == 0) judge.accept(ScoreMultiplier.DOUBLE) else judge.reject())
            checkPoint()
            assertEquals(1, (t.views.sharedDisplay.panel as Panel.FinalReview).stake)
            t.send(AdvanceReview(t.f.step))
        }
        seconds(1)
        t.panels.forEach { assertEquals(Panel.FinalReview("P2", "Нет ответа", 1, -1), it) }
        assertEquals(listOf(2, -1, -1), t.engine.state.players.map { it.score })
        t.send(AdvanceReview(t.f.step))
        t.panels.forEach { assertEquals(target, assertIs<Panel.Answer>(it).items.single().point) }
    }

    @Test fun `point and correct option stay hidden until after a missing answer settles`() = runTest {
        val point = Answer.Point(image, 0.1, 0.5, 1.0, 0.2)
        val options = Answer.Select(listOf(Answer.Select.Option("A", "Right", true)))
        for (answer in listOf(point, options)) {
            val t = table(image, answer = answer)
            seconds(3)
            val host = assertIs<Panel.Question>(t.views.host.panel)
            val room = assertIs<Panel.Question>(t.views.sharedDisplay.panel)
            assertNull(room.items.last().point)
            assertTrue(room.options.orEmpty().none { it.correct })
            if (answer == point) assertEquals(point, host.items.last().point)
            else assertTrue(host.options!!.single().correct)
            t.send(CloseAnswers(t.f.step))
            t.panels.forEach { assertEquals(Panel.FinalReview("P0", null, null, null), it) }
            assertEquals(0, t.engine.state.players.single().score)
            seconds(1)
            t.panels.forEach { assertEquals(Panel.FinalReview("P0", "Нет ответа", 1, -1), it) }
            assertNull(t.controls.judgment)
            t.send(AdvanceReview(t.f.step))
            t.panels.forEach { assertEquals(answer, assertIs<Panel.Answer>(it).answer) }
        }
    }
}
