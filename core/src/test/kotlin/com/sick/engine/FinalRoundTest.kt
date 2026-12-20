package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.model.GameTimerSetting.*
import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import com.sick.test.minimalPackage
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import kotlin.test.*

class FinalRoundTest {
    private val GameEngine.f get() = checkNotNull(state.finalRound)
    private fun GameEngine.accept(event: GameEvent) = assertTrue(process(event).isRight(), event::class.simpleName)
    private fun GameEngine.reject(event: GameEvent) = assertTrue(process(event).isLeft(), event::class.simpleName)
    private fun GameEngine.tick(n: Int = f.seconds) = repeat(n) { accept(FinalTick(f.step, f.seconds)) }

    private fun game(themes: Int, vararg scores: Int, settings: GameSettings = GameSettings()): GameEngine {
        val pack = minimalPackage(3)
        val rounds = pack.rounds.mapIndexed { i, round ->
            if (i == 2) round else round.copy(type = RoundType.Final, themes = List(themes) { round.themes.single() })
        }
        return GameEngine(pack.copy(rounds = rounds), chooseTheme = { it.last() }).apply {
            scores.forEachIndexed { i, score ->
                accept(PlayerJoined("Player $i"))
                accept(AdjustPlayerScore(state.players.last().id, score))
            }
            accept(ConfigureGame(settings))
            accept(StartGame)
        }
    }

    @Test fun `a restricted final skips empty rosters and admits only positive scores at entry`() {
        val settings = GameSettings(everyonePlays = false)
        with(game(2, -5, 0, settings = settings)) {
            assertEquals(GamePhase.RoundEnd, phase)
            assertTrue(state.isRoundComplete)
            assertNull(state.finalRound)
            accept(AdjustPlayerScore(state.players.first().id, 6))
            accept(NextRound)
            val (player, observer) = state.players.map { it.id }
            assertEquals(listOf(player), f.roster)
            reject(SelectFinalTheme(f.step, player, 0))
            reject(RemoveTheme(f.step, observer, 0))
            accept(RemoveTheme(f.step, player, 0))
            assertEquals(GamePhase.RevealingFinalQuestion, phase)
            reject(SkipFinalQuestion(f.step))
            tick()
            reject(WriteFinalAnswer(f.step, observer, 1, "ignored", true))
            accept(CloseAnswers(f.step))
            assertEquals(listOf(player), f.reviewOrder)
            tick()
            assertEquals(listOf(0, 0), state.players.map { it.score })
            assertEquals(0, state.players.last().stats.wrong)
        }
        with(game(3, -5, 20, settings = GameSettings(everyoneChooses = true))) {
            assertEquals(state.players.first().id, f.remover)
            accept(HostRemoveTheme(f.step, 0))
            assertEquals(state.players.last().id, f.remover)
        }
    }

    @Test fun `selection advances a frozen cycle then reorders by current score and never repeats themes`() {
        val settings = GameSettings(playAllThemes = true, everyoneChooses = true, timers = mapOf(FINAL_THEME to 1))
        with(game(6, -1, -1, 10, settings = settings)) {
            val (a, b, c) = f.roster
            assertEquals(listOf(a, b), f.candidates)
            assertEquals(0, f.seconds)
            reject(SkipFinalQuestion(f.step))
            reject(PickRemover(f.step, c))
            accept(PickRemover(f.step, b))
            reject(RemoveTheme(f.step, b, 2))
            reject(HostRemoveTheme(f.step, 2))
            reject(SelectFinalTheme(f.step, a, 2))
            val step = f.step
            accept(SelectFinalTheme(step, b, 2))
            assertEquals(listOf(2), f.themes)
            assertEquals(GamePhase.FinalBetting, phase)
            accept(AdjustPlayerScore(a, 50))
            accept(PauseFinal(f.step, true))
            accept(SkipFinalQuestion(f.step))
            assertFalse(state.isTimerPaused)
            assertEquals(a, f.remover)
            assertEquals(listOf(0, 1, 3, 4, 5), f.themes)
            assertEquals(2, f.questionNumber)
            assertEquals(6, f.totalQuestions)
            reject(SelectFinalTheme(step, b, 0))
            reject(HostSelectFinalTheme(f.step, 2))
            tick(1)
            assertEquals(listOf(5), f.themes)
            accept(SkipFinalQuestion(f.step))
            for ((i, expected) in listOf(c, b, c).withIndex()) {
                assertEquals(expected, f.remover)
                accept(HostSelectFinalTheme(f.step, f.themes.first()))
                accept(CloseBetting(f.step))
                assertEquals(GamePhase.RevealingFinalQuestion, phase)
                accept(SkipFinalQuestion(f.step))
                assertEquals(i + 4, f.questionNumber)
            }
            assertEquals(listOf(4), f.themes)
            assertEquals(GamePhase.FinalBetting, phase)
            accept(SkipFinalQuestion(f.step))
            assertEquals(GamePhase.RoundEnd, phase)
            assertTrue(state.players.all { it.stats == PlayerStats() })
        }
    }

