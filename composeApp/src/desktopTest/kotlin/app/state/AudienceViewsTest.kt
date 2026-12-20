package app.state

import app.session.AnswerFeedback
import app.session.MediaSlot
import app.session.PlaybackView
import app.session.QuestionPlayback
import app.session.Verdict
import kotlinx.coroutines.test.TestScope
import com.sick.engine.GameEngine
import com.sick.event.AdjustPlayerScore
import com.sick.event.AnswerShown
import com.sick.event.ConfigureGame
import com.sick.event.ConfirmStake
import com.sick.event.GameEvent
import com.sick.event.HostAccepted
import com.sick.event.HostRejected
import com.sick.event.HostRemoveTheme
import com.sick.event.HostSelectFinalTheme
import com.sick.event.HostSkippedAnswer
import com.sick.event.NextRound
import com.sick.event.PauseTimer
import com.sick.event.PickRemover
import com.sick.event.PlayerBuzzed
import com.sick.event.PlayerJoined
import com.sick.event.PlayerLeft
import com.sick.event.PlayerSelectedQuestion
import com.sick.event.PlayerSkipped
import com.sick.event.QuestionRevealed
import com.sick.event.QuestionSelected
import com.sick.event.SelectActivePlayer
import com.sick.event.SkipFinal
import com.sick.event.SkipFinalQuestion
import com.sick.event.SkipQuestion
import com.sick.event.SkipRound
import com.sick.event.StartGame
import com.sick.event.WriteFinalAnswer
import com.sick.event.TimerExpired
import com.sick.event.TimerTick
import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting
import com.sick.model.Package
import com.sick.model.Question
import com.sick.model.Round
import com.sick.model.RoundType
import com.sick.model.Theme
import java.net.URL
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudienceViewsTest {
    @Test
    fun `the last player gets distinct feedback for correct and wrong even though both reveal the answer`() {
        for ((event, verdict) in listOf(HostAccepted() to Verdict.Correct, HostRejected to Verdict.Wrong)) {
            val question = simple()
            val table = Table(question).start()
            val alice = table.players.single()
            table.go(QuestionSelected(question.id))
            table.go(QuestionRevealed)
            table.go(PlayerBuzzed(alice))
            assertNull(table.views().sharedDisplay.feedback)
            table.go(event)

            val judged = table.views()
            val feedback = AnswerFeedback(table.engine.state.revision, "Alice", verdict)
            assertIs<Panel.Answer>(judged.sharedDisplay.panel)
            assertEquals(feedback, judged.sharedDisplay.feedback)
            assertEquals(feedback, judged.host.feedback)
            table.go(AdjustPlayerScore(alice, 10))
            table.go(AnswerShown)
            assertEquals(feedback, table.views().sharedDisplay.feedback)
        }
    }

    @Test
    fun `a wrong answer pulses once while the question continues and a second judgement replaces it`() {
        val first = simple()
        val next = simple()
        val table = Table(pack(Theme("T", listOf(first, next))), "Alice", "Bob").start()
        val (alice, bob) = table.players
        table.go(QuestionSelected(first.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(alice))
        table.go(PlayerBuzzed(bob))
        table.go(HostRejected)
        val wrong = AnswerFeedback(table.engine.state.revision, "Alice", Verdict.Wrong)
        assertIs<Panel.Question>(table.views().sharedDisplay.panel)
        assertEquals(wrong, table.views().sharedDisplay.feedback)
        table.go(TimerTick)
        table.go(PlayerBuzzed(bob))
        assertEquals(wrong, table.views().sharedDisplay.feedback)
        table.go(HostRejected)
        val last = AnswerFeedback(table.engine.state.revision, "Bob", Verdict.Wrong)
        assertEquals(last, table.views().sharedDisplay.feedback)
        table.go(AnswerShown)
        assertEquals(last, table.views().sharedDisplay.feedback)
        table.go(QuestionSelected(next.id))
        assertNull(table.views().sharedDisplay.feedback)
    }

    @Test
    fun `a vote ending the question does not carry an earlier wrong verdict into the answer`() {
        val question = simple()
        val table = Table(question, "Alice", "Bob").start()
        val (alice, bob) = table.players
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(alice))
        table.go(HostRejected)
        assertEquals(Verdict.Wrong, table.views().sharedDisplay.feedback?.verdict)
        table.go(PlayerSkipped(bob))
        assertIs<Panel.Answer>(table.views().sharedDisplay.panel)
        assertNull(table.views().sharedDisplay.feedback)
    }

    @Test
    fun `skips and question expiry show no judgement`() {
        for (event in listOf(HostSkippedAnswer, SkipQuestion, TimerExpired)) {
            val question = simple()
            val table = Table(question).start()
            table.go(QuestionSelected(question.id))
            table.go(QuestionRevealed)
            if (event == HostSkippedAnswer) table.go(PlayerBuzzed(table.players.single()))
            table.go(event)
            assertIs<Panel.Answer>(table.views().sharedDisplay.panel)
            assertNull(table.views().sharedDisplay.feedback)
            assertNull(table.views().host.feedback)
        }
    }


    @Test
    fun `the last answer gives way to the same standings in both windows through GameOver`() {
        val question = simple()
        val table = Table(question, "Alice", "Bob", "Carol").start()
        val (alice, bob, carol) = table.players
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerSkipped(bob))
        table.go(PlayerBuzzed(alice))
        table.go(HostRejected)
        table.go(PlayerBuzzed(carol))
        table.go(HostAccepted())
        assertIs<Panel.Answer>(table.views().sharedDisplay.panel)
        table.go(AnswerShown)

        val end = table.views()
        val results = assertIs<Panel.FinalStandings>(end.sharedDisplay.panel)
        assertEquals(results, end.host.panel)
        assertEquals(HostControls.RoundEnd(lastRound = true), end.host.controls)
        assertEquals(listOf("Carol", "Bob", "Alice"), results.rows.map { it.name })
        assertEquals(listOf(100, 0, -100), results.rows.map { it.score })
        assertEquals(listOf(true, false, false), results.rows.map { it.isWinner })
        assertEquals(1, results.rows[0].stats.correct)
        assertEquals(1, results.rows[1].stats.skipVotes)
        assertEquals(1, results.rows[2].stats.wrong)
        assertTrue(end.sharedDisplay.players.isEmpty())
        assertEquals(3, end.host.players.size)
        assertTrue(end.host.players.none { it.isChooser || it.reactionMillis != null })

        table.go(NextRound)
        val over = table.views()
        assertEquals(HostControls.GameOver, over.host.controls)
        assertEquals(end.sharedDisplay, over.sharedDisplay)
        assertEquals(results, over.host.panel)
        assertEquals("Итоги игры", over.host.panelTitle)
        assertEquals(over.host.panelTitle, over.sharedDisplay.header)
    }

    @Test
    fun `ties share ranks and winners follow score corrections and removals`() {
        val table = Table(simple(), "Alice", "Bob", "Carol").start()
        val (alice, bob, carol) = table.players
        table.go(SkipRound)
        table.go(NextRound)
        fun standings() = assertIs<Panel.FinalStandings>(table.views().sharedDisplay.panel).rows
        assertEquals(listOf(1, 1, 1), standings().map { it.rank })
        table.go(AdjustPlayerScore(alice, -200))
        table.go(AdjustPlayerScore(bob, -100))
        table.go(AdjustPlayerScore(carol, -100))
        assertEquals(listOf(1, 1, 3), standings().map { it.rank })
        assertEquals(listOf("Bob", "Carol"), standings().filter { it.isWinner }.map { it.name })
        table.go(AdjustPlayerScore(alice, 150))
        assertEquals("Alice", standings().single { it.isWinner }.name)
        table.go(PlayerLeft(alice))
        assertEquals(listOf(1, 1), standings().map { it.rank })
    }

    @Test
    fun `standings are withheld between rounds even if the host skips the round`() {
        val first = pack(Theme("T", listOf(simple())))
        val second = pack(Theme("U", listOf(simple())))
        val table = Table(first.copy(rounds = first.rounds + second.rounds), "Alice").start()
        table.go(SkipRound)
        val end = table.views()
        assertEquals(HostControls.RoundEnd(lastRound = false), end.host.controls)
        assertIs<Panel.Board>(end.sharedDisplay.panel)
        assertEquals(Panel.Empty, end.host.panel)
        table.go(NextRound)
        table.go(SkipRound)
        assertTrue(assertIs<Panel.FinalStandings>(table.views().host.panel).rows.single().isWinner)
    }

    @Test
    fun `the Shared Display goes from no pack to lobby to board while the host has no panel`() {
        assertEquals(Panel.NoPack, Table(pack = null).views().sharedDisplay.panel)

        val table = Table(simple())
        assertEquals(Panel.Lobby("p", JOIN_URL), table.views().sharedDisplay.panel)
        assertEquals(Panel.Empty, table.views().host.panel)

        table.start()
        assertIs<Panel.Board>(table.views().sharedDisplay.panel)
        assertEquals(Panel.Empty, table.views().host.panel)
    }

    @Test
    fun `each phone selection turn announces the Chooser once even when the same player chooses again`() {
        val first = simple()
        val last = simple()
        val table = Table(Theme("T", listOf(first, last)))
        val alice = table.players.single()
        table.go(StartGame)
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(SelectActivePlayer(alice))
        assertEquals(ChooserTurn(1, "Alice"), table.views().sharedDisplay.chooserTurn)
        table.go(AdjustPlayerScore(alice, 50))
        assertEquals(ChooserTurn(1, "Alice"), table.views(showCompleted = true).sharedDisplay.chooserTurn)

        table.go(PlayerSelectedQuestion(alice, first.id, 1))
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(SkipQuestion)
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(AnswerShown)
        assertEquals(ChooserTurn(2, "Alice"), table.views().sharedDisplay.chooserTurn)

        table.go(QuestionSelected(last.id))
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(SkipQuestion)
        table.go(AnswerShown)
        assertNull(table.views().sharedDisplay.chooserTurn)
    }

    @Test
    fun `a new Chooser is announced only when the board opens or the host replaces a removed Chooser`() {
        val question = simple()
        val table = Table(pack(Theme("T", listOf(question, simple()))), "Alice", "Bob").start()
        val (alice, bob) = table.players
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(bob))
        table.go(HostAccepted())
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(AnswerShown)
        assertEquals(ChooserTurn(2, "Bob"), table.views().sharedDisplay.chooserTurn)

        table.go(PlayerLeft(bob))
        assertNull(table.views().sharedDisplay.chooserTurn)
        table.go(SelectActivePlayer(alice))
        assertEquals(ChooserTurn(3, "Alice"), table.views().sharedDisplay.chooserTurn)
    }

    @Test
    fun `only the host sees the correct option before the answer is shown`() {
        val question = question(answer = Answer.Select(listOf(Answer.Select.Option("A", "yes", correct = true))))
        val table = Table(question).start()

        table.go(QuestionSelected(question.id))
        assertEquals(Panel.Revealing("T", 100), table.views().sharedDisplay.panel)
        assertEquals(Panel.Revealing("T", 100), table.views().host.panel)

        table.go(QuestionRevealed)
        val views = table.views()
        assertTrue(assertIs<Panel.Question>(views.host.panel).revealCorrectOption)
        assertFalse(assertIs<Panel.Question>(views.sharedDisplay.panel).revealCorrectOption)
    }

    @Test
    fun `an image-only answer is previewed by the host until both windows show the answer`() {
        val image = Content.Media(Content.Type.Image, Content.Media.Source.Local(Path.of("answer.png")))
        val answer = Answer.Simple(right = emptyList(), wrong = emptyList(), contents = listOf(image))
        val question = question(Content.Text("Q"), answer = answer)
        val table = Table(question).start()
        val preview = QuestionDisplayItem.LocalImage("answer.png")

        table.go(QuestionSelected(question.id))
        assertEquals(listOf(preview), table.views().host.answerImages)
        assertIs<Panel.Revealing>(table.views().sharedDisplay.panel)

        for (event in listOf(QuestionRevealed, PlayerBuzzed(table.players.single()))) {
            table.go(event)
            val views = table.views()
            assertEquals(listOf(preview), views.host.answerImages)
            val prompt = listOf(ShownItem(QuestionDisplayItem.Text("Q")))
            assertEquals(prompt, assertIs<Panel.Question>(views.host.panel).items)
            assertEquals(prompt, assertIs<Panel.Question>(views.sharedDisplay.panel).items)
        }

        table.go(HostAccepted())
        val shown = table.views()
        assertTrue(shown.host.answerImages.isEmpty())
        assertEquals(listOf(ShownItem(preview)), assertIs<Panel.Answer>(shown.host.panel).items)
        assertEquals(listOf(ShownItem(preview)), assertIs<Panel.Answer>(shown.sharedDisplay.panel).items)
    }

    @Test
    fun `the host previews only images from a mixed answer in pack order`() {
        val answer = Answer.Simple(
            right = listOf("yes"),
            wrong = emptyList(),
            contents = listOf(image("first"), audio("clip"), Content.Text("Explanation"), image("second")),
        )
        val question = question(image("prompt"), answer = answer)
        val table = Table(question).start()
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)

        val host = table.views().host
        assertEquals(listOf(image("first").toDisplayItem(), image("second").toDisplayItem()), host.answerImages)
        assertEquals("Верно: yes", host.answerSummary?.first())
        assertNull(table.playback.view.media)
    }

    @Test
    fun `a Point Answer is marked on the first image for the host, and for the room once shown`() {
        val first = image("first")
        val point = Answer.Point(image = first, x = 0.5, y = 0.5, aspectRatio = 1.0, deviation = 0.1)
        val question = question(Content.Text("Where?"), first, image("second"), answer = point)
        val table = Table(question).start()
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)

        val playing = table.views()
        assertTrue(playing.host.answerImages.isEmpty())
        assertEquals(listOf(null, point, null), assertIs<Panel.Question>(playing.host.panel).items.map { it.point })
        assertTrue(assertIs<Panel.Question>(playing.sharedDisplay.panel).items.all { it.point == null })

        table.go(SkipQuestion)
        val shown = assertIs<Panel.Answer>(table.views().sharedDisplay.panel)
        assertEquals(listOf(ShownItem(QuestionDisplayItem.RemoteImage(URL("http://media.test/first.png")), point = point)), shown.items)
    }

    @Test
    fun `only the host sees the pack's wrong answers when the answer is shown`() {
        val question = question(Content.Text("Q"), answer = Answer.Simple(right = listOf("yes"), wrong = listOf("no")))
        val table = Table(question).start()
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)

        table.go(SkipQuestion)
        val views = table.views()
        assertEquals(listOf("no"), assertIs<Panel.Answer>(views.host.panel).wrongAnswers)
        assertEquals(emptyList(), assertIs<Panel.Answer>(views.sharedDisplay.panel).wrongAnswers)
    }

    @Test
    fun `a Chooser who fails keeps the Chooser mark alongside the Failed role`() {
        val question = simple()
        val table = Table(question, "Alice", "Bob").start()
        val (alice, bob) = table.players
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(alice))
        table.go(HostRejected)
        table.go(PlayerBuzzed(bob))

        val views = table.views()
        assertEquals(views.host.players, views.sharedDisplay.players)
        val (aliceView, bobView) = views.sharedDisplay.players
        assertEquals(QuestionRole.Failed, aliceView.role)
        assertTrue(aliceView.isChooser)
        assertEquals(QuestionRole.Answering, bobView.role)
        assertFalse(bobView.isChooser)
    }

    @Test
    fun `Host Pick offers only players the engine accepts, and none while paused`() {
        val question = simple()
        val table = Table(question, "Alice", "Bob", "Carol").start()
        val (alice, bob, carol) = table.players
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(alice))
        table.go(HostRejected)
        table.go(PlayerSkipped(bob))

        val live = assertIs<HostControls.Question>(table.views().host.controls)
        assertEquals(listOf(carol), live.picks.map { it.id })
        assertTrue(live.canPick)

        table.go(PauseTimer)
        val paused = table.views()
        assertFalse(assertIs<HostControls.Question>(paused.host.controls).canPick)
        assertEquals(TimerView(30, paused = true), assertIs<Panel.Question>(paused.sharedDisplay.panel).timer)
    }

    @Test
    fun `both windows show the answer timer while a player answers`() {
        val question = simple()
        val table = Table(question).start()
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        table.go(PlayerBuzzed(table.players.first()))

        val views = table.views()
        val expected = TimerView(20, paused = false)
        assertEquals(expected, assertIs<Panel.Question>(views.sharedDisplay.panel).timer)
        assertEquals(expected, assertIs<Panel.Question>(views.host.panel).timer)
        val controls = assertIs<HostControls.Answering>(views.host.controls)
        assertTrue(controls.canJudge)
        assertEquals(expected, controls.timer)
    }

    @Test
    fun `completed themes are hidden on both boards unless the host shows them`() {
        val played = simple()
        val open = simple()
        val table = Table(Theme("A", listOf(played)), Theme("B", listOf(open))).start()
        table.go(QuestionSelected(played.id))
        table.go(SkipQuestion)
        table.go(AnswerShown)

        val hidden = table.views()
        val board = assertIs<Panel.Board>(hidden.sharedDisplay.panel).board
        assertEquals(listOf("B"), board.themes.map { it.name })
        assertTrue(board.hasCompletedThemes)
        assertEquals(board, hidden.host.board)

        val shown = table.views(showCompleted = true)
        assertEquals(listOf("A", "B"), assertIs<Panel.Board>(shown.sharedDisplay.panel).board.themes.map { it.name })
    }

    @Test
    fun `the playing media is attached to its item and only the Shared Display owns the sound`() {
        val question = question(Content.Text("Listen"), audio("a"), audio("b"))
        val table = Table(question).start()
        table.go(QuestionSelected(question.id))
        table.go(QuestionRevealed)
        val slot = MediaSlot(index = 1, generation = 3, paused = false)

        val views = table.views(table.playback.view.copy(media = slot))
        val sharedDisplay = assertIs<Panel.Question>(views.sharedDisplay.panel)
        val host = assertIs<Panel.Question>(views.host.panel)
        assertEquals(listOf(null, null, slot), sharedDisplay.items.map { it.media })
        assertEquals(listOf(null, null, slot), host.items.map { it.media })
        assertTrue(sharedDisplay.ownsSound)
        assertFalse(host.ownsSound)
    }

    @Test
    fun `the host can remove players between questions but not the last one once the game started`() {
        val question = simple()
        val alone = Table(question)
        assertTrue(alone.views().host.canRemovePlayers)
        alone.start()
        assertFalse(alone.views().host.canRemovePlayers)

        val pair = Table(question, "Alice", "Bob").start()
        assertTrue(pair.views().host.canRemovePlayers)
        pair.go(QuestionSelected(question.id))
        assertFalse(pair.views().host.canRemovePlayers)
    }

    @Test
    fun `all themes final selects directly and refreshes both audiences after a player loses their stake`() {
        val settings = GameSettings(
            timers = mapOf(GameTimerSetting.ANNOUNCEMENT to 0, GameTimerSetting.INTRODUCTION to 0),
            playAllThemes = true, everyonePlays = false,
        )
        val table = finalTable(settings, listOf(100, 100, 0), "First", "Second", "Third")
        val alice = table.players.first()
        table.checkProgress(1, 3)
        assertEquals(listOf("P0", "P1"), table.controls.actions.filter { it.event is PickRemover }.map { it.label })
        assertTrue(table.controls.prompt.contains("выбирает тему"))
        assertTrue(table.controls.actions.none { it.event is SkipFinalQuestion })
        table.act("P0")
        table.panels.forEach { assertEquals("P0 выбирает тему", assertIs<Panel.FinalSetup>(it).heading) }
        assertTrue(table.controls.prompt.contains("Выберите тему за игрока P0"))
        table.act("2. Second")

        table.checkProgress(1, 3)
        table.panels.forEach { assertEquals(listOf("Second"), assertIs<Panel.FinalSetup>(it).themes) }
        assertNull(table.views().host.answerSummary)
        table.go(ConfirmStake(table.finalStep, alice, 100))
        assertEquals("Ставки · Готовы: 1 / 2", table.controls.prompt)
        table.checkRoles(QuestionRole.Ready, null, null)
        table.act("Завершить приём ставок")
        table.checkProgress(1, 3)
        table.panels.forEach { assertEquals("Second", assertIs<Panel.Question>(it).theme) }
        table.go(WriteFinalAnswer(table.finalStep, alice, 1, "Private text", submit = true))
        assertFalse(table.views().toString().contains("Private text"))
        assertEquals("Ответы · Готовы: 1 / 2", table.controls.prompt)
        table.checkRoles(QuestionRole.Ready, null, null)

        table.act("Завершить приём ответов")
        table.checkProgress(1, 3)
        table.panels.forEach { assertEquals(Panel.FinalReview("P0", "Private text", null, null), it) }
        assertTrue(table.controls.actions.none { it.event is SkipFinal || it.event is SkipFinalQuestion })
        table.go(checkNotNull(table.controls.judgment).reject())
        table.act("Следующий игрок")
        table.panels.forEach { assertEquals(Panel.FinalReview("P1", "Нет ответа", 1, -1), it) }
        table.act("Показать правильный ответ")
        table.checkProgress(1, 3)
        table.panels.forEach { assertIs<Panel.Answer>(it) }
        table.act("Продолжить")

        table.checkProgress(2, 3)
        val remaining = listOf("1. First", "3. Third")
        table.panels.forEach {
            val setup = assertIs<Panel.FinalSetup>(it)
            assertEquals("P1 выбирает тему", setup.heading)
            assertEquals(remaining, setup.themes)
        }
        assertEquals(remaining, table.controls.actions.filter { it.event is HostSelectFinalTheme }.map { it.label })
        table.act("3. Third")
        assertEquals("Ставки · Готовы: 0 / 1", table.controls.prompt)
        table.act("Пауза")
        table.act("Пропустить вопрос")
        table.checkProgress(3, 3)
        table.panels.forEach { assertEquals(listOf("First"), assertIs<Panel.FinalSetup>(it).themes) }
        table.act("Завершить приём ставок")
        table.go(WriteFinalAnswer(table.finalStep, table.players[1], 1, "Only answer", submit = true))
        assertEquals("P1 · 1 / 1", table.controls.prompt)
        table.panels.forEach { assertEquals("Only answer", assertIs<Panel.FinalReview>(it).answer) }
    }

    @Test
    fun `paused skip replaces the current announcement or live question and skip final leaves both windows`() {
        for (announcement in listOf(0, 2)) {
            val settings = GameSettings(mapOf(GameTimerSetting.ANNOUNCEMENT to announcement), playAllThemes = true)
            val table = finalTable(settings, listOf(0), "First", "Second")
            table.act("1. First")
            table.checkProgress(1, 2)
            table.act("Пауза")
            table.act("Пропустить вопрос")
            table.checkProgress(2, 2)
            table.panels.forEach {
                if (announcement == 0) {
                    assertEquals(listOf(ShownItem(QuestionDisplayItem.Text("Second prompt"))), assertIs<Panel.Question>(it).items)
                } else {
                    assertEquals(listOf("Second"), assertIs<Panel.FinalSetup>(it).themes)
                }
            }
            table.act("Пауза")
            table.act("Пропустить финал")
            table.panels.forEach { assertIs<Panel.FinalStandings>(it) }
        }
    }

    @Test
    fun `classic final still removes themes and can only skip the entire final`() {
        val table = finalTable(GameSettings(), listOf(10), "First", "Last")
        table.panels.forEach { assertEquals("P0 исключает тему", assertIs<Panel.FinalSetup>(it).heading) }
        assertIs<HostRemoveTheme>(table.controls.actions.single { it.label == "1. First" }.event)
        table.act("1. First")
        table.panels.forEach { assertEquals(listOf("Last"), assertIs<Panel.FinalSetup>(it).themes) }
        assertTrue(table.controls.actions.none { it.event is SkipFinalQuestion })
        table.act("Пропустить финал")
        table.panels.forEach { assertIs<Panel.FinalStandings>(it) }
    }

    private fun finalTable(settings: GameSettings, scores: List<Int>, vararg names: String): Table {
        val round = Round("Final", RoundType.Final, names.map { Theme(it, listOf(question(Content.Text("$it prompt")))) })
        return Table(Package("Pack", "", emptyList(), "", listOf(round)), *Array(scores.size) { "P$it" }).apply {
            go(ConfigureGame(settings))
            scores.forEachIndexed { i, score -> go(AdjustPlayerScore(players[i], score)) }
            go(StartGame)
        }
    }

    private val Table.controls get() = assertIs<HostControls.Final>(views().host.controls)
    private val Table.finalStep get() = checkNotNull(engine.state.finalRound).step
    private val Table.panels get() = views().let { listOf(it.host.panel, it.sharedDisplay.panel) }

    private fun Table.act(label: String) = go(controls.actions.single { it.label == label }.event)

    private fun Table.checkProgress(number: Int, total: Int) {
        val expected = "Финал · Вопрос $number из $total"
        val views = views()
        assertEquals(expected, views.host.panelTitle)
        assertEquals(expected, views.sharedDisplay.header)
    }

    private fun Table.checkRoles(vararg expected: QuestionRole?) {
        val views = views()
        for (players in listOf(views.host.players, views.sharedDisplay.players)) {
            assertEquals(expected.toList(), players.map { it.role })
        }
    }

    /**
     * A started-or-not game over a one-round pack; the first player joined is made Chooser on [start].
     * A real [QuestionPlayback] resolves the content on screen; its timers never run, because
     * nothing advances its scheduler, so tests drive every event themselves.
     */
    private class Table(pack: Package?, vararg names: String) {
        constructor(question: Question<*>, vararg names: String) :
            this(pack(Theme("T", listOf(question))), *names.ifEmpty { arrayOf("Alice") })

        constructor(vararg themes: Theme) : this(pack(*themes), "Alice")

        val engine = GameEngine(pack ?: Package(name = "p", logo = "", tags = emptyList(), author = "", rounds = emptyList()))
        val playback = QuestionPlayback(engine, TestScope())

        init {
            engine.addListener(playback::onTransition)
            names.forEach { go(PlayerJoined(it)) }
        }

        val players get() = engine.state.players.map { it.id }

        fun go(event: GameEvent) {
            assertTrue(engine.process(event).isRight(), "$event rejected in ${engine.phase}")
        }

        fun start() = apply {
            go(StartGame)
            go(SelectActivePlayer(players.first()))
        }

        fun views(playback: PlaybackView = this.playback.view, showCompleted: Boolean = false) =
            audienceViews(engine.state, engine.phase, playback, joinUrl = JOIN_URL, showCompleted = showCompleted)
    }

    private companion object {
        const val JOIN_URL = "http://host.test:8080"

        fun pack(vararg themes: Theme) = Package(
            name = "p",
            logo = "",
            tags = emptyList(),
            author = "",
            rounds = listOf(Round("R", RoundType.Simple, themes.toList())),
        )

        fun simple() = question(Content.Text("Q"))

        fun question(
            vararg contents: Content,
            answer: Answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
        ) = Question(price = 100, type = Question.Type.Simple, contents = contents.toList(), answer = answer)

        fun image(name: String) = Content.Media(Content.Type.Image, Content.Media.Source.Remote(URL("http://media.test/$name.png")))
        fun audio(name: String) = Content.Media(Content.Type.Audio, Content.Media.Source.Remote(URL("http://media.test/$name.mp3")))
    }
}
