package com.sick.server

import com.fasterxml.jackson.databind.JsonNode
import com.sick.event.*
import com.sick.model.Answer
import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting
import com.sick.model.Question
import com.sick.model.RoundType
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

internal class PhonePeer(private val socket: WebSocketSession) {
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
    private val options = Answer.Select(listOf(
        Answer.Select.Option("Б", "<кот>", true), Answer.Select.Option("А", "<кот>", false)
    ))

    private fun assertOptions(view: JsonNode) {
        val items = view["choice"]["options"]
        assertEquals(listOf(0, 1), items.map { it["id"].asInt() })
        assertEquals(listOf("Б", "А"), items.map { it["label"].asText() })
        assertTrue(items.all { it["text"].asText() == "<кот>" && it.size() == 3 })
        assertFalse(view.toString().contains("correct"))
        assertFalse(view.toString().contains("SECRET"))
        assertFalse(view.toString().contains("optionId"))
        assertTrue(view["actions"]["submit"].asBoolean())
    }

    @Test fun `auction turns bind the phone and keep choices private until the winner can answer`() = testApplication {
        val engine = phoneEngine(options, questionType = Question.Type.Stake)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(AdjustPlayerScore(alice, 550))
        engine.process(AdjustPlayerScore(bob, 400))
        engine.choose()
        application { installPhoneSocketRoute(engine) }
        val sockets = createClient { install(WebSockets) }

        suspend fun PhonePeer.latest() = await("state") { it["view"]["revision"].asLong() == engine.state.revision }["view"]
        fun checkHidden(view: JsonNode) {
            assertTrue(view["choice"].isNull && view["point"].isNull)
            assertFalse(view.toString().contains("SECRET"))
            assertFalse(view.toString().contains("кот"))
            for (action in listOf("buzz", "skip", "submit")) assertFalse(view["actions"][action].asBoolean())
        }

        sockets.webSocket("/ws") {
            val first = PhonePeer(this)
            val board = first.identify(alice)
            assertTrue(board["auction"].isNull)
            assertEquals(setOf("id", "price", "played"),
                board["board"]["themes"][0]["questions"][0].fieldNames().asSequence().toSet())
            engine.process(QuestionSelected(phoneQuestionIds.first()))
            val opening = first.latest()
            assertEquals("BIDDING", opening["auction"]["stage"].asText())
            assertEquals(30, opening["auction"]["remaining"].asInt())
            checkHidden(opening)
            assertTrue(opening["actions"]["bid"].asBoolean())
            assertFalse(opening["actions"]["pass"].asBoolean())
            val turn = mapOf("turnId" to opening["auction"]["turnId"].asText())
            val bid = turn + ("amount" to 100)
            for (bad in listOf(bid + ("playerId" to bob), bid + ("amount" to 100.5),
                bid + ("amount" to 2147483648L), bid - "turnId", bid + ("turnId" to "bad"))) {
                first.send(bad + mapOf("type" to "bid", "requestId" to 1))
                assertEquals("malformed_message", first.await("result")["reason"].asText())
            }
            first.send(bid + mapOf("type" to "pass", "requestId" to 1))
            assertEquals("malformed_message", first.await("result")["reason"].asText())
            assertEquals("rejected", first.command("pass", 1, turn)["outcome"].asText())
            assertEquals("rejected", first.command("bid", 2, bid + ("amount" to 150))["outcome"].asText())
            engine.process(PauseTimer)
            val paused = first.latest()
            assertFalse(paused["actions"]["bid"].asBoolean())
            assertEquals(opening["auction"], paused["auction"])
            assertEquals("paused", first.command("bid", 3, bid)["reason"].asText())
            engine.process(ResumeTimer)

            sockets.webSocket("/ws") {
                val second = PhonePeer(this)
                val spectator = second.identify(bob)
                checkHidden(spectator)
                assertEquals("Alice", spectator["auction"]["bidder"].asText())
                assertEquals(30, spectator["auction"]["remaining"].asInt())
                assertFalse(spectator["actions"]["bid"].asBoolean())
                for (privateField in listOf("turnId", "minimum", "maximum", "step")) {
                    assertTrue(spectator["auction"][privateField].isNull)
                }
                assertEquals("rejected", second.command("bid", 1, bid)["outcome"].asText())
                val accepted = first.command("bid", 4, bid)
                assertEquals("accepted", accepted["outcome"].asText())
                assertEquals(accepted, first.command("pass", 4, turn))
                val next = second.latest()
                assertEquals("Alice", next["auction"]["leader"].asText())
                assertEquals(100, next["auction"]["bid"].asInt())
                assertTrue(next["actions"]["pass"].asBoolean())
                val raise = mapOf("turnId" to next["auction"]["turnId"].asText(), "amount" to 400)
                assertEquals("accepted", second.command("bid", 2, raise)["outcome"].asText())

                // A second tab restores the current turn. The first tab's opening turn is now stale.
                sockets.webSocket("/ws") {
                    val tab = PhonePeer(this)
                    val current = tab.identify(alice)["auction"]
                    assertTrue(current["allIn"].asBoolean())
                    assertEquals(550, current["minimum"].asInt())
                    assertEquals(550, current["maximum"].asInt())
                    assertEquals("rejected", first.command("pass", 5, turn)["outcome"].asText())
                    val pass = mapOf("turnId" to current["turnId"].asText())
                    assertEquals("accepted", tab.command("pass", 1, pass)["outcome"].asText())
                    assertEquals("rejected", first.command("bid", 6, pass + ("amount" to 550))["outcome"].asText())
                    close()
                }
                val winner = second.latest()
                checkHidden(winner)
                assertEquals("WINNER", winner["auction"]["stage"].asText())
                assertEquals("Bob", winner["auction"]["leader"].asText())
                assertEquals(400, winner["auction"]["bid"].asInt())
                engine.process(AuctionExpired(engine.state.auction!!.turnId))
                val answer = second.latest()
                assertOptions(answer)
                val observer = first.latest()
                checkHidden(observer)
                assertEquals("Bob is answering", observer["status"].asText())
                assertEquals("Отвечает Bob", observer["statusRu"].asText())
                assertEquals("rejected", first.command("buzz", 7)["outcome"].asText())
                val fields = mapOf("questionId" to phoneQuestionIds.first(),
                    "attemptId" to answer["choice"]["attemptId"].asText(), "optionId" to 1)
                assertEquals("rejected", first.command("submit", 8, fields)["outcome"].asText())
                assertEquals("accepted", second.command("submit", 3, fields)["outcome"].asText())
                val result = second.latest()
                assertEquals("ShowingAnswer", result["phase"].asText())
                assertEquals("wrong", result["choice"]["verdict"].asText())
                assertEquals(0, result["player"]["score"].asInt())
                checkHidden(first.latest())
                engine.process(AnswerShown)
                val back = second.latest()
                assertTrue(back["auction"].isNull)
                assertTrue(back["actions"]["select"].asBoolean())
                close()
            }
            close()
        }
    }

