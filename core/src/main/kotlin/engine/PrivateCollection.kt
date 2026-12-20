package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import java.util.UUID

/** Shared private stakes, draft locking, review ordering and settlement; owns no round lifecycle. */
internal object PrivateCollection {
    fun limits(players: List<Player>, roster: List<UUID>): Map<UUID, Int> =
        roster.associateWith { id -> checkNotNull(players.find { it.id == id }).score.coerceAtLeast(1) }

    fun commitments(roster: List<UUID>, stakes: Map<UUID, Int>) = roster.associateWith { stakes[it] ?: 1 }

    fun lock(roster: List<UUID>, answers: Map<UUID, FinalAnswer>) =
        roster.associateWith { (answers[it] ?: FinalAnswer()).copy(locked = true) }

    fun order(players: List<Player>, roster: List<UUID>): List<UUID> =
        roster.sortedBy { id -> checkNotNull(players.find { it.id == id }).score }

    fun answer(state: GameState, previous: FinalAnswer, event: FinalAnswerEvent): FinalAnswer? {
        if (previous.locked || event.version != previous.version + 1) return null
        return when (event) {
            is SubmitFinalPoint -> if (state.acceptsPoint(event.questionId, event.point))
                FinalAnswer(version = event.version, locked = true, point = event.point) else null
            is SubmitFinalOption -> if (state.option(event.questionId, event.optionId) != null)
                FinalAnswer(version = event.version, locked = true, optionId = event.optionId) else null
            is WriteFinalAnswer -> if (state.currentQuestion?.answer is Answer.Simple && event.text.length <= MAX_FINAL_TEXT)
                FinalAnswer(event.text, event.version, event.submit) else null
        }
    }

    fun settle(players: List<Player>, id: UUID, amount: Int, correct: Boolean, multiplier: ScoreMultiplier): Pair<List<Player>, Int> {
        val delta = if (correct) multiplier.applyTo(amount) else -amount
        return players.map { player ->
            if (player.id != id) player else player.copy(
                score = player.score + delta, stats = player.stats.recordAnswer(correct),
            )
        } to delta
    }
}
