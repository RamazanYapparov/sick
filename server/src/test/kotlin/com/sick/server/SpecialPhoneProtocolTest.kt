package com.sick.server

import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import java.util.UUID
import kotlin.test.*

class SpecialPhoneProtocolTest {
    private val actor = UUID.randomUUID()
    private val recipient = UUID.randomUUID()
    private val step = UUID.randomUUID()
    private fun message(type: String, fields: Map<String, Any> = emptyMap()) =
        phoneJson.writeValueAsString(mapOf("type" to type, "requestId" to 1) + fields)

    @Test fun `Secret commands bind the socket identity and require exact typed fields`() {
        val assign = mapOf("step" to step, "recipientId" to recipient)
        assertEquals(AssignSecret(step, actor, recipient), parseMessage(message("assignSecret", assign)).command!!(actor))
        val price = mapOf("step" to step, "amount" to 250)
        assertEquals(ChooseSecretPrice(step, actor, 250), parseMessage(message("chooseSecretPrice", price)).command!!(actor))
        for ((type, fields) in listOf("assignSecret" to assign, "chooseSecretPrice" to price)) {
            val invalid = listOf(fields - "step", fields + ("step" to "bad"), fields + ("playerId" to actor),
                fields + ("questionId" to phoneQuestionIds.first()), fields + ("turnId" to step))
            for (bad in invalid) assertFails { parseMessage(message(type, bad)) }
        }
        for (bad in listOf(price - "amount", price + ("amount" to "250"), price + ("amount" to 250.0),
            price + ("amount" to 2147483648L), price + ("recipientId" to recipient))) {
            assertFails { parseMessage(message("chooseSecretPrice", bad)) }
        }
        assertFails { parseMessage(message("assignSecret", assign + ("recipientId" to 1))) }
        assertFails { parseMessage("{\"type\":\"assignSecret\",\"requestId\":1,\"step\":\"$step\",\"step\":\"$step\",\"recipientId\":\"$recipient\"}") }
        assertFails { parseMessage(message("chooseSecretPrice", price) + " {}") }
    }

    @Test fun `group text keeps full Submit explicit clears and UTF16 limits`() {
        val base = mapOf("step" to step, "version" to 1L)
        for (text in listOf("", "full current text", "😀".repeat(256))) {
            for (type in listOf("draft", "submit")) {
                val event = assertIs<WriteFinalAnswer>(parseMessage(message(type, base + ("text" to text))).command!!(actor))
                assertEquals(text, event.text)
                assertEquals(type == "submit", event.submit)
                assertEquals(actor, event.playerId)
            }
        }
        assertFails { parseMessage(message("draft", base + ("text" to "😀".repeat(257)))) }
        assertFails { parseMessage(message("submit", base + ("text" to "x".repeat(513)))) }
        for (bad in listOf(base + ("text" to 123), base + ("text" to "") + ("version" to 0),
            base + ("text" to "") + ("version" to 1.0), base + ("text" to "") + ("optionId" to 1),
            base + ("text" to "") + ("playerId" to recipient))) {
            assertFails { parseMessage(message("submit", bad)) }
        }
    }

    @Test fun `group option point and stake commands reuse scoped events without accepting mixed answers`() {
        val question = phoneQuestionIds.first()
        val base = mapOf("step" to step, "version" to 1, "questionId" to question)
        assertEquals(SubmitFinalOption(step, actor, 1, question, 1),
            parseMessage(message("submit", base + ("optionId" to 1))).command!!(actor))
        assertEquals(SubmitFinalPoint(step, actor, 1, question, ImagePoint(0.2, 0.3)),
            parseMessage(message("submit", base + mapOf("x" to 0.2, "y" to 0.3))).command!!(actor))
        assertEquals(ConfirmStake(step, actor, 501),
            parseMessage(message("confirmStake", mapOf("step" to step, "amount" to 501))).command!!(actor))
        for (bad in listOf(base + mapOf("x" to 0.2), base + mapOf("y" to 0.3),
            base + mapOf("x" to 0.2, "y" to 0.3, "optionId" to 1),
            base + mapOf("optionId" to 1, "attemptId" to UUID.randomUUID()),
            base + mapOf("optionId" to 1, "text" to "private"))) {
            assertFails { parseMessage(message("submit", bad)) }
        }
        assertFails { parseMessage(message("draft", base + ("optionId" to 1))) }
    }

    @Test fun `a paused Secret decision or old step cannot win after host or timeout`() {
        val engine = phoneEngine(questionType = Question.Type.Secret(null, false,
            Question.Type.Secret.PricingRule(150, 450, 100)))
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        val initial = engine.state.secretQuestion!!.step
        val assign = AssignSecret(initial, alice, bob)
        engine.process(PauseTimer)
        assertEquals("paused", dispatchPhoneCommand(engine, assign).first.reason)
        engine.process(ResumeTimer)
        assertEquals("rejected", dispatchPhoneCommand(engine, assign).first.outcome)
        val current = engine.state.secretQuestion!!.step
        assertEquals("accepted", dispatchPhoneCommand(engine, AssignSecret(current, alice, bob)).first.outcome)
        assertEquals("rejected", dispatchPhoneCommand(engine, AssignSecret(current, alice, alice)).first.outcome)
        val priceStep = engine.state.secretQuestion!!.step
        assertEquals("rejected", dispatchPhoneCommand(engine, ChooseSecretPrice(priceStep, alice, 250)).first.outcome)
        assertEquals("rejected", dispatchPhoneCommand(engine, ChooseSecretPrice(priceStep, bob, 200)).first.outcome)
        (30 downTo 1).forEach { engine.process(SecretTick(priceStep, it)) }
        assertEquals(150, engine.state.secretQuestion!!.selectedPrice)
        assertEquals("rejected", dispatchPhoneCommand(engine, ChooseSecretPrice(priceStep, bob, 250)).first.outcome)
    }
}
