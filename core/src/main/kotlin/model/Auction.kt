package com.sick.model

import java.util.UUID

enum class AuctionStage { BIDDING, TIE, WINNER, ANSWER, RESULT }

data class AuctionAction(val playerId: UUID, val amount: Int?, val allIn: Boolean)

data class Auction(
    val price: Int,
    val step: Int,
    val stage: AuctionStage = AuctionStage.BIDDING,
    val turnId: UUID = UUID.randomUUID(),
    val bidderId: UUID? = null,
    val tiedIds: List<UUID> = emptyList(),
    val leaderId: UUID? = null,
    val bid: Int? = null,
    val allIn: Boolean = false,
    val history: List<AuctionAction> = emptyList(),
    val delta: Int? = null,
    private val limits: Map<UUID, Int> = emptyMap(),
    // First circuit: break equal scores only when reached. Subsequent circuits
    // rotate in actual bidding order, with the leading bidder always last.
    private val unvisited: List<UUID> = emptyList(),
    private val rotation: List<UUID> = emptyList(),
) {
    val canPass get() = bidderId != null && bid != null
    val maximum get() = bidderId?.let { limits.getValue(it) } ?: 0
    val minimum: Int get() {
        if (allIn) return maximum
        val floor = bid?.let { it.toLong() + step } ?: price.toLong()
        return minOf(Math.ceilDiv(floor, step.toLong()) * step, maximum.toLong()).toInt()
    }

    fun accepts(amount: Int): Boolean = bidderId != null && amount in minimum..maximum &&
        (amount == maximum || amount % step == 0)

    internal fun turn(id: UUID) = copy(
        stage = AuctionStage.BIDDING, turnId = UUID.randomUUID(), bidderId = id, tiedIds = emptyList(),
    )

    /** Only the forced opening and the opening timeout may bypass ordinary bid validation. */
    internal fun decide(amount: Int?, forced: Boolean = false): Auction {
        val actor = checkNotNull(bidderId)
        val action = AuctionAction(actor, amount, !forced && amount == maximum)
        val leading = amount ?: checkNotNull(bid)
        fun survives(id: UUID) = id != actor && limits.getValue(id) > leading
        val pending = unvisited.filter(::survives)
        val queue = if (amount == null) rotation - actor else rotation.filter(::survives) + actor
        val next = copy(
            bidderId = null, leaderId = if (amount == null) leaderId else actor, bid = leading,
            allIn = if (amount == null) allIn else action.allIn,
            history = history + action, unvisited = pending, rotation = queue,
        )
        if (pending.isEmpty()) {
            return if (queue.size == 1) next.copy(stage = AuctionStage.WINNER, turnId = UUID.randomUUID())
            else next.turn(queue.first())
        }
        val group = pending.takeWhile { limits[it] == limits[pending.first()] }
        return if (group.size == 1) next.turn(group.first())
        else next.copy(stage = AuctionStage.TIE, turnId = UUID.randomUUID(), tiedIds = group)
    }

    companion object {
        internal fun open(price: Int, round: Round, players: List<Player>, chooser: UUID): Auction {
            val lowest = round.themes.asSequence().flatMap { it.questions }.map { it.price }
                .filter { it > 0 }.minOrNull() ?: 1
            var step = 1
            while (step <= lowest / 10) step *= 10
            val eligible = players.filter { it.id != chooser && it.score > price }.sortedBy { it.score }
            val opening = Auction(
                price, step, bidderId = chooser,
                limits = players.associate { it.id to it.score },
                unvisited = eligible.map { it.id },
            )
            return if (opening.maximum <= price) opening.decide(price, forced = true) else opening
        }
    }
}
