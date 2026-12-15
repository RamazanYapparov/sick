package com.sick.engine

import com.sick.model.Player
import java.util.UUID

/** Count backwards from the last (leader) slot, wrapping around the frozen ascending cycle. */
data class ThemeEliminationOrder(
    private val slots: List<List<UUID>>,
    private val chosen: Map<Int, UUID> = emptyMap(),
) {
    private fun slot(turnsLeft: Int) = Math.floorMod(-turnsLeft, slots.size)

    fun candidates(turnsLeft: Int): List<UUID> {
        val index = slot(turnsLeft)
        chosen[index]?.let { return listOf(it) }
        return slots[index].filterNot { it in chosen.values }
    }

    fun pick(turnsLeft: Int, id: UUID) = copy(chosen = chosen + (slot(turnsLeft) to id))

    companion object {
        fun freeze(players: List<Player>): ThemeEliminationOrder {
            val eligible = players.filter { it.score > 0 }.ifEmpty { players }
            val groups = eligible.sortedBy { it.score }.groupBy({ it.score }, { it.id })
            return ThemeEliminationOrder(groups.values.flatMap { group -> List(group.size) { group } })
        }
    }
}