    @Test fun `all themes resets private input and excludes players who lose their last point`() {
        val settings = GameSettings(playAllThemes = true, everyonePlays = false, timers = mapOf(
            FINAL_STAKE to 2, ANNOUNCEMENT to 0, FINAL_ANSWER to 3, INTRODUCTION to 0,
        ))
        with(game(4, 1, 2, 3, settings = settings)) {
            val (a, b, c) = f.roster
            accept(SelectFinalTheme(f.step, a, 0))
            assertEquals(2, f.seconds)
            accept(ConfirmStake(f.step, b, 2))
            tick()
            assertEquals(3, f.seconds)
            val old = f.step
            accept(WriteFinalAnswer(old, c, 1, "saved", false))
            tick()
            assertEquals(ReviewStage.Outcome, f.stage)
            reject(SkipFinalQuestion(f.step))
            accept(AdvanceReview(f.step))
            assertEquals(b, f.reviewing)
            accept(AdvanceReview(f.step))
            assertEquals(ReviewStage.Answer, f.stage)
            accept(JudgeFinalAnswer(f.step, true))
            accept(AdvanceReview(f.step))
            reject(SkipFinalQuestion(f.step))
            accept(EndFinal(f.step))
            assertEquals(listOf(c), f.roster)
            assertEquals(c, f.remover)
            assertTrue(f.answers.isEmpty() && f.stakes.isEmpty())
            assertNull(state.currentQuestion)
            accept(SelectFinalTheme(f.step, c, 2))
            reject(ConfirmStake(f.step, b, 1))
            assertEquals(mapOf(c to 4), f.limits)
            accept(ConfirmStake(f.step, c, 4))
            reject(WriteFinalAnswer(old, c, 2, "stale", true))
            accept(WriteFinalAnswer(f.step, c, 1, "fresh", true))
            accept(JudgeFinalAnswer(f.step, false))
            accept(AdvanceReview(f.step))
            accept(EndFinal(f.step))
            assertEquals(GamePhase.RoundEnd, phase)
            assertTrue(state.players.all { it.score == 0 })
        }
    }

    @Test fun `skipped private collection cannot leak into the last automatic theme`() {
        val settings = GameSettings(playAllThemes = true, timers = mapOf(ANNOUNCEMENT to 0))
        with(game(2, 0, -1, settings = settings)) {
            val actor = f.remover!!
            accept(SelectFinalTheme(f.step, actor, 0))
            val old = f.step
            accept(WriteFinalAnswer(old, actor, 1, "discard", false))
            accept(SkipFinalQuestion(old))
            assertEquals(GamePhase.FinalAnswering, phase)
            assertEquals(2, f.questionNumber)
            assertTrue(f.answers.isEmpty())
            assertNull(previousState.finalRound)
            reject(CloseAnswers(old))
            accept(SkipFinal(f.step))
            assertEquals(GamePhase.RoundEnd, phase)
        }
    }

