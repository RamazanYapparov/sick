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

internal val specialAudio = Content.Media(Content.Type.Audio, Content.Media.Source.Local(Path.of("song.mp3")))
internal val specialVideo = Content.Media(Content.Type.Video, Content.Media.Source.Local(Path.of("clip.mp4")))
internal val specialImage = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("map.png")))
internal val specialAnswer = Answer.Simple(listOf("Private solution"), emptyList())
internal fun specialQuestion(type: Question.Type, answer: Answer = specialAnswer, vararg media: Content) =
    Question(price = 300, type = type, contents = listOf(Content.Text("Private prompt")) + media, answer = answer)

internal class SpecialTable(
    test: TestScope, val questions: List<Question<*>>, scores: List<Int> = listOf(0),
    withFinal: Boolean = false, includeOrdinary: Boolean = true,
) {
    val ordinary = specialQuestion(Question.Type.Simple)
    val finalQuestion = specialQuestion(Question.Type.Simple)
    val engine = GameEngine(Package("Pack", "", emptyList(), "", listOf(
        Round("Regular", RoundType.Simple, listOf(Theme("Board theme", questions + if (includeOrdinary) listOf(ordinary) else emptyList())))
    ) + if (withFinal) listOf(Round("Final", RoundType.Final, listOf(Theme("Final theme", listOf(finalQuestion))))) else emptyList()))
    val playback = QuestionPlayback(engine, test.backgroundScope)
    val state get() = engine.state
    val views get() = audienceViews(state, engine.phase, playback.view, "", false)
    val panels get() = listOf(views.host.panel, views.sharedDisplay.panel)
    val controls get() = assertIs<HostControls.Final>(views.host.controls)
    val g get() = assertNotNull(state.groupQuestion)
    val d get() = assertNotNull(state.directQuestion)
    val s get() = assertNotNull(state.secretQuestion)
    val ids get() = state.players.map { it.id }
    init {
        engine.addListener(playback::onTransition)
        scores.forEachIndexed { index, score ->
            send(PlayerJoined("P$index"))
            if (score != 0) send(AdjustPlayerScore(ids.last(), score))
        }
        send(StartGame)
        send(SelectActivePlayer(state.players.minBy { it.score }.id))
        select(questions.first())
    }
    fun send(event: GameEvent) = assertTrue(engine.process(event).isRight(), event.toString())
    fun reject(event: GameEvent) = assertTrue(engine.process(event).isLeft(), event.toString())
    fun select(question: Question<*>) = send(QuestionSelected(question.id))
    fun end(slot: MediaSlot = assertNotNull(playback.view.media)) = playback.onMediaEnded(slot.generation, slot.index)
    fun write(index: Int, text: String, submit: Boolean = false) {
        val id = ids[index]
        send(WriteFinalAnswer(g.step, id, (g.answers[id]?.version ?: 0) + 1, text, submit))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SpecialPlaybackTest {
    private fun TestScope.seconds(n: Int) { advanceTimeBy(n * 1000L); runCurrent() }

    @Test fun `no risk announcement and attempt pause independently with no buzz or second attempt`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk)), listOf(-10))
        assertEquals(GamePhase.RevealingDirectQuestion, t.engine.phase)
        assertEquals(300, t.state.currentQuestion!!.price)
        seconds(1)
        val old = t.d.step
        t.send(PauseTimer)
        seconds(30)
        assertEquals(2, t.d.seconds)
        t.reject(DirectTick(old, 2))
        t.send(ResumeTimer)
        seconds(2)
        assertEquals(GamePhase.DirectAnswering, t.engine.phase)
        assertEquals(25, t.state.answerTimerRemaining)
        t.reject(PlayerBuzzed(t.ids.single()))
        t.reject(HostSkippedAnswer)
        seconds(24)
        val attempt = t.state.answerAttempt!!.id
        t.send(PauseTimer)
        seconds(30)
        t.send(ResumeTimer)
        t.reject(AnswerTimerExpired(attempt))
        seconds(1)
        assertEquals(GamePhase.ShowingDirectResult, t.engine.phase)
        assertEquals(-10, t.state.players.single().score)
        assertEquals(1, t.state.players.single().stats.wrong)
        assertEquals(Verdict.TimedOut, t.views.sharedDisplay.feedback!!.verdict)
        t.panels.forEach { assertEquals(0, assertIs<Panel.Answer>(it).result!!.delta) }
        t.send(PauseTimer)
        seconds(30)
        assertEquals(GamePhase.ShowingDirectResult, t.engine.phase)
        t.send(ResumeTimer)
        seconds(4)
        assertEquals(GamePhase.ChoosingQuestion, t.engine.phase)
        assertEquals(t.ids.single(), t.state.activePlayerId)
    }

    @Test fun `no risk effective award uses host multipliers while options settle at full award`() = runTest {
        for ((multiplier, award) in listOf(ScoreMultiplier.HALF to 300, ScoreMultiplier.FULL to 600, ScoreMultiplier.DOUBLE to 1200)) {
            val t = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk)))
            seconds(3)
            val verdict = DirectVerdict(t.d.step, true, multiplier)
            t.send(verdict)
            t.reject(verdict)
            assertEquals(award, t.state.players.single().score)
            assertEquals(1, t.state.players.single().stats.correct)
            t.panels.forEach {
                val result = assertIs<Panel.Answer>(it).result!!
                assertEquals(600, result.bid)
                assertEquals(award, result.delta)
            }
        }
        val options = Answer.Select(listOf(Answer.Select.Option("A", "Wrong", false), Answer.Select.Option("B", "Right", true)))
        for (option in 0..1) {
            val question = specialQuestion(Question.Type.NoRisk, options)
            val t = SpecialTable(this, listOf(question))
            seconds(3)
            t.send(SubmitOption(t.ids.single(), question.id, t.state.answerAttempt!!.id, option))
            assertEquals(if (option == 1) 600 else 0, t.state.players.single().score)
            assertEquals(if (option == 1) Verdict.Correct else Verdict.Wrong, t.views.sharedDisplay.feedback!!.verdict)
            assertEquals(1, t.state.players.single().stats.let { it.correct + it.wrong })
        }
    }

    @Test fun `direct media hold accepts input pauses native completions and replay spends answer time`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk, specialAnswer, specialAudio, specialVideo)))
        seconds(3)
        val first = t.playback.view.media!!
        seconds(40)
        assertEquals(25, t.state.answerTimerRemaining)
        t.send(PauseTimer)
        t.end(first)
        assertEquals(first.copy(paused = true), t.playback.view.media)
        t.send(ResumeTimer)
        assertEquals(1, t.playback.view.media!!.index)
        t.end()
        seconds(1)
        assertEquals(24, t.state.answerTimerRemaining)
        t.playback.replayMedia()
        val replay = t.playback.view.media
        t.end(first)
        assertEquals(replay, t.playback.view.media)
        seconds(4)
        assertEquals(20, t.state.answerTimerRemaining)
        t.playback.skipMedia()
        t.send(DirectVerdict(t.d.step, false))
        assertEquals(0, t.state.players.single().score)
    }

    @Test fun `point during first hold stops clock and paused answer media cannot advance the result`() = runTest {
        val target = Answer.Point(specialImage, 0.5, 0.5, 1.0, 0.1)
        val question = specialQuestion(Question.Type.NoRisk, target, specialImage, specialAudio)
        val t = SpecialTable(this, listOf(question))
        seconds(3)
        val point = ImagePoint(0.4, 0.6)
        t.send(SubmitPoint(t.ids.single(), question.id, t.state.answerAttempt!!.id, point))
        val slot = t.playback.view.media!!
        t.send(PauseTimer)
        t.end(slot)
        seconds(40)
        t.send(ResumeTimer)
        runCurrent()
        seconds(40)
        assertEquals(GamePhase.DirectAnswering, t.engine.phase)
        assertNull(assertIs<Panel.Question>(t.views.sharedDisplay.panel).timer)
        assertNull(assertIs<Panel.Question>(t.views.sharedDisplay.panel).items.first { it.item is QuestionDisplayItem.Image }.submittedPoint)
        t.send(DirectVerdict(t.d.step, true))
        assertEquals(point, assertIs<Panel.Answer>(t.views.sharedDisplay.panel).items.single().submittedPoint)

        val spoken = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk,
            specialAnswer.copy(contents = listOf(specialVideo)), specialAudio)))
        seconds(3)
        spoken.send(DirectVerdict(spoken.d.step, true))
        spoken.send(PauseTimer)
        spoken.end()
        seconds(20)
        spoken.send(ResumeTimer)
        runCurrent()
        assertEquals(GamePhase.ChoosingQuestion, spoken.engine.phase)
    }

    @Test fun `skip announcement or hold and replacement invalidate native callbacks and clocks`() = runTest {
        for (elapsed in listOf(1, 3)) {
            val t = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk, specialAnswer, specialAudio)))
            seconds(elapsed)
            val oldStep = t.d.step
            val slot = t.playback.view.media
            t.send(SkipQuestion)
            t.reject(DirectTick(oldStep, 1))
            slot?.let(t::end)
            t.select(t.ordinary)
            seconds(3)
            assertEquals(GamePhase.ShowingQuestion, t.engine.phase)
            assertNull(t.state.directQuestion)
            assertTrue(t.state.players.single().stats.let { it.correct == 0 && it.wrong == 0 })
            t.send(PlayerBuzzed(t.ids.single()))
            t.send(HostAccepted())
            seconds(4)
            assertEquals(GamePhase.RoundEnd, t.engine.phase)
        }
        val old = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk, specialAnswer, specialAudio)))
        seconds(3)
        val slot = old.playback.view.media!!
        old.playback.close()
        val replacement = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk, specialAnswer, specialAudio)))
        seconds(3)
        replacement.end(slot)
        seconds(30)
        assertEquals(25, replacement.state.answerTimerRemaining)
        assertEquals(25, old.state.answerTimerRemaining)
    }

    @Test fun `secret assignment and price have separate thirty second step clocks with first decision winning`() = runTest {
        val type = Question.Type.Secret("Secret theme", true, Question.Type.Secret.PricingRule(150, 450, 100))
        val t = SpecialTable(this, listOf(specialQuestion(type)), listOf(0, 0, 0))
        seconds(1)
        val assignment = t.s.step
        t.send(PauseTimer)
        seconds(40)
        assertEquals(29, t.s.seconds)
        t.send(ResumeTimer)
        t.reject(AssignSecret(assignment, t.ids[0], t.ids[1]))
        val action = AssignSecret(t.s.step, t.ids[0], t.ids[1])
        t.send(action)
        t.reject(action)
        assertEquals(t.ids[1], t.state.activePlayerId)
        assertEquals(30, t.s.seconds)
        val proxy = assertNotNull(t.controls.secretPrice)
        assertTrue(proxy.accepts(250))
        assertFalse(proxy.accepts(200))
        t.reject(proxy.choose(200))
        seconds(29)
        t.send(proxy.choose(250))
        t.reject(SecretTick(proxy.step, 1))
        assertEquals(250, t.d.correctAward)
        assertEquals(250, t.d.loss)
        seconds(3)
        t.send(DirectVerdict(t.d.step, false))
        assertEquals(-250, t.state.players[1].score)
        t.send(DirectContinue(t.d.step))
        assertEquals(t.ids[1], t.state.activePlayerId)
    }

    @Test fun `secret timeout fixed default and solo award remain visible and pay only once without accuracy`() = runTest {
        val range = Question.Type.Secret(null, true, null, SecretVariant.NoQuestion)
        val t = SpecialTable(this, listOf(specialQuestion(range)), listOf(-10))
        assertTrue(t.s.soloException)
        assertEquals(GamePhase.ShowingSecretAward, t.engine.phase)
        assertNull(t.state.answerAttempt)
        assertTrue(t.playback.view.items.isEmpty())
        assertEquals(290, t.state.players.single().score)
        val paid = t.s.step
        t.reject(ChooseSecretPrice(paid, t.ids.single(), 300))
        seconds(100)
        assertEquals(GamePhase.ShowingSecretAward, t.engine.phase)
        assertEquals(290, t.state.players.single().score)
        assertEquals(0, t.state.players.single().stats.correct)
        t.send(SecretContinue(t.s.step))
        assertNull(t.state.secretQuestion)

        val fixed = range.copy(pricingRule = Question.Type.Secret.PricingRule(175, 175, 0))
        val other = SpecialTable(this, listOf(specialQuestion(fixed)), listOf(0, 0))
        assertEquals(GamePhase.ShowingSecretAward, other.engine.phase)
        assertEquals(other.ids[1], other.state.activePlayerId)
        assertEquals(175, other.state.players[1].score)

        val timeout = SpecialTable(this, listOf(specialQuestion(range.copy(pricingRule = Question.Type.Secret.PricingRule(150, 450, 100)))), listOf(0, 0, 0))
        seconds(30)
        assertTrue(timeout.s.recipientId in timeout.ids.drop(1))
        seconds(30)
        assertEquals(150, timeout.s.selectedPrice)
        assertEquals(GamePhase.ShowingSecretAward, timeout.engine.phase)
    }

    @Test fun `stale ordinary and direct continuations cannot dismiss a later direct or award result`() = runTest {
        val questions = listOf(specialQuestion(Question.Type.NoRisk), specialQuestion(Question.Type.NoRisk))
        val t = SpecialTable(this, questions)
        seconds(3)
        t.send(DirectVerdict(t.d.step, true))
        val old = DirectContinue(t.d.step)
        t.send(old)
        t.select(questions[1])
        seconds(3)
        t.send(DirectVerdict(t.d.step, false))
        t.reject(old)
        t.reject(AnswerShown)
        assertEquals(GamePhase.ShowingDirectResult, t.engine.phase)
        assertEquals(600, t.state.players.single().score)

        val award = Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(175, 175, 0), SecretVariant.NoQuestion)
        val awards = listOf(specialQuestion(award), specialQuestion(award))
        val secret = SpecialTable(this, awards)
        val continued = SecretContinue(secret.s.step)
        secret.send(continued)
        secret.select(awards[1])
        secret.reject(continued)
        secret.reject(AnswerShown)
        seconds(60)
        assertEquals(GamePhase.ShowingSecretAward, secret.engine.phase)
        assertEquals(350, secret.state.players.single().score)
    }

    @Test fun `secret default range includes played cells and host maximum follows the legal step without score caps`() = runTest {
        val secret = specialQuestion(Question.Type.Secret("", true, null))
        val low = specialQuestion(Question.Type.NoRisk).copy(price = 150)
        val high = specialQuestion(Question.Type.Simple).copy(price = 450)
        val t = SpecialTable(this, listOf(low, secret, high), listOf(0, 0))
        t.send(SkipQuestion)
        t.select(secret)
        assertEquals("Board theme", t.s.theme)
        assertEquals(150, t.s.minimum)
        assertEquals(450, t.s.maximum)
        assertTrue(low.id in t.state.playedQuestionIds)
        t.send(AdjustPlayerScore(t.s.recipientId!!, -1000))
        t.send(t.controls.secretPrice!!.choose(450))
        assertEquals(450, t.d.correctAward)

        val stepped = specialQuestion(Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(150, 450, 200)))
        val other = SpecialTable(this, listOf(stepped), listOf(0, 0))
        val proxy = other.controls.secretPrice!!
        assertEquals(350, proxy.highestChoice)
        assertFalse(proxy.accepts(450))
        other.send(proxy.choose(proxy.highestChoice))
        assertEquals(350, other.d.correctAward)
    }

    @Test fun `secret price pause invalidates proxy and skip keeps chooser before assignment or recipient afterward`() = runTest {
        val type = Question.Type.Secret(null, true, Question.Type.Secret.PricingRule(150, 450, 100))
        val questions = listOf(specialQuestion(type), specialQuestion(type))
        val t = SpecialTable(this, questions, listOf(0, 0, 0))
        t.send(SkipQuestion)
        assertEquals(t.ids[0], t.state.activePlayerId)
        t.select(questions[1])
        t.send(AssignSecret(t.s.step, t.ids[0], t.ids[1]))
        val old = t.controls.secretPrice!!
        seconds(1)
        t.send(PauseTimer)
        seconds(40)
        assertEquals(29, t.s.seconds)
        t.reject(old.choose(250))
        t.send(ResumeTimer)
        assertEquals(29, t.s.seconds)
        assertEquals(450, t.controls.secretPrice!!.maximum)
        t.send(SkipQuestion)
        assertEquals(t.ids[1], t.state.activePlayerId)
        assertNull(t.state.secretQuestion)
        assertNull(t.state.answerAttempt)
        assertTrue(t.playback.view.items.isEmpty())
    }

    @Test fun `group media hold pause provisional verdict and replay preserve remaining forty five second clock`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true), specialAnswer, specialAudio)), listOf(0, 0, 0))
        seconds(3)
        val slot = t.playback.view.media!!
        t.write(0, "Wrong", true)
        t.send(JudgeFinalAnswer(t.g.step, false))
        assertEquals(slot, t.playback.view.media)
        assertEquals(45, t.g.seconds)
        t.send(PauseFinal(t.g.step, true))
        t.end(slot)
        seconds(50)
        assertEquals(slot.copy(paused = true), t.playback.view.media)
        t.send(PauseFinal(t.g.step, false))
        seconds(5)
        assertEquals(40, t.g.seconds)
        t.playback.replayMedia()
        t.write(1, "Another wrong", true)
        t.send(JudgeFinalAnswer(t.g.step, false))
        seconds(5)
        assertEquals(35, t.g.seconds)
        assertTrue(t.state.players.all { it.score == 0 })
        t.send(CloseAnswers(t.g.step))
        assertNull(t.playback.view.media)
        t.end(slot)
        assertEquals(GamePhase.GroupReview, t.engine.phase)
    }

    @Test fun `stakes freeze limits hide amounts and settle half rounded up plus missing negative score`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.StakeAll)), listOf(501, -10))
        assertEquals(GamePhase.GroupBetting, t.engine.phase)
        assertEquals(mapOf(t.ids[0] to 501, t.ids[1] to 1), t.g.limits)
        assertEquals(1, t.g.stakes[t.ids[1]])
        val step = t.g.step
        t.send(AdjustPlayerScore(t.ids[0], 1000))
        assertEquals(step, t.g.step)
        t.reject(ConfirmStake(step, t.ids[0], 502))
        t.reject(ConfirmStake(step, t.ids[0], 0))
        t.send(ConfirmStake(step, t.ids[0], 501))
        t.reject(ConfirmStake(step, t.ids[0], 501))
        assertFalse(t.views.toString().contains("Ставка 501"))
        seconds(3)
        t.write(0, "Correct", true)
        t.send(CloseAnswers(t.g.step))
        assertEquals(t.ids[1], t.g.reviewing)
        seconds(1)
        assertEquals(-11, t.state.players[1].score)
        t.send(AdvanceReview(t.g.step))
        seconds(1)
        t.send(JudgeFinalAnswer(t.g.step, true, ScoreMultiplier.HALF))
        assertEquals(1752, t.state.players[0].score)
        t.panels.forEach { assertEquals(251, assertIs<Panel.FinalReview>(it).scoreChange) }
        t.send(AdvanceReview(t.g.step))
        assertEquals(GamePhase.ShowingGroupAnswer, t.engine.phase)
        t.send(EndFinal(t.g.step))
        assertEquals(GamePhase.ChoosingQuestion, t.engine.phase)
        assertNull(t.state.finalRound)
        assertNull(t.state.groupQuestion)
    }

    @Test fun `group betting announcement and review rotate pausable clocks without restarting on score edits`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.StakeAll)), listOf(100))
        for ((phase, seconds) in listOf(GamePhase.GroupBetting to 30, GamePhase.RevealingGroupQuestion to 3)) {
            assertEquals(phase, t.engine.phase)
            val old = t.g.step
            this.seconds(1)
            t.send(PauseFinal(t.g.step, true))
            this.seconds(40)
            assertEquals(seconds - 1, t.g.seconds)
            t.reject(FinalTick(old, seconds - 1))
            t.send(PauseFinal(t.g.step, false))
            val step = t.g.step
            t.send(AdjustPlayerScore(t.ids.single(), 5))
            assertEquals(step, t.g.step)
            this.seconds(seconds - 1)
        }
        assertEquals(45, t.g.seconds)
        t.write(0, "Pending review", true)
        t.send(PauseFinal(t.g.step, true))
        seconds(10)
        assertEquals(ReviewStage.Name, t.g.stage)
        t.send(PauseFinal(t.g.step, false))
        seconds(1)
        assertEquals(ReviewStage.Answer, t.g.stage)
        t.send(JudgeFinalAnswer(t.g.step, true))
        t.send(AdvanceReview(t.g.step))
        t.send(EndFinal(t.g.step))
        assertEquals(GamePhase.ChoosingQuestion, t.engine.phase)
    }

    @Test fun `group close during hold and playback replacement discard old ticks callbacks and review cursor`() = runTest {
        val question = specialQuestion(Question.Type.ForAll(), specialAnswer, specialAudio)
        val t = SpecialTable(this, listOf(question), listOf(0, 0))
        seconds(3)
        val slot = t.playback.view.media!!
        val step = t.g.step
        t.send(CloseAnswers(step))
        assertNull(t.playback.view.media)
        t.end(slot)
        seconds(1)
        assertEquals(ReviewStage.Outcome, t.g.stage)
        assertEquals(-300, t.state.players[0].score)
        t.reject(FinalTick(step, 45))
        t.playback.close()
        val fresh = SpecialTable(this, listOf(question), listOf(0, 0))
        seconds(3)
        fresh.end(slot)
        seconds(60)
        assertEquals(45, fresh.g.seconds)
        assertEquals(0, fresh.g.cursor)
        assertTrue(fresh.g.answers.isEmpty())
        assertTrue(fresh.state.players.all { it.score == 0 })
    }

    @Test fun `last special cell reaches ordinary round end in continuing and last rounds`() = runTest {
        for (withFinal in listOf(false, true)) {
            val direct = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk)),
                withFinal = withFinal, includeOrdinary = false)
            seconds(3)
            direct.send(DirectVerdict(direct.d.step, true))
            seconds(4)
            assertEquals(GamePhase.RoundEnd, direct.engine.phase)
            assertNull(direct.state.directQuestion)
            assertIs<HostControls.RoundEnd>(direct.views.host.controls)
            assertEquals(!withFinal, (direct.views.host.controls as HostControls.RoundEnd).lastRound)

            val group = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll())),
                withFinal = withFinal, includeOrdinary = false)
            seconds(3)
            group.send(CloseAnswers(group.g.step))
            seconds(1)
            group.send(AdvanceReview(group.g.step))
            group.send(EndFinal(group.g.step))
            assertEquals(GamePhase.RoundEnd, group.engine.phase)
            assertNull(group.state.groupQuestion)
            assertNull(group.state.finalRound)
            group.send(NextRound)
            assertEquals(if (withFinal) GamePhase.RevealingFinalQuestion else GamePhase.GameOver, group.engine.phase)
        }
    }

    @Test fun `automatic stakes and unconfirmed field expire to one and skipping betting has no loss`() = runTest {
        val automatic = SpecialTable(this, listOf(specialQuestion(Question.Type.StakeAll)), listOf(-10, 0, 1))
        assertEquals(GamePhase.RevealingGroupQuestion, automatic.engine.phase)
        assertTrue(automatic.g.stakes.values.all { it == 1 })
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.StakeAll)), listOf(501, 600))
        seconds(30)
        assertTrue(t.g.stakes.values.all { it == 1 })
        t.send(SkipFinal(t.g.step))
        assertEquals(listOf(501, 600), t.state.players.map { it.score })
        assertNull(t.state.groupQuestion)
        assertTrue(t.playback.view.items.isEmpty())
    }
}
