package app.session

import app.state.AuctionResult
import app.state.HostControls
import app.state.Panel
import com.sick.state.GamePhase
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sick.service.ScoreMultiplier
import com.sick.model.AuctionStage
import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting
import com.sick.model.ImagePoint
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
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
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

class MobileSelectionIntegrationTest {
    private val json = ObjectMapper()

    @Test fun `applying settings keeps joined players and carries the last lobby choices to replacement games`() {
        val xml = """<package name="Settings" version="5"><rounds><round name="Round"><themes>
            <theme name="First"><questions>${question(100)}</questions></theme>
            </themes></round></rounds></package>"""
        withGame(xml) { controller, join, _ ->
            val alice = UUID.fromString(join("Alice"))
            val settings = GameSettings(timers = mapOf(GameTimerSetting.QUESTION to 73), playAllThemes = true)
            edt { controller.applyGameSettings(settings) }
            val lobby = edt { controller.uiState }
            assertEquals(alice, lobby.host.players.single().id)
            assertEquals(settings, lobby.session.settings)

            edt { controller.startGame() }
            assertIs<HostControls.ChoosingQuestion>(edt { controller.uiState.host.controls })
            edt { controller.applyGameSettings(GameSettings()) }
            assertEquals(settings, edt { controller.uiState.session.settings })
            edt { controller.resetGame() }
            assertEquals(settings, edt { controller.uiState.session.settings })

            val changed = settings.copy(everyoneChooses = true)
            edt {
                // Reload before the EDT consumes the ConfigureGame transition.
                controller.applyGameSettings(changed)
                controller.chooseLocalPack(java.nio.file.Path.of(lobby.session.loadedPackPath!!))
            }
            assertEquals(changed, edt { controller.uiState.session.settings })
        }
    }

    @Test fun `socket selection follows desktop playback cleans board transfers Chooser and resets identity`() {
        val xml = """<package name="Mobile test" version="5" xmlns="https://github.com/VladimirKhil/SI/blob/master/assets/siq_5.xsd">
            <rounds><round name="Round"><themes>
            <theme name="First"><questions>${question(100)}</questions></theme>
            <theme name="Remaining"><questions>${question(200)}${question(300)}</questions></theme>
            </themes></round></rounds></package>"""
        withGame(xml) { controller, join, phone ->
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

            val alice = phone(aliceId)
            alice.await("ready")
            val board = alice.await("state")["view"]["board"]
            assertEquals(listOf("Remaining"), board["themes"].map { it["name"].asText() })
            val questionId = board["themes"][0]["questions"][0]["id"].asText()
            alice.send(mapOf("type" to "select", "requestId" to 1, "questionId" to questionId, "selectionTurn" to board["selectionTurn"].asLong()))
            assertEquals("accepted", alice.await("result")["outcome"].asText())
            assertIs<Panel.Revealing>(edt { controller.uiState.sharedDisplay.panel })
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
            while (edt { controller.uiState.host.phase } == GamePhase.RevealingQuestion && System.nanoTime() < deadline) Thread.sleep(20)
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
            edt { controller.chooseLocalPack(java.nio.file.Path.of(controller.uiState.session.loadedPackPath!!)) }
            assertEquals("session_replaced", charlie.await("sessionEnded")["reason"].asText())
            assertTrue(edt { controller.uiState.host.players.isEmpty() })
        }
    }

