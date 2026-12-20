package com.sick.server

import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import com.sick.state.GamePhase
import kotlin.test.*

class SpecialPhoneViewTest {
    private val options = Answer.Select(listOf(
        Answer.Select.Option("A", "First", false), Answer.Select.Option("B", "Second", true),
    ))

    @Test fun `NoRisk announces the effective award and only its player gets one attempt`() {
        val engine = phoneEngine(options, questionType = Question.Type.NoRisk)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        for (id in listOf(alice, bob)) {
            val view = phoneView(engine.snapshot(), id)!!
            assertEquals(200, view.directQuestion!!.award)
            assertEquals(0, view.directQuestion!!.loss)
            assertEquals("Alice", view.directQuestion!!.player)
            assertEquals(3, view.directQuestion!!.remaining)
            assertFalse(view.actions.buzz || view.actions.skip || view.actions.submit)
            assertNull(view.choice)
            assertNull(view.auction)
        }
        engine.openPhoneDirect()
        val choice = phoneView(engine.snapshot(), alice)!!.choice!!
        assertNotNull(choice.attemptId)
        assertTrue(phoneView(engine.snapshot(), alice)!!.actions.submit)
        assertEquals("answering", phoneView(engine.snapshot(), alice)!!.player.role)
        val observer = phoneView(engine.snapshot(), bob)!!
        assertNull(observer.choice)
        assertEquals("Alice is answering", observer.status)
        assertFalse(observer.actions.buzz || observer.actions.skip || observer.actions.submit)
        engine.process(SubmitOption(alice, choice.questionId, choice.attemptId!!, 0))
        val result = phoneView(engine.snapshot(), alice)!!
        assertEquals("wrong", result.choice!!.verdict)
        assertEquals(0, result.directQuestion!!.delta)
        assertEquals(1, engine.state.players.first().stats.wrong)
        engine.process(DirectContinue(engine.state.directQuestion!!.step))
        assertNull(phoneView(engine.snapshot(), alice)!!.directQuestion)
    }

    @Test fun `Secret disclosure is variant scoped and IDs belong only to the acting phone`() {
        for (variant in SecretVariant.entries) {
            val engine = phoneEngine(questionType = Question.Type.Secret("PRIVATE THEME", false,
                Question.Type.Secret.PricingRule(150, 450, 100), variant))
            val (alice, bob) = engine.state.players.map { it.id }
            engine.choose()
            engine.process(QuestionSelected(phoneQuestionIds.first()))
            val chooser = phoneView(engine.snapshot(), alice)!!.secretQuestion!!
            val observer = phoneView(engine.snapshot(), bob)!!.secretQuestion!!
            assertEquals(listOf(alice, bob), chooser.candidates.map { it.id })
            assertNotNull(chooser.step)
            assertTrue(observer.candidates.isEmpty())
            assertNull(observer.step)
            assertEquals(if (variant == SecretVariant.PublicPrice) "PRIVATE THEME" else null, observer.theme)
            assertEquals(if (variant == SecretVariant.PublicPrice) 150 else null, observer.minimum)
            engine.process(AssignSecret(chooser.step!!, alice, bob))
            val recipient = phoneView(engine.snapshot(), bob)!!.secretQuestion!!
            val other = phoneView(engine.snapshot(), alice)!!.secretQuestion!!
            assertEquals("PRIVATE THEME", other.theme)
            assertEquals("Bob", other.recipient)
            assertNull(other.step)
            assertTrue(other.candidates.isEmpty())
            assertEquals(150, recipient.minimum)
            assertEquals(450, recipient.maximum)
            assertEquals(100, recipient.priceStep)
            assertEquals(if (variant == SecretVariant.NoQuestion) null else 150, other.minimum)
            assertNull(other.price)
            engine.process(ChooseSecretPrice(recipient.step!!, bob, 250))
            for (id in listOf(alice, bob)) {
                val view = phoneView(engine.snapshot(), id)!!
                assertEquals(250, view.secretQuestion!!.price)
                assertNull(view.secretQuestion!!.step)
                if (variant == SecretVariant.NoQuestion) {
                    assertEquals("award", view.secretQuestion!!.stage)
                    assertNull(view.directQuestion)
                    assertNull(view.choice)
                    assertNull(view.point)
                    assertFalse(view.actions.submit)
                } else assertEquals(250, view.directQuestion!!.award)
            }
            if (variant == SecretVariant.NoQuestion) {
                assertNull(engine.state.answerAttempt)
                assertEquals(250, engine.state.players.last().score)
                engine.process(ChooseSecretPrice(recipient.step!!, bob, 250))
                assertEquals(250, engine.state.players.last().score)
            }
        }
    }

