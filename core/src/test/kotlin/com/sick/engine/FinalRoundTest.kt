package com.sick.engine

import com.sick.event.*
import com.sick.model.*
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

    private fun game(themes: Int, vararg scores: Int): GameEngine {
        val pack = minimalPackage(3)
        val rounds = pack.rounds.mapIndexed { i, round ->
            if (i == 2) round else round.copy(type = RoundType.Final, themes = List(themes) { round.themes.single() })
        }
        return GameEngine(pack.copy(rounds = rounds), chooseTheme = { it.last() }).apply {
            scores.forEachIndexed { i, score ->
                accept(PlayerJoined("Player $i"))
                accept(AdjustPlayerScore(state.players.last().id, score))
            }
            accept(StartGame)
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