    @Test fun `only one tab can submit a regular choice and reconnect recovers a lost result`() = testApplication {
        val engine = phoneEngine(options)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds[0]))
        engine.process(QuestionRevealed)
        application { installPhoneSocketRoute(engine) }
        val client = createClient { install(WebSockets) }
        client.webSocket("/ws") {
            val first = PhonePeer(this)
            assertTrue(first.identify(alice)["choice"].isNull)
            engine.process(PlayerBuzzed(alice))
            val view = first.await("state")["view"]
            assertOptions(view)
            val fields = mapOf("questionId" to phoneQuestionIds[0], "attemptId" to view["choice"]["attemptId"].asText(), "optionId" to 0)
            assertEquals("rejected", first.command("submit", 1, fields + ("optionId" to -1))["outcome"].asText())
            assertEquals("rejected", first.command("submit", 2, fields + ("attemptId" to UUID.randomUUID()))["outcome"].asText())
            first.send(fields + mapOf("type" to "submit", "requestId" to 3, "text" to "A"))
            assertEquals("malformed_message", first.await("result")["reason"].asText())
            client.webSocket("/ws") {
                val other = PhonePeer(this)
                assertTrue(other.identify(bob)["choice"].isNull)
                assertEquals("rejected", other.command("submit", 1, fields)["outcome"].asText())
                close()
            }
            client.webSocket("/ws") {
                val tab = PhonePeer(this)
                assertOptions(tab.identify(alice))
                engine.process(PauseTimer)
                assertEquals("paused", tab.command("submit", 1, fields)["reason"].asText())
                engine.process(ResumeTimer)
                first.send(fields + mapOf("type" to "submit", "requestId" to 4))
                tab.await("state") { it["view"]["choice"]["locked"].asBoolean() }
                assertEquals("rejected", tab.command("submit", 2, fields + ("optionId" to 1))["outcome"].asText())
                close()
            }
            close() // Leave the first result unread.
        }
        client.webSocket("/ws") {
            val view = PhonePeer(this).identify(alice)
            assertTrue(view["choice"]["locked"].asBoolean())
            assertTrue(view["choice"]["options"].isEmpty)
            assertFalse(view["actions"]["submit"].asBoolean())
            assertFalse(view.toString().contains("optionId"))
            assertEquals(0, engine.state.answerAttempt!!.optionId)
            assertEquals("ShowingAnswer", view["phase"].asText())
            assertEquals("correct", view["choice"]["verdict"].asText())
            assertEquals("Correct", view["status"].asText())
            assertEquals("Верно", view["statusRu"].asText())
            assertEquals(100, view["player"]["score"].asInt())
            assertNull(phoneView(engine.snapshot(), bob)!!.choice)
            close()
        }
    }

    @Test fun `final options replace text and each phone sees only its own lock`() = testApplication {
        val engine = phoneEngine(options, RoundType.Final)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(StartGame)
        (3 downTo 1).forEach { engine.process(FinalTick(engine.state.finalRound!!.step, it)) }
        application { installPhoneSocketRoute(engine) }
        val client = createClient { install(WebSockets) }
        val turn = mapOf("step" to engine.state.finalRound!!.step, "version" to 1)
        val fields = turn + mapOf("questionId" to phoneQuestionIds[0], "optionId" to 1)
        client.webSocket("/ws") {
            val phone = PhonePeer(this)
            val view = phone.identify(alice)
            assertOptions(view)
            assertTrue(view["finalRound"]["draft"].isNull)
            assertFalse(view["actions"]["draft"].asBoolean())
            assertEquals("rejected", phone.command("submit", 1, turn + ("text" to "A"))["outcome"].asText())
            assertEquals("accepted", phone.command("submit", 2, fields)["outcome"].asText())
            assertEquals("accepted", phone.command("submit", 2, fields + ("optionId" to 0))["outcome"].asText())
            val locked = phone.await("state")["view"]
            assertTrue(locked["choice"]["locked"].asBoolean())
            assertTrue(locked["choice"]["verdict"].isNull)
            assertEquals(0, locked["player"]["score"].asInt())
            assertFalse(locked.toString().contains("optionId"))
            assertEquals(1, engine.state.finalRound!!.answers.getValue(alice).optionId)
            close()
        }
        client.webSocket("/ws") {
            val phone = PhonePeer(this)
            val view = phone.identify(bob)
            assertOptions(view)
            assertFalse(view["finalRound"]["locked"].asBoolean())
            assertEquals("accepted", phone.command("submit", 1, fields + ("optionId" to 0))["outcome"].asText())
            val review = phone.await("state")["view"]
            assertEquals("FinalReview", review["phase"].asText())
            assertTrue(review["choice"].isNull)
            assertFalse(review.toString().contains("кот"))
            assertEquals(0, review["player"]["score"].asInt())
            engine.process(FinalTick(engine.state.finalRound!!.step, 1))
            val other = phone.await("state")["view"]
            assertEquals("The host is reviewing answers", other["status"].asText())
            assertEquals("Wrong", phoneView(engine.snapshot(), alice)!!.status)
            engine.process(AdvanceReview(engine.state.finalRound!!.step))
            engine.process(FinalTick(engine.state.finalRound!!.step, 1))
            val own = phone.await("state") { it["view"]["status"].asText() == "Correct" }["view"]
            assertTrue(own["choice"].isNull)
            assertEquals(1, own["player"]["score"].asInt())
            close()
        }
    }

    @Test fun `selecting a final theme binds the step and advances only the remaining pool`() = testApplication {
        val engine = phoneEngine(type = RoundType.Final, themeCount = 3)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(AdjustPlayerScore(alice, 50))
        engine.process(ConfigureGame(GameSettings(playAllThemes = true, everyonePlays = false,
            timers = mapOf(GameTimerSetting.ANNOUNCEMENT to 0))))
        engine.process(StartGame)
        application { installPhoneSocketRoute(engine) }
        val sockets = createClient { install(WebSockets) }
        fun step() = engine.state.finalRound!!.step
        suspend fun PhonePeer.latest() = await("state") { it["view"]["revision"].asLong() == engine.state.revision }["view"]
        fun checkObserver(view: JsonNode) {
            assertEquals("observer", view["player"]["role"].asText())
            assertContains(view["status"].asText(), "observing")
            assertTrue(view["finalRound"].isNull && view["choice"].isNull && view["point"].isNull)
            assertTrue(view["actions"].none { it.asBoolean() })
            assertFalse(view.toString().contains("private text"))
        }
        sockets.webSocket("/ws") {
            val phone = PhonePeer(this)
            val first = phone.identify(alice)
            assertTrue(first["actions"]["selectFinalTheme"].asBoolean())
            assertFalse(first["actions"]["removeTheme"].asBoolean())
            assertEquals(listOf(0, 1, 2), first["finalRound"]["themes"].map { it["id"].asInt() })
            assertEquals(1, first["finalRound"]["questionNumber"].asInt())
            assertEquals(3, first["finalRound"]["totalQuestions"].asInt())
            val old = mapOf("step" to step(), "themeId" to 1)
            sockets.webSocket("/ws") {
                val observer = PhonePeer(this)
                checkObserver(observer.identify(bob))
                observer.send(old + mapOf("type" to "selectFinalTheme", "requestId" to 1, "playerId" to alice))
                assertEquals("malformed_message", observer.await("result")["reason"].asText())
                assertEquals("rejected", observer.command("selectFinalTheme", 1, old)["outcome"].asText())
                assertEquals("rejected", phone.command("removeTheme", 1, old)["outcome"].asText())
                engine.process(PauseFinal(step(), true))
                assertFalse(phone.latest()["actions"]["selectFinalTheme"].asBoolean())
                engine.process(PauseFinal(step(), false))
                assertEquals("rejected", phone.command("selectFinalTheme", 2, old)["outcome"].asText())
                val current = old + ("step" to step())
                assertEquals("accepted", phone.command("selectFinalTheme", 3, current)["outcome"].asText())
                assertEquals("rejected", phone.command("selectFinalTheme", 4, current)["outcome"].asText())
                assertEquals("FinalBetting", phone.latest()["phase"].asText())
                checkObserver(observer.latest())
                val stake = mapOf("step" to step(), "amount" to 15)
                assertEquals("rejected", observer.command("confirmStake", 2, stake)["outcome"].asText())
                assertEquals("accepted", phone.command("confirmStake", 5, stake)["outcome"].asText())
                assertEquals("FinalAnswering", phone.latest()["phase"].asText())
                val draft = mapOf("step" to step(), "version" to 1, "text" to "private text")
                assertEquals("accepted", phone.command("draft", 6, draft)["outcome"].asText())
                checkObserver(observer.latest())
                assertEquals("rejected", observer.command("submit", 3, draft)["outcome"].asText())
                engine.process(SkipFinalQuestion(step()))
                val second = phone.latest()["finalRound"]
                assertEquals(2, second["questionNumber"].asInt())
                assertEquals(listOf(0, 2), second["themes"].map { it["id"].asInt() })
                assertEquals("rejected", phone.command("selectFinalTheme", 7, current + ("step" to step()))["outcome"].asText())
                val next = mapOf("step" to step(), "themeId" to 2)
                assertEquals("accepted", phone.command("selectFinalTheme", 8, next)["outcome"].asText())
                engine.process(SkipFinalQuestion(step()))
                val last = phone.latest()
                assertEquals("FinalBetting", last["phase"].asText())
                assertEquals(3, last["finalRound"]["questionNumber"].asInt())
                assertTrue(last["finalRound"]["themes"].isEmpty)
                assertEquals("rejected", phone.command("confirmStake", 9, stake)["outcome"].asText())
                close()
            }
            close()
        }
    }

    @Test fun `private final actions survive reconnect without leaking drafts or accepting another tab's stale edits`() = testApplication {
        val engine = phoneEngine(type = RoundType.Final, themeCount = 2)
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
            assertTrue(view["actions"]["removeTheme"].asBoolean())
            assertFalse(view["actions"]["selectFinalTheme"].asBoolean())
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
