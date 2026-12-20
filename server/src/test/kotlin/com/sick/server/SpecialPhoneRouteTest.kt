package com.sick.server

import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import com.sick.server.routes.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.forms.submitForm
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import io.ktor.websocket.close
import kotlin.test.*

class SpecialPhoneRouteTest {
    @Test fun `HTTP Buzz and Skip cannot enter any special flow or mutate player statistics`() {
        val types = listOf(Question.Type.NoRisk, Question.Type.Secret(null, false,
            Question.Type.Secret.PricingRule(150, 450, 100)), Question.Type.ForAll(),
            Question.Type.ForAll(true), Question.Type.StakeAll, Question.Type.Secret(null, false,
                Question.Type.Secret.PricingRule(150, 450, 100), SecretVariant.NoQuestion))
        for (type in types) testApplication {
            val engine = phoneEngine(questionType = type)
            val alice = engine.state.players.first().id
            engine.process(AdjustPlayerScore(alice, 500))
            engine.choose()
            engine.process(QuestionSelected(phoneQuestionIds.first()))
            application {
                installBuzzRoute(engine) { true }
                installSkipRoute(engine) { true }
            }
            suspend fun rejected() {
                val before = engine.snapshot()
                for (route in listOf("/buzz", "/skip")) {
                    assertEquals(HttpStatusCode.BadRequest,
                        client.submitForm(route, Parameters.build { append("playerId", alice.toString()) }).status)
                }
                assertEquals(before, engine.snapshot())
            }
            rejected()
            when (type) {
                Question.Type.NoRisk -> engine.openPhoneDirect()
                is Question.Type.ForAll -> engine.openPhoneGroup()
                Question.Type.StakeAll -> {
                    engine.process(CloseBetting(engine.state.groupQuestion!!.step))
                    rejected()
                    engine.openPhoneGroup()
                }
                is Question.Type.Secret -> {
                    engine.process(AssignSecret(engine.state.secretQuestion!!.step, alice, alice))
                    rejected()
                    engine.process(ChooseSecretPrice(engine.state.secretQuestion!!.step, alice, 250))
                    rejected()
                    if (type.variant != SecretVariant.NoQuestion) engine.openPhoneDirect()
                }
                else -> error("Unexpected test type")
            }
            rejected()
        }
    }

    @Test fun `socket Secret controls bind acting identity and stale tabs cannot pay award twice`() = testApplication {
        val engine = phoneEngine(questionType = Question.Type.Secret("Secret theme", false,
            Question.Type.Secret.PricingRule(150, 450, 100), SecretVariant.NoQuestion))
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        application { installPhoneSocketRoute(engine) }
        val sockets = createClient { install(WebSockets) }
        sockets.webSocket("/ws") {
            val chooser = PhonePeer(this)
            val assignment = chooser.identify(alice)
            val assignmentStep = assignment["secretQuestion"]["step"].asText()
            assertTrue(assignment["secretQuestion"]["theme"].isNull)
            assertTrue(assignment["secretQuestion"]["minimum"].isNull)
            sockets.webSocket("/ws") {
                val recipient = PhonePeer(this)
                val before = recipient.identify(bob)
                assertTrue(before["secretQuestion"]["step"].isNull)
                assertTrue(before["secretQuestion"]["candidates"].isEmpty)
                assertEquals("rejected", recipient.command("assignSecret", 1,
                    mapOf("step" to assignmentStep, "recipientId" to bob))["outcome"].asText())
                val assign = mapOf("step" to assignmentStep, "recipientId" to bob)
                assertEquals("accepted", chooser.command("assignSecret", 1, assign)["outcome"].asText())
                val revision = engine.state.revision
                val price = recipient.await("state") { it["view"]["revision"].asLong() == revision }["view"]
                val other = chooser.await("state") { it["view"]["revision"].asLong() == revision }["view"]
                assertEquals("Secret theme", other["secretQuestion"]["theme"].asText())
                assertTrue(other["secretQuestion"]["minimum"].isNull)
                assertTrue(other["secretQuestion"]["step"].isNull)
                assertEquals(150, price["secretQuestion"]["minimum"].asInt())
                assertFalse(price["actions"]["buzz"].asBoolean())
                val fields = mapOf("step" to price["secretQuestion"]["step"].asText(), "amount" to 250)
                assertEquals("rejected", chooser.command("chooseSecretPrice", 2, fields)["outcome"].asText())
                sockets.webSocket("/ws") {
                    val samePlayer = PhonePeer(this)
                    samePlayer.identify(bob)
                    assertEquals("accepted", recipient.command("chooseSecretPrice", 2, fields)["outcome"].asText())
                    assertEquals("rejected", samePlayer.command("chooseSecretPrice", 1, fields)["outcome"].asText())
                    val result = samePlayer.await("state") { it["view"]["phase"].asText() == "ShowingSecretAward" }["view"]
                    assertEquals(250, result["secretQuestion"]["price"].asInt())
                    assertTrue(result["directQuestion"].isNull && result["point"].isNull && result["choice"].isNull)
                    assertEquals(250, engine.state.players.last().score)
                    assertEquals(0, engine.state.players.last().stats.correct)
                    assertNull(engine.state.answerAttempt)
                    close()
                }
                close()
            }
            close()
        }
    }

