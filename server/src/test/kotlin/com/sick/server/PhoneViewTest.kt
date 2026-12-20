package com.sick.server

import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import kotlin.test.*

class PhoneViewTest {
    @Test fun `losing eligibility between final questions removes options and point grants`() {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(java.nio.file.Path.of("private.png")))
        for (answer in listOf(
            Answer.Select(listOf(Answer.Select.Option("A", "Yes", true), Answer.Select.Option("B", "No", false))),
            Answer.Point(image, 0.2, 0.3, 1.0, 0.05),
        )) {
            val engine = phoneEngine(answer, RoundType.Final, themeCount = 2)
            val (alice, bob) = engine.state.players.map { it.id }
            engine.process(AdjustPlayerScore(alice, 1))
            engine.process(AdjustPlayerScore(bob, 2))
            engine.process(ConfigureGame(GameSettings(playAllThemes = true, everyonePlays = false,
                timers = mapOf(GameTimerSetting.ANNOUNCEMENT to 0, GameTimerSetting.INTRODUCTION to 0))))
            engine.process(StartGame)
            fun step() = engine.state.finalRound!!.step
            val waiting = phoneView(engine.snapshot(), bob)!!
            assertTrue(waiting.finalRound!!.themes.isEmpty())
            assertFalse(waiting.actions.selectFinalTheme)
            engine.process(HostSelectFinalTheme(step(), 0))
            engine.process(CloseBetting(step()))
            PhoneSubscription(engine).use { phone ->
                val first = phone.view(engine.snapshot(), alice)!!
                assertTrue(first.actions.submit)
                val ref = first.point?.imageRef
                if (answer is Answer.Point) assertNotNull(ref) else assertNotNull(first.choice)
                engine.process(CloseAnswers(step()))
                repeat(2) { engine.process(AdvanceReview(step())) }
                engine.process(EndFinal(step()))
                val snapshot = engine.snapshot()
                val participant = phoneView(snapshot, bob)!!
                assertEquals(2, participant.finalRound!!.questionNumber)
                assertTrue(participant.actions.submit)
                if (ref != null) assertNull(phone.resolve(ref, snapshot))
                val excluded = phone.view(snapshot, alice)!!
                assertEquals("observer", excluded.player.role)
                assertNull(excluded.finalRound)
                assertNull(excluded.point)
                assertNull(excluded.choice)
                assertFalse(excluded.actions.submit)
            }
        }
    }

    @Test fun `wrong option verdict belongs to the submitter and expires when Buzz reopens`() {
        val engine = phoneEngine(Answer.Select(listOf(
            Answer.Select.Option("A", "Yes", true), Answer.Select.Option("B", "No", false)
        )))
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds[0]))
        engine.process(QuestionRevealed)
        engine.process(PlayerBuzzed(alice))
        val attempt = engine.state.answerAttempt!!.id
        engine.process(SubmitOption(alice, phoneQuestionIds[0], attempt, 1))
        val view = phoneView(engine.snapshot(), alice)!!
        assertEquals("wrong", view.choice!!.verdict)
        assertEquals("Wrong", view.status)
        assertEquals(-100, view.player.score)
        assertFalse(view.actions.submit)
        assertNull(phoneView(engine.snapshot(), bob)!!.choice)
        engine.process(RejectedOptionShown(attempt))
        assertNull(phoneView(engine.snapshot(), alice)!!.choice)
        engine.process(PlayerBuzzed(bob))
        assertNull(phoneView(engine.snapshot(), bob)!!.choice!!.verdict)
    }

    @Test fun `phone views restrict board to Chooser and expose no content in any phase`() {
        val engine = phoneEngine()
        val alice = engine.state.players.first().id
        val bob = engine.state.players.last().id
        fun checkPrivacy() {
            engine.state.players.forEach { player ->
                val json = phoneJson.writeValueAsString(phoneView(engine.snapshot(), player.id))
                assertFalse(json.contains("SECRET"), json)
                assertFalse(json.contains("contents"), json)
                assertFalse(json.contains("answerTimer"), json)
            }
        }
        checkPrivacy()
        assertNull(phoneView(engine.snapshot(), alice)!!.board)
        engine.process(StartGame)
        checkPrivacy()
        engine.process(SelectActivePlayer(alice))
        assertEquals(engine.state.selectionTurn, phoneView(engine.snapshot(), alice)!!.board!!.selectionTurn)
        assertNull(phoneView(engine.snapshot(), bob)!!.board)
        assertEquals("Alice is choosing", phoneView(engine.snapshot(), bob)!!.status)
        checkPrivacy()
        engine.process(PlayerSelectedQuestion(alice, phoneQuestionIds[0], engine.state.selectionTurn))
        checkPrivacy()
        engine.process(QuestionRevealed)
        assertTrue(phoneView(engine.snapshot(), alice)!!.actions.buzz)
        engine.process(PauseTimer)
        assertEquals("Paused", phoneView(engine.snapshot(), alice)!!.status)
        assertFalse(phoneView(engine.snapshot(), alice)!!.actions.buzz)
        checkPrivacy()
        engine.process(ResumeTimer)
        engine.process(PlayerBuzzed(alice))
        assertEquals("answering", phoneView(engine.snapshot(), alice)!!.player.role)
        assertTrue(phoneView(engine.snapshot(), bob)!!.actions.buzz)
        engine.process(HostRejected)
        assertFalse(phoneView(engine.snapshot(), alice)!!.actions.buzz)
        assertFalse(phoneView(engine.snapshot(), alice)!!.actions.skip)
        engine.process(PlayerBuzzed(bob))
        checkPrivacy()
        engine.process(HostAccepted())
        checkPrivacy()
        engine.process(AnswerShown)
        checkPrivacy()
        assertNull(phoneView(engine.snapshot(), alice)!!.board)
        assertTrue(phoneView(engine.snapshot(), bob)!!.board!!.themes.first().questions.first().played)
        assertEquals(100, phoneView(engine.snapshot(), bob)!!.player.score)
        engine.process(PlayerLeft(alice))
        assertNull(phoneView(engine.snapshot(), alice))
        engine.process(SkipRound)
        checkPrivacy()
        engine.process(NextRound)
        checkPrivacy()
    }

    @Test fun `skip and Late Buzz have useful status and no further eligibility`() {
        val engine = phoneEngine()
        engine.process(PlayerJoined("Charlie"))
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds[0]))
        engine.process(QuestionRevealed)
        val (alice, bob, charlie) = engine.state.players
        engine.process(PlayerSkipped(alice.id))
        assertEquals("You skipped this question", phoneView(engine.snapshot(), alice.id)!!.status)
        engine.process(PlayerBuzzed(bob.id))
        engine.process(PlayerBuzzed(charlie.id))
        assertEquals("Late Buzz recorded", phoneView(engine.snapshot(), charlie.id)!!.status)
        assertFalse(phoneView(engine.snapshot(), charlie.id)!!.actions.buzz)
    }
}
