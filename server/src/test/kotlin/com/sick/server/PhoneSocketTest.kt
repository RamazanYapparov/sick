package com.sick.server

import com.fasterxml.jackson.databind.JsonNode
import com.sick.event.*
import com.sick.server.phone.*
import com.sick.server.routes.installPhoneSocketRoute
import com.sick.state.GamePhase
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.testing.testApplication
import io.ktor.websocket.*
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.test.*

private class PhonePeer(private val socket: WebSocketSession) {
    private val saved = mutableListOf<JsonNode>()
    suspend fun send(value: Any) { socket.send(Frame.Text(phoneJson.writeValueAsString(value))) }
    suspend fun await(type: String, predicate: (JsonNode) -> Boolean = { true }): JsonNode = withTimeout(5_000) {
        fun matches(node: JsonNode) = node["type"].asText() == type && predicate(node)
        saved.indexOfFirst(::matches).takeIf { it >= 0 }?.let { return@withTimeout saved.removeAt(it) }
        while (true) {
            val frame = socket.incoming.receive()
            val node = phoneJson.readTree((frame as Frame.Text).readText())
            if (matches(node)) return@withTimeout node
            saved.add(node)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }
    suspend fun identify(id: UUID): JsonNode {
        send(mapOf("type" to "identify", "version" to 1, "playerId" to id.toString()))
        await("ready")
        return await("state")["view"]
    }
    suspend fun command(type: String, id: Long, fields: Map<String, Any> = emptyMap()): JsonNode {
        send(mapOf("type" to type, "requestId" to id) + fields)
        return await("result") { it["requestId"].asLong() == id }
    }
}

class PhoneSocketTest {
    @Test fun `private final actions survive reconnect without leaking drafts or accepting another tab's stale edits`() = testApplication {
        val pack = phoneEngine().state.pack
        val round = pack.rounds.single()
        val engine = com.sick.engine.GameEngine(pack.copy(rounds = listOf(
            round.copy(type = com.sick.model.RoundType.Final, themes = List(2) { round.themes.single() })
        )))
        engine.process(PlayerJoined("Alice"))
        engine.process(PlayerJoined("Bob"))
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(AdjustPlayerScore(alice, 50))
        engine.process(StartGame)
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        fun step() = engine.state.finalRound!!.step.toString()
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            val view = phone.identify(alice)
            assertEquals(2, view["finalRound"]["themes"].size())
            val remove = mapOf("step" to step(), "themeId" to 1)
            assertEquals("accepted", phone.command("removeTheme", 1, remove)["outcome"].asText())
            assertEquals("rejected", phone.command("removeTheme", 2, remove)["outcome"].asText())
            val betting = phone.await("state") { it["view"]["phase"].asText() == "FinalBetting" }["view"]
            assertEquals(50, betting["finalRound"]["limit"].asInt())
            assertFalse(betting.toString().contains("SECRET"))
            assertEquals("accepted", phone.command("confirmStake", 3, mapOf("step" to step(), "amount" to 47))["outcome"].asText())
            (3 downTo 1).forEach { engine.process(FinalTick(engine.state.finalRound!!.step, it)) }
            val fields = mapOf("step" to step(), "version" to 1, "text" to "private text")
            assertEquals("accepted", phone.command("draft", 4, fields)["outcome"].asText())
            assertEquals("rejected", phone.command("draft", 5, fields)["outcome"].asText())
            phone.send(fields + mapOf("type" to "submit", "playerId" to bob, "requestId" to 6))
            assertEquals("malformed_message", phone.await("result")["reason"].asText())
            close()
        }
        wsClient.webSocket("/ws") {
            val view = PhonePeer(this).identify(bob)
            assertFalse(view.toString().contains("private text"))
            assertFalse(view.toString().contains("SECRET"))
            assertEquals("", view["finalRound"]["draft"].asText())
            assertTrue(view["finalRound"]["limit"].isNull)
            assertFalse(view["finalRound"].has("stakes"))
            close()
        }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            val restored = phone.identify(alice)["finalRound"]
            assertEquals("private text", restored["draft"].asText())
            assertEquals(1, restored["version"].asInt())
            val submit = mapOf("step" to step(), "version" to 2, "text" to "new text")
            assertEquals("accepted", phone.command("submit", 1, submit)["outcome"].asText())
            val locked = phone.await("state")["view"]
            assertTrue(locked["finalRound"]["locked"].asBoolean())
            assertTrue(locked["finalRound"]["draft"].isNull)
            assertFalse(locked["actions"]["submit"].asBoolean())
            assertFalse(locked.toString().contains("new text"))
            close()
        }
    }

    @Test fun `boards larger than the inbound frame limit still arrive as full snapshots`() = testApplication {
        val fixture = phoneEngine()
        val pack = fixture.state.pack
        val round = pack.rounds.first()
        val theme = round.themes.first()
        val engine = com.sick.engine.GameEngine(pack.copy(rounds = listOf(round.copy(themes = listOf(theme.copy(
            questions = List(100) { theme.questions.first().copy(id = UUID.randomUUID()) }
        ))))))
        engine.process(PlayerJoined("Alice"))
        engine.choose()
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val view = PhonePeer(this).identify(engine.state.players.single().id)
            assertEquals(100, view["board"]["themes"][0]["questions"].size())
            assertTrue(view.toString().length > MAX_MESSAGE_BYTES)
            close()
        }
    }
    @Test fun `identify select Buzz Late Buzz Skip and duplicate IDs use one bound identity`() = testApplication {
        val engine = phoneEngine()
        engine.choose()
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            val alice = engine.state.players.first().id
            val bob = engine.state.players.last().id
            val initial = phone.identify(alice)
            assertEquals(engine.state.revision, initial["revision"].asLong())
            assertEquals("ChoosingQuestion", initial["phase"].asText())
            assertEquals(3, initial["board"]["themes"][0]["questions"].size())
            assertFalse(initial.toString().contains("SECRET"))
            val selection = phone.command("select", 1, mapOf("questionId" to phoneQuestionIds[0].toString(), "selectionTurn" to initial["board"]["selectionTurn"].asLong()))
            assertEquals("accepted", selection["outcome"].asText())
            assertEquals(GamePhase.RevealingQuestion, engine.phase)
            assertEquals(selection, phone.command("select", 1, mapOf("questionId" to phoneQuestionIds[1].toString(), "selectionTurn" to 999)))
            assertEquals(1, engine.state.playedQuestionIds.size)
            phone.await("state") { it["view"]["phase"].asText() == "RevealingQuestion" }
            engine.process(QuestionRevealed)
            engine.process(PlayerBuzzed(bob))
            assertEquals("late_buzz", phone.command("buzz", 2)["outcome"].asText())
            assertEquals(listOf(bob, alice), engine.state.buzzes.map { it.playerId })
            engine.process(HostRejected)
            assertEquals("accepted", phone.command("skip", 3)["outcome"].asText())
            assertEquals(GamePhase.ShowingAnswer, engine.phase)
            close()
        }
    }

    @Test fun `selection rejects other players stale turns and wrong phase with correlated revision`() = testApplication {
        val engine = phoneEngine()
        engine.choose()
        val alice = engine.state.players.first().id
        val bob = engine.state.players.last().id
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            val initial = phone.identify(bob)
            assertTrue(initial["board"].isNull)
            val result = phone.command("select", 1, mapOf("questionId" to phoneQuestionIds[0].toString(), "selectionTurn" to engine.state.selectionTurn))
            assertEquals("forbidden_selection", result["reason"].asText())
            assertEquals(engine.state.revision, result["revision"].asLong())
            close()
        }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.identify(alice)
            val staleTurn = engine.state.selectionTurn
            engine.process(QuestionSelected(phoneQuestionIds[0]))
            engine.process(SkipQuestion)
            engine.process(AnswerShown)
            assertEquals("stale_turn", phone.command("select", 1, mapOf("questionId" to phoneQuestionIds[1].toString(), "selectionTurn" to staleTurn))["reason"].asText())
            assertEquals("question_unavailable", phone.command("select", 2, mapOf("questionId" to phoneQuestionIds[0].toString(), "selectionTurn" to engine.state.selectionTurn))["reason"].asText())
            assertEquals("wrong_phase_or_ineligible", phone.command("buzz", 3)["reason"].asText())
            close()
        }
    }

    @Test fun `malformed commands and spoofed identity never mutate the engine`() = testApplication {
        val engine = phoneEngine()
        engine.choose()
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.identify(engine.state.players.first().id)
            val before = engine.snapshot()
            val invalid = listOf(
                "not json", "[]", "{}", "{\"type\":\"buzz\",\"requestId\":1.2}",
                "{\"type\":\"buzz\",\"requestId\":1,\"playerId\":\"${engine.state.players.last().id}\"}",
                "{\"type\":\"select\",\"requestId\":1,\"questionId\":\"bad\",\"selectionTurn\":1}",
                "{\"type\":\"buzz\",\"type\":\"skip\",\"requestId\":1}",
                "{\"type\":\"buzz\",\"requestId\":1} {}",
                "{\"type\":\"other\",\"requestId\":1}",
            )
            for (json in invalid) {
                send(Frame.Text(json))
                assertEquals("malformed_message", phone.await("result")["reason"].asText(), json)
                assertEquals(before, engine.snapshot())
            }
            send(Frame.Binary(true, byteArrayOf(1, 2, 3)))
            assertEquals("malformed_message", phone.await("result")["reason"].asText())
            assertEquals(before, engine.snapshot())
            close()
        }
    }

    @Test fun `identification is required with supported protocol and known player`() = testApplication {
        val engine = phoneEngine()
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        for (message in listOf(
            mapOf("type" to "buzz", "requestId" to 1),
            mapOf("type" to "identify", "version" to 2, "playerId" to engine.state.players.first().id.toString()),
        )) wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.send(message)
            assertEquals("invalid_identification", phone.await("error")["reason"].asText())
        }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.send(mapOf("type" to "identify", "version" to 1, "playerId" to UUID.randomUUID().toString()))
            assertEquals("player_gone", phone.await("sessionEnded")["reason"].asText())
        }
    }

    @Test fun `reconnect gets current state without replay and removal ends the session`() = testApplication {
        val engine = phoneEngine()
        val alice = engine.state.players.first().id
        val connections = PhoneConnections(engine)
        application { installPhoneSocketRoute(engine, connections) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            PhonePeer(this).identify(alice)
            close()
        }
        engine.choose()
        engine.process(AdjustPlayerScore(alice, 55))
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            assertEquals(55, phone.identify(alice)["player"]["score"].asInt())
            engine.process(PlayerLeft(alice))
            assertEquals("player_gone", phone.await("sessionEnded")["reason"].asText())
        }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.send(mapOf("type" to "identify", "version" to 1, "playerId" to alice.toString()))
            phone.await("sessionEnded")
        }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.identify(engine.state.players.single().id)
            connections.close()
            assertEquals("session_replaced", phone.await("sessionEnded")["reason"].asText())
        }
    }

    @Test fun `pause between the route check and the final Skip still blocks the vote`() = testApplication {
        val engine = phoneEngine()
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds[0]))
        engine.process(QuestionRevealed)
        val (alice, bob) = engine.state.players
        engine.process(PlayerSkipped(alice.id))
        application {
            installPhoneSocketRoute(engine) {
                val allowed = !engine.state.isTimerPaused
                engine.process(PauseTimer)
                allowed
            }
        }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.identify(bob.id)
            val result = phone.command("skip", 1)
            assertEquals("rejected", result["outcome"].asText())
            assertEquals("paused", result["reason"].asText())
            assertEquals(engine.state.revision, result["revision"].asLong())
            assertEquals(GamePhase.ShowingQuestion, engine.phase)
            assertTrue(engine.state.isTimerPaused)
            assertEquals(setOf(alice.id), engine.state.skipVotePlayerIds)
            close()
        }
    }

    @Test fun `first Buzz and pause rejection preserve engine timing rules`() = testApplication {
        val engine = phoneEngine()
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds[0]))
        engine.process(QuestionRevealed)
        val alice = engine.state.players.first().id
        application { installPhoneSocketRoute(engine) }
        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws") {
            val phone = PhonePeer(this)
            phone.identify(alice)
            engine.process(PauseTimer)
            assertEquals("rejected", phone.command("buzz", 1)["outcome"].asText())
            engine.process(ResumeTimer)
            assertEquals("accepted", phone.command("buzz", 2)["outcome"].asText())
            assertEquals(alice, engine.state.answeringPlayerId)
            assertTrue(engine.state.buzzes.single().reactionMillis >= 0)
            close()
        }
    }
}
