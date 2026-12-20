package app.state

import app.session.*
import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SpecialAudienceViewsTest {
    private fun TestScope.seconds(n: Int) { advanceTimeBy(n * 1000L); runCurrent() }
    private fun SpecialTable.hidden() {
        assertNull(views.host.answerSummary)
        assertTrue(views.host.answerImages.isEmpty())
        assertFalse(views.toString().contains("Private prompt"))
        assertFalse(views.toString().contains("Private solution"))
        assertTrue(playback.view.items.isEmpty())
        assertNull(playback.view.media)
    }

    @Test fun `direct announcement exposes player and award but neither prompt options nor point target`() = runTest {
        for (answer in listOf<Answer>(specialAnswer.copy(contents = listOf(specialImage)),
            Answer.Select(listOf(Answer.Select.Option("A", "Classified option", true))),
            Answer.Point(specialImage, 0.5, 0.5, 1.0, 0.1))) {
            val t = SpecialTable(this, listOf(specialQuestion(Question.Type.NoRisk, answer, specialImage, specialAudio)))
            t.hidden()
            assertFalse(t.views.toString().contains("Classified option"))
            t.panels.forEach {
                val announcement = assertIs<Panel.FinalSetup>(it)
                assertTrue(announcement.heading.contains("No risk"))
                assertTrue(announcement.heading.contains("P0"))
                assertTrue(announcement.themes.contains("Potential award 600"))
            }
            assertTrue(t.controls.actions.any { it.event == SkipQuestion })
            seconds(3)
            val host = assertIs<Panel.Question>(t.views.host.panel)
            val room = assertIs<Panel.Question>(t.views.sharedDisplay.panel)
            assertFalse(host.ownsSound)
            assertTrue(room.ownsSound)
            assertEquals(600, room.price)
            assertEquals("P0", room.winner)
            assertTrue(room.options.orEmpty().none { it.correct })
            assertTrue(room.items.none { it.point != null })
            assertNotNull(t.views.host.answerSummary)
            assertFalse(t.views.sharedDisplay.toString().contains("Private solution"))
            assertTrue(t.controls.actions.none { it.event == HostSkippedAnswer })
        }
    }

    @Test fun `all three secret variants disclose theme range and selected price at their own boundaries`() = runTest {
        for (variant in SecretVariant.entries) {
            val type = Question.Type.Secret("Overridden classified theme", true,
                Question.Type.Secret.PricingRule(150, 450, 100), variant)
            val t = SpecialTable(this, listOf(specialQuestion(type, specialAnswer, specialAudio)), listOf(0, 0, 0))
            t.hidden()
            t.panels.forEach {
                val panel = assertIs<Panel.FinalSetup>(it)
                assertEquals(variant == SecretVariant.PublicPrice, panel.themes.contains("Overridden classified theme"))
                assertEquals(variant == SecretVariant.PublicPrice, panel.themes.any { line -> line.contains("150–450") })
                assertTrue(panel.themes.containsAll(listOf("P1", "P2")))
                assertFalse(panel.themes.contains("P0"))
            }
            val assignment = t.controls.actions.single { it.label == "P1" }
            assertIs<AssignSecret>(assignment.event)
            t.send(assignment.event)
            t.hidden()
            assertEquals(t.ids[1], t.state.activePlayerId)
            assertNotNull(t.controls.secretPrice)
            t.panels.forEach {
                val panel = assertIs<Panel.FinalSetup>(it)
                assertTrue(panel.themes.contains("Overridden classified theme"))
                assertEquals(variant != SecretVariant.NoQuestion, panel.themes.any { line -> line.contains("150–450") })
            }
            val choose = t.controls.secretPrice!!.choose(250)
            t.send(choose)
            t.reject(choose)
            if (variant == SecretVariant.NoQuestion) {
                t.panels.forEach {
                    val result = assertIs<Panel.FinalReview>(it)
                    assertEquals(250, result.stake)
                    assertEquals(250, result.scoreChange)
                    assertEquals("Awarded", result.outcomeLabel)
                }
                assertEquals(250, t.state.players[1].score)
                assertNull(t.state.answerAttempt)
                assertTrue(t.playback.view.items.isEmpty())
                seconds(60)
                assertEquals(GamePhase.ShowingSecretAward, t.engine.phase)
            } else {
                t.hidden()
                t.panels.forEach { assertTrue(assertIs<Panel.FinalSetup>(it).themes.contains("Potential award 250")) }
                seconds(3)
                assertTrue(t.views.host.answerSummary!!.toString().contains("Private solution"))
                assertFalse(t.views.sharedDisplay.toString().contains("Private solution"))
            }
        }
    }

    @Test fun `self assignment is explicit and solo exception is visible in both windows`() = runTest {
        val rule = Question.Type.Secret.PricingRule(150, 450, 100)
        val self = SpecialTable(this, listOf(specialQuestion(Question.Type.Secret(null, false, rule))), listOf(0, 0))
        assertTrue(self.controls.actions.any { it.event == AssignSecret(self.s.step, self.ids[0], self.ids[0]) })
        self.send(AssignSecret(self.s.step, self.ids[0], self.ids[0]))
        assertFalse(self.s.soloException)
        val forbidden = SpecialTable(this, listOf(specialQuestion(Question.Type.Secret(null, true, rule))), listOf(0, 0, 0))
        forbidden.reject(AssignSecret(forbidden.s.step, forbidden.ids[0], forbidden.ids[0]))
        val solo = SpecialTable(this, listOf(specialQuestion(Question.Type.Secret(null, true, rule))))
        solo.panels.forEach { assertTrue(assertIs<Panel.FinalSetup>(it).heading.contains("Solo exception")) }
        assertEquals(solo.ids.single(), solo.s.recipientId)
        solo.send(solo.controls.secretPrice!!.choose(250))
        solo.panels.forEach { assertTrue(assertIs<Panel.FinalSetup>(it).heading.contains("Solo exception")) }
    }

    @Test fun `private betting reveals readiness not stakes and provides no host proxy`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.StakeAll)), listOf(501, 600, -10))
        t.hidden()
        assertEquals(listOf(null, null, QuestionRole.Ready), t.views.sharedDisplay.players.map { it.role })
        assertTrue(t.controls.actions.none { it.event is ConfirmStake })
        assertNull(t.controls.secretPrice)
        t.send(ConfirmStake(t.g.step, t.ids[0], 173))
        assertEquals(listOf(QuestionRole.Ready, null, QuestionRole.Ready), t.views.host.players.map { it.role })
        assertFalse(t.views.toString().contains("173"))
        t.send(AdjustPlayerScore(t.ids[0], -500))
        assertEquals(501, t.g.limits[t.ids[0]])
        assertEquals(173, t.g.stakes[t.ids[0]])
        t.send(CloseBetting(t.g.step))
        t.hidden()
        seconds(3)
        assertFalse(t.views.toString().contains("173"))
        t.write(0, "Private bet answer", true)
        t.send(CloseAnswers(t.g.step))
        seconds(1)
        assertEquals("P2", assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel).player)
        t.send(AdvanceReview(t.g.step))
        seconds(1)
        assertEquals("Private bet answer", assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel).answer)
        assertFalse(t.views.toString().contains("173"))
        t.send(JudgeFinalAnswer(t.g.step, true))
        t.panels.forEach {
            val panel = assertIs<Panel.FinalReview>(it)
            assertEquals(173, panel.stake)
            assertEquals(173, panel.scoreChange)
        }
    }

    @Test fun `ordinary groups show readiness then name answer and outcome without disclosing later answers`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll())), listOf(0, 0))
        t.hidden()
        seconds(3)
        t.write(0, "Old draft")
        t.write(0, "Latest draft")
        t.write(1, "Submitted full text", true)
        assertFalse(t.views.toString().contains("Latest draft"))
        assertFalse(t.views.toString().contains("Submitted full text"))
        assertEquals(listOf(null, QuestionRole.Ready), t.views.sharedDisplay.players.map { it.role })
        t.send(CloseAnswers(t.g.step))
        t.panels.forEach { assertEquals(Panel.FinalReview("P0", null, null, null, baseLabel = "Price"), it) }
        advanceTimeBy(500)
        t.send(AdjustPlayerScore(t.ids[0], 1000))
        advanceTimeBy(500)
        runCurrent()
        assertEquals(t.ids[0], t.g.reviewing)
        t.panels.forEach {
            val panel = assertIs<Panel.FinalReview>(it)
            assertEquals("Latest draft", panel.answer)
            assertNull(panel.stake)
            assertNull(panel.scoreChange)
        }
        assertFalse(t.views.sharedDisplay.toString().contains("Submitted full text"))
        t.send(t.controls.judgment!!.accept(ScoreMultiplier.HALF))
        t.panels.forEach {
            val panel = assertIs<Panel.FinalReview>(it)
            assertEquals(300, panel.stake)
            assertEquals(150, panel.scoreChange)
        }
        t.send(AdvanceReview(t.g.step))
        assertFalse(t.views.sharedDisplay.toString().contains("Submitted full text"))
        seconds(1)
        t.send(t.controls.judgment!!.reject())
        assertFalse(t.views.sharedDisplay.toString().contains("Private solution"))
        t.send(AdvanceReview(t.g.step))
        t.panels.forEach { assertEquals(specialAnswer, assertIs<Panel.Answer>(it).answer) }
        assertNull(t.state.finalRound)
        t.send(EndFinal(t.g.step))
        assertEquals(GamePhase.ChoosingQuestion, t.engine.phase)
        assertNull(t.state.groupQuestion)
    }

    @Test fun `group option and point submissions remain private until their own review and solution waits for all outcomes`() = runTest {
        val target = Answer.Point(specialImage, 0.5, 0.5, 1.0, 0.1)
        val options = Answer.Select(listOf(Answer.Select.Option("A", "Wrong", false), Answer.Select.Option("B", "Right", true)))
        for (answer in listOf<Answer>(target, options)) {
            val question = specialQuestion(Question.Type.ForAll(), answer, specialImage)
            val t = SpecialTable(this, listOf(question), listOf(0, 0, 0))
            seconds(3)
            val point = ImagePoint(0.2, 0.8)
            if (answer is Answer.Point) t.send(SubmitFinalPoint(t.g.step, t.ids[0], 1, question.id, point))
            else t.send(SubmitFinalOption(t.g.step, t.ids[0], 1, question.id, 1))
            val room = assertIs<Panel.Question>(t.views.sharedDisplay.panel)
            assertTrue(room.items.none { it.submittedPoint != null || it.point != null })
            assertTrue(room.options.orEmpty().none { it.correct })
            assertFalse(t.views.toString().contains("B · Right"))
            t.send(CloseAnswers(t.g.step))
            t.panels.forEach { assertNull(assertIs<Panel.FinalReview>(it).image) }
            seconds(1)
            if (answer is Answer.Point) {
                val host = assertIs<Panel.FinalReview>(t.views.host.panel)
                val shared = assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel)
                assertEquals(point, shared.image!!.submittedPoint)
                assertNull(shared.image.point)
                assertEquals(target, host.image!!.point)
                t.send(JudgeFinalAnswer(t.g.step, true))
            } else {
                assertNull(t.controls.judgment)
                assertEquals("B · Right", assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel).answer)
            }
            repeat(2) {
                t.send(AdvanceReview(t.g.step))
                seconds(1)
                t.panels.forEach { panel -> assertEquals("No answer", assertIs<Panel.FinalReview>(panel).answer) }
                assertFalse(t.views.sharedDisplay.toString().contains("Private solution"))
            }
            t.send(AdvanceReview(t.g.step))
            t.panels.forEach { assertEquals(answer, assertIs<Panel.Answer>(it).answer) }
        }
    }

    @Test fun `first correct host judges earliest submission while later answers arrive and room gets no provisional leak`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true))), listOf(0, 0, 0, 0))
        seconds(3)
        t.write(0, "Race wrong A", true)
        assertTrue(t.controls.prompt.contains("Race wrong A"))
        t.write(1, "Race correct B", true)
        t.write(2, "Race correct C", true)
        assertEquals(GamePhase.GroupAnswering, t.engine.phase)
        assertFalse(t.views.sharedDisplay.toString().contains("Race"))
        assertFalse(t.controls.prompt.contains("Race correct B"))
        val old = t.g.step
        t.send(t.controls.judgment!!.reject())
        assertTrue(t.controls.prompt.contains("Race correct B"))
        assertFalse(t.views.sharedDisplay.toString().contains("Race"))
        assertTrue(t.state.players.all { it.score == 0 && it.stats.correct + it.stats.wrong == 0 })
        t.reject(JudgeFinalAnswer(old, true))
        t.send(t.controls.judgment!!.accept(ScoreMultiplier.FULL))
        assertEquals(GamePhase.GroupReview, t.engine.phase)
        assertTrue(t.controls.actions.none { it.event is SkipFinal || it.event == SkipQuestion })
        assertFalse(t.views.sharedDisplay.toString().contains("Race"))
        seconds(1)
        assertEquals(-300, t.state.players[0].score)
        assertEquals(0, t.state.players[1].score)
        assertEquals("Race wrong A", assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel).answer)
        t.send(AdvanceReview(t.g.step))
        seconds(1)
        assertEquals(300, t.state.players[1].score)
        assertEquals(t.ids[1], t.state.activePlayerId)
        assertEquals(listOf(-300, 300, 0, 0), t.state.players.map { it.score })
        assertEquals(0, t.state.players[2].stats.correct)
        t.send(AdvanceReview(t.g.step))
        assertEquals(GamePhase.ShowingGroupAnswer, t.engine.phase)
        assertFalse(t.views.toString().contains("Race correct C"))
    }

    @Test fun `race point is host only while answering and blank draft never enters acceptance order`() = runTest {
        val target = Answer.Point(specialImage, 0.5, 0.5, 1.0, 0.1)
        val question = specialQuestion(Question.Type.ForAll(true), target, specialImage)
        val t = SpecialTable(this, listOf(question), listOf(0, 0))
        seconds(3)
        val point = ImagePoint(0.2, 0.8)
        t.send(SubmitFinalPoint(t.g.step, t.ids[0], 1, question.id, point))
        assertEquals(point, assertIs<Panel.Question>(t.views.host.panel).items.first { it.item is QuestionDisplayItem.Image }.submittedPoint)
        assertNull(assertIs<Panel.Question>(t.views.sharedDisplay.panel).items.first { it.item is QuestionDisplayItem.Image }.submittedPoint)
        assertNotNull(t.controls.judgment)
        val text = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true))), listOf(0, 0))
        seconds(3)
        text.write(0, "Draft not submitted")
        text.reject(WriteFinalAnswer(text.g.step, text.ids[0], 2, " ", true))
        assertTrue(text.g.submissionOrder.isEmpty())
        assertNull(text.controls.judgment)
        assertFalse(text.views.toString().contains("Draft not submitted"))
    }

    @Test fun `race no winner ignores unsubmitted drafts and skip discards provisional judgments without scoring`() = runTest {
        val t = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true))), listOf(0, 0, 0))
        seconds(3)
        t.write(0, "Wrong", true)
        t.send(JudgeFinalAnswer(t.g.step, false))
        t.write(1, "Only draft")
        t.send(CloseAnswers(t.g.step))
        seconds(1)
        assertEquals(listOf(-300, 0, 0), t.state.players.map { it.score })
        t.send(AdvanceReview(t.g.step))
        t.send(EndFinal(t.g.step))
        assertEquals(t.ids[0], t.state.activePlayerId)
        val skip = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true), specialAnswer, specialAudio)), listOf(0, 0))
        seconds(3)
        val slot = skip.playback.view.media!!
        skip.write(0, "Provisional wrong", true)
        skip.send(JudgeFinalAnswer(skip.g.step, false))
        skip.send(SkipFinal(skip.g.step))
        skip.end(slot)
        seconds(50)
        assertTrue(skip.state.players.all { it.score == 0 && it.stats.correct + it.stats.wrong == 0 })
        assertNull(skip.state.groupQuestion)
        assertTrue(skip.playback.view.items.isEmpty())
    }

    @Test fun `race options auto judge in acceptance order and no answers closes early during media without a fake final`() = runTest {
        val options = Answer.Select(listOf(Answer.Select.Option("A", "Wrong", false), Answer.Select.Option("B", "Right", true)))
        val question = specialQuestion(Question.Type.ForAll(true), options)
        val t = SpecialTable(this, listOf(question), listOf(0, 0, 0))
        seconds(3)
        t.send(SubmitFinalOption(t.g.step, t.ids[0], 1, question.id, 0))
        assertTrue(t.state.players.all { it.score == 0 })
        t.send(SubmitFinalOption(t.g.step, t.ids[1], 1, question.id, 1))
        t.reject(SubmitFinalOption(t.g.step, t.ids[2], 1, question.id, 1))
        seconds(1)
        t.send(AdvanceReview(t.g.step))
        seconds(1)
        assertEquals(listOf(-300, 300, 0), t.state.players.map { it.score })
        assertNull(t.state.finalRound)
        val none = SpecialTable(this, listOf(specialQuestion(Question.Type.ForAll(true), specialAnswer, specialAudio)), listOf(0, 0))
        seconds(3)
        val slot = none.playback.view.media!!
        none.send(CloseAnswers(none.g.step))
        none.end(slot)
        assertEquals(GamePhase.ShowingGroupAnswer, none.engine.phase)
        assertTrue(none.state.players.all { it.score == 0 })
        assertNull(none.playback.view.media)
        none.send(EndFinal(none.g.step))
        assertEquals(GamePhase.ChoosingQuestion, none.engine.phase)
    }

    @Test fun `consecutive groups then ordinary question then real final have independent clocks drafts stakes and completion`() = runTest {
        val questions = listOf(specialQuestion(Question.Type.ForAll()), specialQuestion(Question.Type.StakeAll))
        val t = SpecialTable(this, questions, listOf(0), withFinal = true)
        seconds(3)
        t.write(0, "First collection", true)
        seconds(1)
        t.send(JudgeFinalAnswer(t.g.step, true))
        t.send(AdvanceReview(t.g.step))
        t.send(EndFinal(t.g.step))
        t.select(questions[1])
        assertEquals(GamePhase.GroupBetting, t.engine.phase)
        assertTrue(t.g.answers.isEmpty())
        assertEquals(0, t.g.cursor)
        t.send(CloseBetting(t.g.step))
        seconds(3)
        assertEquals(45, t.g.seconds)
        t.write(0, "Second collection", true)
        seconds(1)
        t.send(JudgeFinalAnswer(t.g.step, false))
        t.send(AdvanceReview(t.g.step))
        t.send(EndFinal(t.g.step))
        t.select(t.ordinary)
        seconds(3)
        assertEquals(GamePhase.ShowingQuestion, t.engine.phase)
        assertNull(t.state.groupQuestion)
        t.send(PlayerBuzzed(t.ids.single()))
        t.send(HostAccepted())
        t.send(AnswerShown)
        assertEquals(GamePhase.RoundEnd, t.engine.phase)
        t.send(NextRound)
        assertEquals(GamePhase.FinalBetting, t.engine.phase)
        var f = assertNotNull(t.state.finalRound)
        assertTrue(f.answers.isEmpty())
        assertEquals(0, f.cursor)
        t.send(ConfirmStake(f.step, t.ids.single(), 21))
        seconds(3)
        f = t.state.finalRound!!
        assertEquals(GamePhase.FinalAnswering, t.engine.phase)
        assertEquals(45, f.seconds)
        t.send(WriteFinalAnswer(f.step, t.ids.single(), 1, "Real final draft", false))
        assertFalse(t.views.toString().contains("Real final draft"))
        t.send(CloseAnswers(f.step))
        seconds(1)
        f = t.state.finalRound!!
        assertEquals("Real final draft", assertIs<Panel.FinalReview>(t.views.sharedDisplay.panel).answer)
        t.send(JudgeFinalAnswer(f.step, true, ScoreMultiplier.HALF))
        f = t.state.finalRound!!
        assertEquals(11, f.scoreChange)
        t.send(AdvanceReview(f.step))
        t.send(EndFinal(t.state.finalRound!!.step))
        assertEquals(GamePhase.RoundEnd, t.engine.phase)
        t.send(NextRound)
        assertEquals(GamePhase.GameOver, t.engine.phase)
    }
}