    @Test fun `a phone outbids the host proxy and chooses again after losing the auction question`() {
        val auction = """<question type="stake" price="100"><params>
            <param name="question"><item>Private prompt</item></param>
            <param name="answerType">select</param><param name="answerOptions">
              <param name="A"><item>Кот</item></param><param name="B"><item>Кит</item></param>
            </param></params><right><answer>Кит</answer></right></question>"""
        val xml = """<package name="Bids" version="5"><rounds>
            <round name="Regular"><themes><theme name="T"><questions>
              $auction${question(200)}
            </questions></theme></themes></round>
            <round name="Final" type="final"><themes><theme name="F"><questions>
              ${question(300)}
            </questions></theme></themes></round>
            </rounds></package>"""
        withGame(xml) { controller, join, phone ->
            val alice = UUID.fromString(join("Alice"))
            val bobId = join("Bob")
            val bob = phone(bobId)
            fun views() = edt { controller.uiState }
            fun turn() = assertIs<HostControls.Auction>(views().host.controls)
            edt { controller.startGame() }
            edt { controller.selectActivePlayer(alice) }
            edt { controller.adjustScore(alice, 900) }
            edt { controller.adjustScore(UUID.fromString(bobId), 1000) }
            val board = views().host.board!!.themes.single().questions
            assertEquals(listOf(100, 200), board.map { it.price })
            edt { controller.selectQuestion(board.first().id) }
            assertEquals(AuctionStage.BIDDING, assertIs<Panel.Auction>(views().sharedDisplay.panel).stage)
            val opening = turn()
            assertEquals(alice, opening.bidder!!.player.id)
            edt { controller.bid(alice, opening.turnId, 200) }
            bob.bid(700)
            val next = turn()
            assertEquals(alice, next.bidder!!.player.id)
            assertEquals(800, next.bidder!!.minimum)
            edt { controller.pass(alice, next.turnId) }
            val won = assertIs<Panel.Auction>(views().sharedDisplay.panel)
            assertEquals(AuctionStage.WINNER, won.stage)
            assertEquals("Bob", won.leader)
            assertNull(views().host.answerSummary)
            bob.submitOption(0)
            val result = views()
            val loss = AuctionResult("Bob", 700, -700, paused = false)
            assertEquals(loss, assertIs<Panel.Answer>(result.sharedDisplay.panel).result)
            assertEquals(loss, assertIs<Panel.Answer>(result.host.panel).result)
            assertEquals("A · Кот", result.sharedDisplay.feedback?.choice)
            assertEquals(300, result.host.players.single { it.isChooser }.score)
            edt { controller.showAnswer() }

            val rejoined = phone(bobId)
            rejoined.await("ready")
            val remaining = rejoined.await("state")["view"]["board"]
            rejoined.send(mapOf("type" to "select", "requestId" to 1,
                "questionId" to board.last().id.toString(), "selectionTurn" to remaining["selectionTurn"].asLong()))
            assertEquals("accepted", rejoined.await("result")["outcome"].asText())
            assertIs<Panel.Revealing>(views().sharedDisplay.panel)
            edt { controller.skipQuestion() }
            edt { controller.showAnswer() }
            assertEquals(GamePhase.RoundEnd, views().host.phase)
            edt { controller.nextRound() }
            assertEquals(GamePhase.FinalBetting, views().host.phase)
        }
    }