    @Test fun `rotated order survives score edits and duplicate names`() = with(game(5, -1, 100, 300, 700)) {
        val (a, b, c, d) = state.players.map { it.id }
        accept(AdjustPlayerScore(a, 1000))
        reject(PlayerLeft(c))
        reject(PlayerJoined("Late"))
        reject(PlayerBuzzed(b))
        reject(PlayerSkipped(a))
        reject(RemoveTheme(f.step, a, 0))
        listOf(d, b, c, d).forEachIndexed { i, id ->
            assertEquals(id, f.remover)
            val step = f.step
            accept(RemoveTheme(step, id, i))
            reject(HostRemoveTheme(step, i + 1))
            reject(FinalTick(step, 30))
        }
        assertEquals(listOf(4), f.themes)
        assertEquals(GamePhase.FinalBetting, phase)
        assertEquals(999, f.limits[a])
    }

    @Test fun `host resolves tied slots once and timeouts choose from remaining themes`() = with(game(6, -1, 0, 0)) {
        val (a, b, c) = state.players.map { it.id }
        assertEquals(0, f.seconds)
        reject(PickRemover(f.step, a))
        reject(HostRemoveTheme(f.step, 1))
        accept(PickRemover(f.step, c))
        listOf(c, b, a, c, b).forEach { id ->
            assertEquals(id, f.remover)
            assertEquals(30, f.seconds)
            tick()
        }
        assertEquals(listOf(0), f.themes)
        assertEquals(GamePhase.RevealingFinalQuestion, phase)
        assertTrue(f.stakes.values.all { it == 1 })
    }

    @Test fun `host phone and expiry race can only remove one theme even with one eligible player`() = with(game(3, 1, -10)) {
        tick(29)
        val old = f.step
        val events = listOf(HostRemoveTheme(old, 0), RemoveTheme(old, f.roster.first(), 1), FinalTick(old, 1))
        assertEquals(1, race(events))
        assertEquals(2, f.themes.size)
        assertEquals(30, f.seconds)
    }

    private fun GameEngine.race(events: List<GameEvent>): Int {
        val barrier = CyclicBarrier(events.size)
        val ok = BooleanArray(events.size)
        events.mapIndexed { i, e -> thread { barrier.await(); ok[i] = process(e).isRight() } }.forEach { it.join() }
        return ok.count { it }
    }

    @Test fun `frozen stakes versioned drafts and ordered judgments`() = with(game(1, 10, 20, 1, 30)) {
        val (a, b, c, d) = f.roster
        assertNull(state.currentQuestion)
        assertEquals(mapOf(c to 1), f.stakes)
        accept(AdjustPlayerScore(a, 10))
        reject(ConfirmStake(f.step, a, 0))
        reject(ConfirmStake(f.step, a, 11))
        accept(ConfirmStake(f.step, a, 10))
        reject(ConfirmStake(f.step, a, 1))
        reject(ConfirmStake(f.step, c, 1))
        accept(ConfirmStake(f.step, b, 1))
        accept(CloseBetting(f.step))
        assertEquals(1, f.stakes[d])
        assertNull(state.currentQuestion)
        tick()
        val step = f.step
        accept(WriteFinalAnswer(step, a, 1, "alpha", false))
        reject(WriteFinalAnswer(step, a, 1, "old tab", false))
        reject(WriteFinalAnswer(step, a, 2, "x".repeat(513), false))
        accept(WriteFinalAnswer(step, b, 1, "draft", false))
        accept(WriteFinalAnswer(step, b, 2, "submitted", true))
        reject(WriteFinalAnswer(step, b, 3, "changed", false))
        accept(WriteFinalAnswer(step, c, 1, "discard", false))
        accept(WriteFinalAnswer(step, c, 2, "  ", false))
        accept(CloseAnswers(step))
        assertEquals(listOf(c, a, b, d), f.reviewOrder)
        reject(SkipFinal(f.step))
        reject(JudgeFinalAnswer(f.step, true))
        tick(1)
        assertEquals(-1, f.scoreChange)
        reject(JudgeFinalAnswer(f.step, true))
        accept(AdvanceReview(f.step))
        accept(AdjustPlayerScore(a, 100))
        assertEquals(a, f.reviewing)
        tick(1)
        assertEquals("alpha", f.answers[a]?.text)
        reject(HostAccepted())
        val verdict = JudgeFinalAnswer(f.step, true)
        accept(verdict)
        reject(verdict)
        accept(AdjustPlayerScore(a, -5))
        assertEquals(125, state.findPlayer(a)?.score)
        assertEquals(10, f.scoreChange)
        assertEquals(100, state.findPlayer(a)?.stats?.accuracyPercent)
        assertNull(state.findPlayer(a)?.stats?.averageReactionMillis)
        accept(AdvanceReview(f.step))
        tick(1)
        assertEquals("submitted", f.answers[b]?.text)
        accept(JudgeFinalAnswer(f.step, false))
        accept(AdvanceReview(f.step))
        tick(1)
        accept(AdvanceReview(f.step))
        assertEquals(GamePhase.ShowingFinalAnswer, phase)
        accept(EndFinal(f.step))
        assertNull(state.finalRound)
        assertNull(previousState.finalRound)
        assertEquals(GamePhase.RoundEnd, phase)
        accept(NextRound)
        reject(ConfirmStake(step, a, 1))
        accept(SkipFinal(f.step))
        accept(NextRound)
        assertEquals(GamePhase.ChoosingPlayer, phase)
        assertEquals(0, state.findPlayer(a)?.stats?.skipVotes)
        assertEquals(123L, PlayerStats().recordAnswer(true, 123).recordAnswer(false).averageReactionMillis)
    }

