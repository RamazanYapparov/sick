package com.sick.event

import java.util.UUID

sealed interface AuctionEvent : GameEvent {
    val turnId: UUID
}

data class AuctionBid(val playerId: UUID, override val turnId: UUID, val amount: Int) : AuctionEvent
data class AuctionPass(val playerId: UUID, override val turnId: UUID) : AuctionEvent
data class ChooseBidder(val playerId: UUID, override val turnId: UUID) : AuctionEvent
data class AuctionTick(override val turnId: UUID) : AuctionEvent
data class AuctionExpired(override val turnId: UUID) : AuctionEvent
