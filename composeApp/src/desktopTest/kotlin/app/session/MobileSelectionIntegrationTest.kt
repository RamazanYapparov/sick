package app.session

import app.state.Panel
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sick.service.ScoreMultiplier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.awt.EventQueue
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

class MobileSelectionIntegrationTest {
    private val json = ObjectMapper()

    @Test fun `socket selection follows desktop playback cleans board transfers Chooser and resets identity`() {
        val directory = Files.createTempDirectory("mobile-selection-test")
        val pack = directory.resolve("pack.siq")
        val xml = """<package name="Mobile test" version="5" xmlns="https://github.com/VladimirKhil/SI/blob/master/assets/siq_5.xsd">
            <rounds><round name="Round"><themes>
            <theme name="First"><questions>${question(100)}</questions></theme>
            <theme name="Remaining"><questions>${question(200)}${question(300)}</questions></theme>
            </themes></round></rounds></package>"""
        ZipOutputStream(Files.newOutputStream(pack)).use {
            it.putNextEntry(ZipEntry("content.xml")); it.write(xml.toByteArray()); it.closeEntry()
        }
        val port = ServerSocket(0).use { it.localPort }
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
        }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val controller = edt { DesktopSessionController(scope, port, PackHistory(directory.resolve("history.json"))) }
        val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
        val sockets = mutableListOf<WebSocket>()
        try {
            edt { controller.chooseLocalPack(pack) }
            fun join(name: String): String {
                val response = http.send(HttpRequest.newBuilder(URI("http://localhost:$port/join"))
                    .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("name=$name")).build(), HttpResponse.BodyHandlers.ofString())
                assertEquals(200, response.statusCode())
                return json.readTree(response.body())["playerId"].asText()
            }
            val aliceId = join("Alice")
            val bobId = join("Bob")
            edt { controller.startGame() }
            edt { controller.selectActivePlayer(java.util.UUID.fromString(aliceId)) }
            val first = edt { controller.uiState.host.board!!.themes.first().questions.first().id }
            edt { controller.selectQuestion(first) }
            edt { controller.skipQuestion() }
            edt { controller.showAnswer() }
            edt { controller.toggleShowCompleted() }
            assertTrue(edt { controller.uiState.host.board!!.showCompleted })

            fun phone(id: String): Phone {
                val listener = Phone()
                val socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI("ws://localhost:$port/ws"), listener).get(5, TimeUnit.SECONDS)
                sockets.add(socket)
                listener.socket = socket
                listener.send(mapOf("type" to "identify", "version" to 1, "playerId" to id))
                return listener
            }
            val alice = phone(aliceId)
            alice.await("ready")
            val board = alice.await("state")["view"]["board"]
            assertEquals(listOf("Remaining"), board["themes"].map { it["name"].asText() })
            val questionId = board["themes"][0]["questions"][0]["id"].asText()
            alice.send(mapOf("type" to "select", "requestId" to 1, "questionId" to questionId, "selectionTurn" to board["selectionTurn"].asLong()))
            assertEquals("accepted", alice.await("result")["outcome"].asText())
            assertIs<Panel.Revealing>(edt { controller.uiState.sharedDisplay.panel })
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
            while (edt { controller.uiState.host.phaseName } == "RevealingQuestion" && System.nanoTime() < deadline) Thread.sleep(20)
            val host = assertIs<Panel.Question>(edt { controller.uiState.host.panel })
            val shared = assertIs<Panel.Question>(edt { controller.uiState.sharedDisplay.panel })
            assertEquals(host.items, shared.items)
            assertEquals(host.timer, shared.timer)
            assertEquals(200, host.price)
            assertFalse(shared.revealCorrectOption)
            val bob = phone(bobId)
            bob.await("ready")
            assertTrue(bob.await("state")["view"]["board"].isNull)
            bob.send(mapOf("type" to "buzz", "requestId" to 1))
            assertEquals("accepted", bob.await("result")["outcome"].asText())
            edt { controller.markAnswerCorrect(ScoreMultiplier.FULL) }
            edt { controller.showAnswer() }
            val after = edt { controller.uiState.host }
            assertFalse(after.board!!.showCompleted)
            assertEquals(1, after.board!!.themes.size)
            assertEquals("Bob", after.players.single { it.isChooser }.name)
            assertEquals(200, after.players.single { it.isChooser }.score)
            edt { controller.removePlayer(java.util.UUID.fromString(aliceId)) }
            assertEquals("player_gone", alice.await("sessionEnded")["reason"].asText())
            edt { controller.resetGame() }
            assertEquals("session_replaced", bob.await("sessionEnded")["reason"].asText())
            val oldPlayer = phone(bobId)
            assertEquals("player_gone", oldPlayer.await("sessionEnded")["reason"].asText())
            assertTrue(edt { controller.uiState.host.players.isEmpty() })
            val charlieId = join("Charlie")
            val charlie = phone(charlieId)
            charlie.await("ready")
            charlie.await("state")
            edt { controller.chooseLocalPack(pack) }
            assertEquals("session_replaced", charlie.await("sessionEnded")["reason"].asText())
            assertTrue(edt { controller.uiState.host.players.isEmpty() })
        } finally {
            sockets.forEach { it.abort() }
            edt { controller.dispose() }
            scope.cancel()
            http.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun question(price: Int) = """<question price="$price"><params><param name="question" type="content"><item>Question $price</item></param></params><right><answer>Answer $price</answer></right></question>"""

    private fun <T> edt(block: () -> T): T {
        var result: Result<T>? = null
        EventQueue.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private inner class Phone : WebSocket.Listener {
        lateinit var socket: WebSocket
        private val messages = LinkedBlockingQueue<JsonNode>()
        private val text = StringBuilder()
        override fun onOpen(webSocket: WebSocket) { webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? {
            text.append(data)
            if (last) { messages.add(json.readTree(text.toString())); text.setLength(0) }
            webSocket.request(1)
            return null
        }
        fun send(message: Any) { socket.sendText(json.writeValueAsString(message), true).get(5, TimeUnit.SECONDS) }
        fun await(type: String): JsonNode {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val message = messages.poll((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                    ?: error("Timed out waiting for $type")
                if (message["type"].asText() == type) return message
            }
        }
    }
}