    @Test fun `group drafts recover authoritatively and step versions reject stale tabs across questions`() = testApplication {
        val engine = phoneEngine(questionType = Question.Type.ForAll())
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        engine.openPhoneGroup()
        application { installPhoneSocketRoute(engine) }
        val sockets = createClient { install(WebSockets) }
        sockets.webSocket("/ws") {
            val first = PhonePeer(this)
            val initial = first.identify(alice)
            assertTrue(initial["finalRound"].isNull)
            assertEquals(phoneQuestionIds.first().toString(), initial["groupQuestion"]["questionId"].asText())
            val step = initial["groupQuestion"]["step"].asText()
            val draft = mapOf("step" to step, "version" to 1, "text" to "private old draft")
            assertEquals("accepted", first.command("draft", 1, draft)["outcome"].asText())
            sockets.webSocket("/ws") {
                val other = PhonePeer(this)
                assertFalse(other.identify(bob).toString().contains("private old draft"))
                close()
            }
            sockets.webSocket("/ws") {
                val returning = PhonePeer(this)
                val own = returning.identify(alice)
                assertEquals("private old draft", own["groupQuestion"]["draft"].asText())
                assertEquals(1L, own["groupQuestion"]["version"].asLong())
                assertEquals("rejected", returning.command("draft", 1, draft + ("text" to "stale tab"))["outcome"].asText())
                assertEquals("accepted", returning.command("submit", 2,
                    draft + mapOf("version" to 2, "text" to "full submitted text"))["outcome"].asText())
                assertEquals("full submitted text", engine.state.groupQuestion!!.answers[alice]!!.text)
                assertEquals("rejected", first.command("draft", 2,
                    draft + mapOf("version" to 3, "text" to "cannot unlock"))["outcome"].asText())
                engine.process(SkipQuestion)
                engine.process(QuestionSelected(phoneQuestionIds[1]))
                engine.openPhoneGroup()
                val next = returning.await("state") { it["view"]["revision"].asLong() == engine.state.revision }["view"]
                assertEquals(phoneQuestionIds[1].toString(), next["groupQuestion"]["questionId"].asText())
                assertEquals("", next["groupQuestion"]["draft"].asText())
                assertEquals(0L, next["groupQuestion"]["version"].asLong())
                assertEquals("rejected", returning.command("submit", 3,
                    draft + mapOf("version" to 1, "text" to "old question"))["outcome"].asText())
                val newStep = next["groupQuestion"]["step"].asText()
                assertEquals("accepted", returning.command("draft", 4,
                    mapOf("step" to newStep, "version" to 1, "text" to ""))["outcome"].asText())
                close()
            }
            close()
        }
    }
}