    @Test fun `group betting and drafts are private and group never masquerades as a final`() {
        val engine = phoneEngine(questionType = Question.Type.StakeAll)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(AdjustPlayerScore(alice, 501))
        engine.process(AdjustPlayerScore(bob, -10))
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        val betting = phoneView(engine.snapshot(), alice)!!
        assertNull(betting.finalRound)
        assertEquals(501, betting.groupQuestion!!.limit)
        assertFalse(betting.groupQuestion!!.confirmed)
        assertEquals(1, phoneView(engine.snapshot(), bob)!!.groupQuestion!!.limit)
        assertTrue(phoneView(engine.snapshot(), bob)!!.groupQuestion!!.confirmed)
        engine.process(AdjustPlayerScore(alice, -500))
        assertEquals(501, phoneView(engine.snapshot(), alice)!!.groupQuestion!!.limit)
        engine.process(ConfirmStake(betting.groupQuestion!!.step, alice, 499))
        engine.openPhoneGroup()
        val step = engine.state.groupQuestion!!.step
        engine.process(WriteFinalAnswer(step, alice, 1, "PRIVATE DRAFT", false))
        val own = phoneView(engine.snapshot(), alice)!!
        val other = phoneView(engine.snapshot(), bob)!!
        assertEquals("PRIVATE DRAFT", own.groupQuestion!!.draft)
        assertEquals(1L, own.groupQuestion!!.version)
        assertEquals("", other.groupQuestion!!.draft)
        assertFalse(phoneJson.writeValueAsString(other).contains("PRIVATE DRAFT"))
        for (view in listOf(own, other)) {
            val json = phoneJson.writeValueAsString(view)
            assertFalse(json.contains("499"), json)
            assertFalse(view.actions.buzz || view.actions.skip)
            assertNull(view.groupQuestion!!.limit)
        }
        engine.process(WriteFinalAnswer(step, alice, 2, "", false))
        assertEquals("", phoneView(engine.snapshot(), alice)!!.groupQuestion!!.draft)
        engine.process(CloseAnswers(step))
        for (id in listOf(alice, bob)) {
            val review = phoneView(engine.snapshot(), id)!!
            assertNull(review.groupQuestion!!.draft)
            assertNull(review.groupQuestion!!.version)
            assertTrue(review.groupQuestion!!.locked)
            assertNull(review.choice)
            assertNull(review.point)
        }
    }

    @Test fun `race submissions and provisional verdicts do not escape on phones`() {
        val engine = phoneEngine(questionType = Question.Type.ForAll(true))
        engine.process(PlayerJoined("Carol"))
        val (alice, bob, carol) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        engine.openPhoneGroup()
        engine.process(WriteFinalAnswer(engine.state.groupQuestion!!.step, alice, 1, "PRIVATE WRONG", true))
        engine.process(WriteFinalAnswer(engine.state.groupQuestion!!.step, bob, 1, "PRIVATE RIGHT", true))
        engine.process(JudgeFinalAnswer(engine.state.groupQuestion!!.step, false))
        assertEquals(GamePhase.GroupAnswering, engine.phase)
        for (id in listOf(alice, bob, carol)) {
            val view = phoneView(engine.snapshot(), id)!!
            val json = phoneJson.writeValueAsString(view)
            assertFalse(json.contains("PRIVATE"), json)
            assertFalse(json.contains("verdicts") || json.contains("scoreChange"), json)
            assertEquals(0, view.player.score)
        }
        assertTrue(phoneView(engine.snapshot(), carol)!!.actions.submit)
        engine.process(SkipQuestion)
        assertNull(phoneView(engine.snapshot(), carol)!!.groupQuestion)
        assertEquals(listOf(0, 0, 0), engine.state.players.map { it.score })
    }

    @Test fun `group options expose own lock without a premature verdict or other choices`() {
        val engine = phoneEngine(options, questionType = Question.Type.ForAll())
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        assertNull(phoneView(engine.snapshot(), alice)!!.choice)
        engine.openPhoneGroup()
        val view = phoneView(engine.snapshot(), alice)!!
        assertNull(view.finalRound)
        assertNull(view.choice!!.attemptId)
        engine.process(SubmitFinalOption(view.groupQuestion!!.step, alice, 1, phoneQuestionIds.first(), 0))
        val locked = phoneView(engine.snapshot(), alice)!!
        assertTrue(locked.choice!!.locked)
        assertTrue(locked.choice!!.options.isEmpty())
        assertNull(locked.choice!!.verdict)
        assertEquals("Answer submitted", locked.status)
        val other = phoneView(engine.snapshot(), bob)!!
        assertFalse(other.choice!!.locked)
        assertNull(other.choice!!.verdict)
        assertEquals(0, other.player.score)
        assertNull(other.groupQuestion!!.draft)
    }
}