    @Test fun `multipliers scale only accepted stakes and each player gets a fresh reveal timer`() = with(game(1, 7, 7, 7)) {
        val players = f.roster
        players.forEach { accept(ConfirmStake(f.step, it, 7)) }
        tick()
        players.forEach { accept(WriteFinalAnswer(f.step, it, 1, "answer", true)) }
        val firstStep = f.step
        for ((index, delta) in listOf(4, 14, -7).withIndex()) {
            val id = players[index]
            assertEquals(id, f.reviewing)
            assertEquals(1, f.seconds)
            if (index > 0) reject(FinalTick(firstStep, 1))
            reject(JudgeFinalAnswer(f.step, true))
            tick(1)
            assertEquals(ReviewStage.Answer, f.stage)
            assertEquals(0, f.seconds)
            val multiplier = if (index == 0) ScoreMultiplier.HALF else ScoreMultiplier.DOUBLE
            val verdict = JudgeFinalAnswer(f.step, correct = index != 2, multiplier = multiplier)
            accept(verdict)
            reject(verdict)
            assertEquals(7, f.stakes[id])
            assertEquals(delta, f.scoreChange)
            val player = state.findPlayer(id)!!
            assertEquals(7 + delta, player.score)
            assertEquals(1, player.stats.correct + player.stats.wrong)
            assertNull(player.stats.averageReactionMillis)
            accept(AdvanceReview(f.step))
        }
        assertEquals(GamePhase.ShowingFinalAnswer, phase)
    }

    @Test fun `pause invalidates old ticks and commands and skip discards submissions`() = with(game(1, 5, 0)) {
        val a = f.roster.first()
        val old = f.step
        accept(PauseFinal(old, true))
        reject(FinalTick(f.step, 30))
        reject(ConfirmStake(f.step, a, 1))
        accept(PauseFinal(f.step, false))
        reject(FinalTick(old, 30))
        accept(ConfirmStake(f.step, a, 5))
        tick()
        accept(WriteFinalAnswer(f.step, a, 1, "secret", true))
        accept(SkipFinal(f.step))
        assertNull(state.finalRound)
        assertNull(state.currentQuestion)
        assertEquals(5, state.players.first().score)
        assertTrue(state.players.all { it.stats == PlayerStats() })
    }

    @Test fun `last submit and timeout settle collection once`() = with(game(1, 5)) {
        tick()
        tick()
        val a = f.roster.single()
        accept(WriteFinalAnswer(f.step, a, 1, "old", false))
        tick(44)
        assertEquals(1, race(listOf(WriteFinalAnswer(f.step, a, 2, "new", true), FinalTick(f.step, 1))))
        assertEquals(GamePhase.FinalReview, phase)
        assertTrue(f.answers.getValue(a).locked)
        assertTrue(f.answers.getValue(a).text in listOf("old", "new"))
    }
}
