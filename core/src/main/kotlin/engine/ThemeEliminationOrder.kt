package com.sick.engine

import com.sick.model.Player
import java.util.UUID

sealed interface ThemeTurnOrder {
    val candidates: List<UUID>
    fun pick(id: UUID): ThemeTurnOrder
}

private fun scoreGroups(players: List<Player>) = players.sortedBy { it.score }
    .groupBy({ it.score }, { it.id }).values.toList()

/** Count backwards from the last (leader) slot, wrapping around the frozen ascending cycle. */
internal data class ThemeEliminationOrder(
    private val slots: List<List<UUID>>,
    private val turnsLeft: Int,
    private val chosen: Map<Int, UUID> = emptyMap(),
) : ThemeTurnOrder {
    private val slot get() = Math.floorMod(-turnsLeft, slots.size)

    override val candidates: List<UUID>
        get() = chosen[slot]?.let { listOf(it) } ?: slots[slot].filterNot { it in chosen.values }

    override fun pick(id: UUID) = copy(chosen = chosen + (slot to id))
    fun advance() = copy(turnsLeft = turnsLeft - 1)

    companion object {
        fun freeze(players: List<Player>, turns: Int) = ThemeEliminationOrder(
            scoreGroups(players).flatMap { group -> List(group.size) { group } }, turns,
        )
    }
}

/** Keep the current cycle's score order, dropping ineligible players. Re-rank only on wrap. */
internal data class ThemeSelectionOrder(
    private val groups: List<List<UUID>>,
    override val candidates: List<UUID> = groups.first(),
) : ThemeTurnOrder {
    override fun pick(id: UUID) = copy(candidates = listOf(id))

    fun advance(eligible: List<Player>): ThemeSelectionOrder {
        val played = candidates.single()
        val remaining = groups.mapNotNull { group ->
            group.filter { id -> id != played && eligible.any { it.id == id } }.ifEmpty { null }
        }
        return ThemeSelectionOrder(remaining.ifEmpty { scoreGroups(eligible) })
    }

    companion object {
        fun freeze(players: List<Player>) = ThemeSelectionOrder(scoreGroups(players))
    }
}
