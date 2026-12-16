package com.sick.server

import com.fasterxml.jackson.databind.JsonNode
import com.sick.event.*
import com.sick.model.*
import com.sick.server.phone.*
import com.sick.server.routes.installPhoneSocketRoute
import com.sick.server.routes.installPointImageRoute
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.get
import io.ktor.client.call.body
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import io.ktor.websocket.close
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class PointAnswerTest {
    private val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("SECRET.png")))
    private val target = Answer.Point(image, 0.231, 0.673, 1.7, 0.081)
    private val png = byteArrayOf(1, 2, 3)

    private fun checkPrivacy(view: JsonNode) {
        val json = view.toString()
        for (hidden in listOf("SECRET", "0.231", "0.673", "0.081", "deviation", "0.456", "0.789")) {
            assertFalse(json.contains(hidden), json)
        }
        assertEquals(setOf("questionId", "attemptId", "locked", "imageRef"), view["point"].fieldNames().asSequence().toSet())
    }

    @Test fun `auction grants no image before reveal or to observers and skipping revokes it immediately`() = testApplication {
        val engine = phoneEngine(target, questionType = Question.Type.Stake)
        val (alice, bob) = engine.state.players.map { it.id }
        engine.process(AdjustPlayerScore(bob, 300))
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        val connections = PhoneConnections(engine)
        val winner = connections.open()
        val observer = connections.open()
        var loads = 0
        application { installPointImageRoute(connections) { loads++; png } }
        for (stage in listOf("BIDDING", "WINNER")) {
            val snapshot = engine.snapshot()
            assertEquals(stage, snapshot.state.auction!!.stage.name)
            for (phone in listOf(winner.view(snapshot, bob)!!, observer.view(snapshot, alice)!!)) {
                assertNull(phone.point)
                assertFalse(phone.actions.submit)
                assertFalse(phoneJson.writeValueAsString(phone).contains("SECRET"))
            }
            val turn = snapshot.state.auction!!.turnId
            assertEquals(HttpStatusCode.NotFound, client.get("/point-image/$turn").status)
            if (stage == "BIDDING") engine.process(AuctionBid(bob, turn, 200))
            else engine.process(AuctionExpired(turn))
        }
        assertEquals(0, loads)
        assertNull(observer.view(engine.snapshot(), alice)!!.point)
        val point = winner.view(engine.snapshot(), bob)!!.point!!
        val path = "/point-image/${point.imageRef}"
        assertEquals(HttpStatusCode.OK, client.get(path).status)
        engine.process(PauseTimer)
        val paused = winner.view(engine.snapshot(), bob)!!
        assertEquals(point.imageRef, paused.point!!.imageRef)
        assertFalse(paused.actions.submit)
        engine.process(ResumeTimer)
        engine.process(SkipQuestion)
        assertEquals(HttpStatusCode.NotFound, client.get(path).status)
        assertEquals(1, loads)
        connections.close()
    }

    @Test fun `only the winning socket gets an image and stale references fail before the next snapshot`() = testApplication {
        val engine = phoneEngine(target)
        val (a, b) = engine.state.players.map { it.id }
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        engine.process(QuestionRevealed)
        engine.process(PlayerBuzzed(a))
        val connections = PhoneConnections(engine)
        var loads = 0
        application {
            installPhoneSocketRoute(engine, connections)
            installPointImageRoute(connections) {
                assertSame(image, it)
                loads++
                if (loads == 1) error("SECRET failure")
                png
            }
        }
        val http = client
        val sockets = createClient { install(WebSockets) }
        sockets.webSocket("/ws") {
            val peer = PhonePeer(this)
            val view = peer.identify(a)
            checkPrivacy(view)
            val point = view["point"]
            val uri = "/point-image/" + point["imageRef"].asText()
            assertEquals(HttpStatusCode.NotFound, http.get("/point-image/${UUID.randomUUID()}").status)
            assertEquals(HttpStatusCode.NotFound, http.get("/point-image/SECRET.png").status)
            assertEquals(0, loads)
            assertEquals(HttpStatusCode.NotFound, http.get(uri).status)
            val response = http.get(uri)
            assertEquals("private, no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals(ContentType.Image.PNG, response.contentType())
            assertContentEquals(png, response.body<ByteArray>())
            val fields = mapOf("attemptId" to point["attemptId"].asText(), "questionId" to phoneQuestionIds.first(),
                "x" to 0.456, "y" to 0.789)
            sockets.webSocket("/ws") {
                val other = PhonePeer(this)
                assertTrue(other.identify(b)["point"].isNull)
                assertEquals("rejected", other.command("submit", 1, fields)["outcome"].asText())
                close()
            }
            for (bad in listOf(fields - "y", fields + ("x" to "0"), fields + ("text" to "bad"),
                fields + ("optionId" to 1), fields + ("imageRef" to "forged"))) {
                peer.send(bad + mapOf("type" to "submit", "requestId" to 1))
                assertEquals("malformed_message", peer.await("result")["reason"].asText())
            }
            engine.process(PauseTimer)
            assertEquals("paused", peer.command("submit", 1, fields)["reason"].asText())
            engine.process(ResumeTimer)
            assertEquals("accepted", peer.command("submit", 2, fields)["outcome"].asText())
            assertEquals(HttpStatusCode.NotFound, http.get(uri).status)
            assertEquals(2, loads)
            sockets.webSocket("/ws") {
                val locked = PhonePeer(this).identify(a)
                checkPrivacy(locked)
                assertTrue(locked["point"]["locked"].asBoolean())
                assertTrue(locked["point"]["imageRef"].isNull)
                assertFalse(locked["actions"]["submit"].asBoolean())
                close()
            }
            engine.process(HostRejected)
            engine.process(PlayerBuzzed(b))
            assertEquals(HttpStatusCode.NotFound, http.get(uri).status)
            engine.process(HostAccepted())
            engine.process(AnswerShown)
            engine.process(PlayerLeft(a))
            assertEquals(HttpStatusCode.NotFound, http.get(uri).status)
            close()
        }
    }

    @Test fun `finalists have independent grants through pause and closing the session revokes them`() = testApplication {
        val engine = phoneEngine(target, RoundType.Final)
        val (a, b) = engine.state.players.map { it.id }
        engine.process(StartGame)
        (3 downTo 1).forEach { engine.process(FinalTick(engine.state.finalRound!!.step, it)) }
        val connections = PhoneConnections(engine)
        application {
            installPhoneSocketRoute(engine, connections)
            installPointImageRoute(connections) { png }
        }
        val http = client
        val sockets = createClient { install(WebSockets) }
        sockets.webSocket("/ws") {
            val alice = PhonePeer(this)
            val view = alice.identify(a)
            checkPrivacy(view)
            assertTrue(view["finalRound"]["draft"].isNull)
            assertFalse(view["actions"]["draft"].asBoolean())
            val first = "/point-image/" + view["point"]["imageRef"].asText()
            sockets.webSocket("/ws") {
                val bob = PhonePeer(this)
                val second = "/point-image/" + bob.identify(b)["point"]["imageRef"].asText()
                assertNotEquals(first, second)
                engine.process(PauseFinal(engine.state.finalRound!!.step, true))
                engine.process(PauseFinal(engine.state.finalRound!!.step, false))
                val fields = mapOf("step" to engine.state.finalRound!!.step, "version" to 1, "questionId" to phoneQuestionIds.first(),
                    "x" to 0.456, "y" to 0.789)
                assertEquals(HttpStatusCode.OK, http.get(first).status)
                assertEquals("accepted", alice.command("submit", 1, fields)["outcome"].asText())
                val revision = engine.state.revision
                checkPrivacy(bob.await("state") { it["view"]["revision"].asLong() == revision }["view"])
                assertEquals(HttpStatusCode.NotFound, http.get(first).status)
                assertEquals(HttpStatusCode.OK, http.get(second).status)
                connections.close()
                assertEquals(HttpStatusCode.NotFound, http.get(second).status)
            }
        }
    }

    @Test fun `a load that outlives the attempt cannot send bytes`() = testApplication {
        val engine = phoneEngine(target)
        val a = engine.state.players.first().id
        engine.choose()
        engine.process(QuestionSelected(phoneQuestionIds.first()))
        engine.process(QuestionRevealed)
        engine.process(PlayerBuzzed(a))
        val connections = PhoneConnections(engine)
        val sub = connections.open()
        val ref = sub.view(engine.snapshot(), a)!!.point!!.imageRef!!
        application {
            installPointImageRoute(connections) {
                engine.process(HostSkippedAnswer)
                png
            }
        }
        assertEquals(HttpStatusCode.NotFound, client.get("/point-image/$ref").status)
        connections.close()
    }
}
