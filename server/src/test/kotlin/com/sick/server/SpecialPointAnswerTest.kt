package com.sick.server

import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import com.sick.server.routes.installPointImageRoute
import io.ktor.client.request.get
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class SpecialPointAnswerTest {
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("PRIVATE IMAGE.png")))
    private val target = Answer.Point(image, 0.123, 0.987, 1.7, 0.05)
    private val png = byteArrayOf(1, 2, 3)

    @Test fun `NoRisk and Secret grant only the answering phone and preserve the marker reference across pause`() {
        for (type in listOf(Question.Type.NoRisk, Question.Type.Secret(null, true,
            Question.Type.Secret.PricingRule(300, 300, 0)))) testApplication {
            val engine = phoneEngine(target, questionType = type)
            engine.choose()
            engine.process(QuestionSelected(phoneQuestionIds.first()))
            val answerer = engine.state.directQuestion!!.playerId
            val observer = engine.state.players.first { it.id != answerer }.id
            val connections = PhoneConnections(engine)
            val active = connections.open()
            val watching = connections.open()
            var loads = 0
            application { installPointImageRoute(connections) { loads++; png } }
            assertNull(active.view(engine.snapshot(), answerer)!!.point)
            assertNull(watching.view(engine.snapshot(), observer)!!.point)
            assertEquals(HttpStatusCode.NotFound, client.get("/point-image/${UUID.randomUUID()}").status)
            assertEquals(0, loads)
            engine.openPhoneDirect()
            assertTrue(engine.state.directQuestion!!.mediaHold)
            val point = active.view(engine.snapshot(), answerer)!!.point!!
            val path = "/point-image/${point.imageRef}"
            assertNotNull(point.imageRef)
            assertEquals(HttpStatusCode.OK, client.get(path).status)
            assertNull(watching.view(engine.snapshot(), observer)!!.point)
            val oldAttempt = point.attemptId!!
            engine.process(PauseTimer)
            val paused = active.view(engine.snapshot(), answerer)!!
            assertEquals(point.imageRef, paused.point!!.imageRef)
            assertFalse(paused.actions.submit)
            assertNotEquals(oldAttempt, paused.point!!.attemptId)
            engine.process(ResumeTimer)
            val fresh = active.view(engine.snapshot(), answerer)!!.point!!
            assertEquals(point.imageRef, fresh.imageRef)
            assertTrue(engine.process(SubmitPoint(answerer, point.questionId, oldAttempt, ImagePoint(0.4, 0.6))).isLeft())
            assertTrue(engine.process(SubmitPoint(answerer, point.questionId, fresh.attemptId!!, ImagePoint(0.4, 0.6))).isRight())
            assertEquals(HttpStatusCode.NotFound, client.get(path).status)
            val locked = active.view(engine.snapshot(), answerer)!!
            assertTrue(locked.point!!.locked)
            assertNull(locked.point!!.imageRef)
            assertFalse(phoneJson.writeValueAsString(locked).contains("0.4"))
            engine.process(SkipQuestion)
            assertEquals(HttpStatusCode.NotFound, client.get(path).status)
            assertNull(active.view(engine.snapshot(), answerer)!!.point)
            connections.close()
        }
    }

    @Test fun `regular group grants are per socket and end on submit close exit and session replacement`() {
        for (type in listOf(Question.Type.ForAll(), Question.Type.ForAll(true), Question.Type.StakeAll)) testApplication {
            val engine = phoneEngine(target, questionType = type)
            val (alice, bob) = engine.state.players.map { it.id }
            engine.process(AdjustPlayerScore(alice, 500))
            engine.choose()
            engine.process(QuestionSelected(phoneQuestionIds.first()))
            val connections = PhoneConnections(engine)
            val first = connections.open()
            val second = connections.open()
            application { installPointImageRoute(connections) { png } }
            assertNull(first.view(engine.snapshot(), alice)!!.point)
            if (type == Question.Type.StakeAll) engine.process(CloseBetting(engine.state.groupQuestion!!.step))
            assertNull(first.view(engine.snapshot(), alice)!!.point)
            engine.openPhoneGroup()
            val a = first.view(engine.snapshot(), alice)!!.point!!
            val b = second.view(engine.snapshot(), bob)!!.point!!
            assertNull(a.attemptId)
            assertNotEquals(a.imageRef, b.imageRef)
            val aPath = "/point-image/${a.imageRef}"
            val bPath = "/point-image/${b.imageRef}"
            engine.process(PauseFinal(engine.state.groupQuestion!!.step, true))
            assertEquals(a.imageRef, first.view(engine.snapshot(), alice)!!.point!!.imageRef)
            assertEquals(HttpStatusCode.OK, client.get(aPath).status)
            engine.process(PauseFinal(engine.state.groupQuestion!!.step, false))
            engine.process(SubmitFinalPoint(engine.state.groupQuestion!!.step, alice, 1, a.questionId, ImagePoint(0.4, 0.6)))
            assertEquals(HttpStatusCode.NotFound, client.get(aPath).status)
            assertEquals(HttpStatusCode.OK, client.get(bPath).status)
            val other = second.view(engine.snapshot(), bob)!!
            val json = phoneJson.writeValueAsString(other)
            assertFalse(json.contains("PRIVATE IMAGE") || json.contains("0.123") || json.contains("0.987") || json.contains("0.4"), json)
            engine.process(SkipQuestion)
            assertEquals(HttpStatusCode.NotFound, client.get(bPath).status)
            engine.process(QuestionSelected(phoneQuestionIds[1]))
            if (type == Question.Type.StakeAll) engine.process(CloseBetting(engine.state.groupQuestion!!.step))
            engine.openPhoneGroup()
            val next = second.view(engine.snapshot(), bob)!!.point!!
            assertNotEquals(b.questionId, next.questionId)
            assertNotEquals(b.imageRef, next.imageRef)
            val nextPath = "/point-image/${next.imageRef}"
            assertEquals(HttpStatusCode.OK, client.get(nextPath).status)
            engine.process(CloseAnswers(engine.state.groupQuestion!!.step))
            assertEquals(HttpStatusCode.NotFound, client.get(nextPath).status)
            assertNull(second.view(engine.snapshot(), bob)!!.point)
            connections.close()
            assertEquals(HttpStatusCode.NotFound, client.get(nextPath).status)
        }
    }

    @Test fun `a group image decode cannot finish after the host closes collection`() = testApplication {
        val engine = phoneEngine(target, questionType = Question.Type.ForAll())
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        engine.openPhoneGroup()
        val connections = PhoneConnections(engine)
        val subscription = connections.open()
        val point = subscription.view(engine.snapshot(), engine.state.players.first().id)!!.point!!
        application { installPointImageRoute(connections) {
            engine.process(CloseAnswers(engine.state.groupQuestion!!.step))
            png
        } }
        assertEquals(HttpStatusCode.NotFound, client.get("/point-image/${point.imageRef}").status)
        connections.close()
    }
}