    @Test fun `two phones play consecutive finals and a regular round then finish tied`() {
        fun round(type: String) = """<round name="Round" type="$type"><themes>
            <theme name="Theme"><questions>${question(100)}</questions></theme>
            </themes></round>"""
        val xml = """<package name="Mixed" version="5" id="mixed"><rounds>
            ${round("final")}${round("themeList")}${round("final")}${round("simple")}${round("final")}
            </rounds></package>"""
        withGame(xml) { controller, join, phone ->
            val aliceId = join("Alice")
            val alice = phone(aliceId)
            val bob = phone(join("Bob"))
            fun views() = edt { controller.uiState }
            fun action(label: String) = edt {
                val controls = assertIs<HostControls.Final>(controller.uiState.host.controls)
                controller.finalAction(controls.actions.single { it.label == label }.event)
            }
            edt { controller.startGame() }
            action("Пропустить финал")
            assertTrue(views().host.players.all { it.score == 0 })
            assertFalse(views().session.packHistory.values.single().finished)
            edt { controller.nextRound() }
            assertEquals(aliceId, join("Alice"))

            fun playFinal(stake: Int) {
                if (stake > 1) {
                    val bet = alice.awaitPhase("FinalBetting")
                    alice.finalCommand("confirmStake", bet, mapOf("amount" to stake))
                    bob.finalCommand("confirmStake", bob.awaitPhase("FinalBetting"), mapOf("amount" to stake))
                }
                val a = alice.awaitPhase("FinalAnswering")
                val b = bob.awaitPhase("FinalAnswering")
                assertIs<Panel.Question>(views().sharedDisplay.panel)
                alice.finalCommand("draft", a, mapOf("version" to 1, "text" to "private draft"))
                bob.finalCommand("submit", b, mapOf("version" to 1, "text" to "Bob text"))
                assertFalse(views().toString().contains("private draft"))
                alice.finalCommand("submit", a, mapOf("version" to 2, "text" to "Alice text"))
                for (name in listOf("Alice", "Bob")) {
                    assertEquals(Panel.FinalReview(name, null, null, null), views().sharedDisplay.panel)
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while ((views().host.controls as HostControls.Final).judgment == null && System.nanoTime() < deadline) {
                        Thread.sleep(20)
                    }
                    val revealed = views()
                    assertEquals(Panel.FinalReview(name, "$name text", null, null), revealed.host.panel)
                    val judgment = assertNotNull(assertIs<HostControls.Final>(revealed.host.controls).judgment)
                    edt { controller.finalAction(judgment.accept(ScoreMultiplier.FULL)) }
                    assertEquals(Panel.FinalReview(name, "$name text", stake, stake), views().sharedDisplay.panel)
                    action(if (name == "Alice") "Следующий игрок" else "Показать правильный ответ")
                }
                assertIs<Panel.Answer>(views().sharedDisplay.panel)
                action("Продолжить")
                assertEquals(GamePhase.RoundEnd, views().host.phase)
            }
            playFinal(1)
            edt { controller.nextRound() }
            playFinal(1)
            edt { controller.nextRound() }
            assertEquals(GamePhase.ChoosingPlayer, views().host.phase)
            edt { controller.selectActivePlayer(java.util.UUID.fromString(aliceId)) }
            val id = views().host.board!!.themes.single().questions.single().id
            edt { controller.selectQuestion(id) }
            edt { controller.skipQuestion() }
            edt { controller.showAnswer() }
            edt { controller.nextRound() }
            playFinal(2)
            val standings = assertIs<Panel.FinalStandings>(views().sharedDisplay.panel)
            assertEquals(2, standings.rows.size)
            assertTrue(standings.rows.all { it.isWinner && it.score == 4 && it.stats.correct == 3 })
            assertFalse(views().session.packHistory.values.single().finished)
            edt { controller.nextRound() }
            assertEquals(GamePhase.GameOver, views().host.phase)
            assertTrue(views().session.packHistory.values.single().finished)
        }
    }

    @Test fun `two phones submit options after Host Pick and in a final through the desktop controller`() {
        fun round(type: String) = """<round name="Round" type="$type"><themes>
            <theme name="T"><questions><question price="100"><params>
              <param name="question"><item>Pick one</item></param>
              <param name="answerType">select</param><param name="answerOptions">
                <param name="A"><item>Кот</item></param><param name="B"><item>Кит</item></param>
              </param></params><right><answer>Кит</answer></right>
            </question></questions></theme></themes></round>"""
        val xml = """<package name="Options" version="5"><rounds>${round("simple")}${round("final")}</rounds></package>"""
        withGame(xml) { controller, join, phone ->
            val aliceId = join("Alice")
            val alice = phone(aliceId)
            val bob = phone(join("Bob"))
            fun views() = edt { controller.uiState }
            fun awaitHost(phase: GamePhase) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
                while (views().host.phase != phase && System.nanoTime() < deadline) Thread.sleep(20)
                assertEquals(phase, views().host.phase)
            }

            edt { controller.startGame() }
            val id = java.util.UUID.fromString(aliceId)
            edt { controller.selectActivePlayer(id) }
            edt { controller.selectQuestion(controller.uiState.host.board!!.themes.single().questions.single().id) }
            awaitHost(GamePhase.ShowingQuestion)
            edt { controller.chooseAnsweringPlayer(id) }
            assertFalse(assertIs<HostControls.Answering>(views().host.controls).canJudge)
            alice.submitOption(0)
            assertEquals(Verdict.Wrong, views().sharedDisplay.feedback!!.verdict)
            assertEquals("A · Кот", views().sharedDisplay.feedback!!.choice)
            awaitHost(GamePhase.ShowingQuestion)
            assertNull(views().sharedDisplay.feedback)
            bob.send(mapOf("type" to "buzz", "requestId" to 1))
            assertEquals("accepted", bob.await("result")["outcome"].asText())
            // A snapshot may arrive before the Buzz result. Re-identify to recover the current attempt.
            val bobAgain = phone(join("Bob"))
            bobAgain.submitOption(1)
            assertEquals(Verdict.Correct, views().sharedDisplay.feedback!!.verdict)
            assertEquals("B · Кит", views().sharedDisplay.feedback!!.choice)
            edt { controller.showAnswer() }
            edt { controller.nextRound() }
            bobAgain.finalCommand("confirmStake", bobAgain.awaitPhase("FinalBetting"), mapOf("amount" to 50))
            alice.submitOption(1)
            bobAgain.submitOption(0)
            for ((name, choice) in listOf("Alice" to "B · Кит", "Bob" to "A · Кот")) {
                assertEquals(Panel.FinalReview(name, null, null, null), views().sharedDisplay.panel)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                fun controls() = assertIs<HostControls.Final>(views().host.controls)
                while ((views().sharedDisplay.panel as Panel.FinalReview).scoreChange == null &&
                    System.nanoTime() < deadline) Thread.sleep(20)
                val stake = if (name == "Alice") 1 else 50
                val delta = if (name == "Alice") stake else -stake
                assertEquals(Panel.FinalReview(name, choice, stake, delta), views().sharedDisplay.panel)
                assertNull(controls().judgment)
                val next = controls().actions.single().event
                edt { controller.finalAction(next) }
            }
            assertIs<Panel.Answer>(views().sharedDisplay.panel)
            assertEquals(listOf(-99, 50), views().host.players.map { it.score })
        }
    }

    @Test fun `Host Pick serves only unmarked pixels and the host can override the suggestion`() {
        val xml = """<package name="Point" version="5"><rounds><round name="Round"><themes>
            <theme name="T"><questions><question price="100"><params>
              <param name="question"><item type="image" isRef="True">secret.png</item></param>
              <param name="answerType">point</param><param name="answerDeviation">0.1</param>
            </params><right><answer>0.5,0.5,1</answer></right>
            </question></questions></theme></themes></round></rounds></package>"""
        val bitmap = BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB)
        bitmap.createGraphics().apply {
            color = java.awt.Color.GREEN
            fillRect(0, 0, 2000, 500)
            dispose()
        }
        withGame(xml, bitmap) { controller, join, phone ->
            val id = java.util.UUID.fromString(join("Alice"))
            val alice = phone(id.toString())
            edt { controller.startGame() }
            edt { controller.selectActivePlayer(id) }
            edt { controller.selectQuestion(controller.uiState.host.board!!.themes.single().questions.single().id) }
            fun awaitPhase(phase: String): JsonNode {
                while (true) {
                    val view = alice.await("state")["view"]
                    if (view["phase"].asText() == phase) return view
                }
            }
            awaitPhase("ShowingQuestion")
            edt { controller.chooseAnsweringPlayer(id) }
            val view = awaitPhase("PlayerAnswering")
            val point = view["point"]
            assertFalse(view.toString().contains("secret.png"))
            val url = URI("http://localhost:${alice.port}/point-image/${point["imageRef"].asText()}")
            val png = url.toURL().openStream().use { ImageIO.read(it) }
            assertEquals(1600, png.width)
            assertEquals(800, png.height)
            assertEquals(java.awt.Color.GREEN.rgb, png.getRGB(800, 320))
            assertEquals(java.awt.Color.BLACK.rgb, png.getRGB(800, 420))
            alice.send(mapOf("type" to "submit", "requestId" to 1, "questionId" to point["questionId"].asText(),
                "attemptId" to point["attemptId"].asText(), "x" to 0.58, "y" to 0.5))
            assertEquals("accepted", alice.await("result")["outcome"].asText())
            val host = edt { controller.uiState.host }
            assertEquals(ImagePoint(0.58, 0.5), (host.panel as Panel.Question).items.single().submittedPoint)
            assertEquals("Рекомендация · Неверно", host.answerSummary!!.last())
            edt { controller.markAnswerCorrect(ScoreMultiplier.DOUBLE) }
            assertEquals(200, edt { controller.uiState.host.players.single().score })
        }
    }

    private fun withGame(xml: String, image: BufferedImage? = null, play: (DesktopSessionController, (String) -> String, (String) -> Phone) -> Unit) {
        val directory = Files.createTempDirectory("mobile-selection-test")
        val pack = directory.resolve("pack.siq")
        ZipOutputStream(Files.newOutputStream(pack)).use {
            it.putNextEntry(ZipEntry("content.xml")); it.write(xml.toByteArray()); it.closeEntry()
            if (image != null) {
                it.putNextEntry(ZipEntry("Images/secret.png"))
                ImageIO.write(image, "png", it)
                it.closeEntry()
            }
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
            fun phone(id: String): Phone {
                val listener = Phone(port)
                val socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI("ws://localhost:$port/ws"), listener).get(5, TimeUnit.SECONDS)
                sockets.add(socket)
                listener.socket = socket
                listener.send(mapOf("type" to "identify", "version" to 1, "playerId" to id))
                return listener
            }
            play(controller, ::join, ::phone)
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

    private inner class Phone(val port: Int) : WebSocket.Listener {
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
        private var requestId = 0
        fun awaitPhase(phase: String): JsonNode {
            while (true) {
                val view = await("state")["view"]
                if (view["phase"].asText() == phase && !view["finalRound"]["locked"].asBoolean()) return view["finalRound"]
            }
        }
        fun bid(amount: Int) {
            while (true) {
                val view = await("state")["view"]
                assertTrue(view["choice"].isNull)
                if (!view["actions"]["bid"].asBoolean()) continue
                val auction = view["auction"]
                assertEquals("BIDDING", auction["stage"].asText())
                send(mapOf("type" to "bid", "requestId" to ++requestId,
                    "turnId" to auction["turnId"].asText(), "amount" to amount))
                assertEquals("accepted", await("result")["outcome"].asText())
                return
            }
        }
        fun submitOption(id: Int) {
            while (true) {
                val view = await("state")["view"]
                val choice = view["choice"]
                if (choice.isNull || choice["locked"].asBoolean()) continue
                assertEquals(listOf("Кот", "Кит"), choice["options"].map { it["text"].asText() })
                val turn = if (choice["attemptId"].isNull) {
                    val round = view["finalRound"]
                    mapOf("step" to round["step"].asText(), "version" to round["version"].asInt() + 1)
                } else mapOf("attemptId" to choice["attemptId"].asText())
                send(mapOf("type" to "submit", "requestId" to ++requestId, "optionId" to id,
                    "questionId" to choice["questionId"].asText()) + turn)
                assertEquals("accepted", await("result")["outcome"].asText())
                return
            }
        }
        fun finalCommand(type: String, final: JsonNode, fields: Map<String, Any>) {
            send(mapOf("type" to type, "requestId" to ++requestId, "step" to final["step"].asText()) + fields)
            assertEquals("accepted", await("result")["outcome"].asText())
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
