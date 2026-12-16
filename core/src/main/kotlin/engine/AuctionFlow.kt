package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import java.util.UUID

internal fun GameState.startAuction(): GameState = withAuctionTurn(
    Auction.open(checkNotNull(currentQuestion).price, checkNotNull(currentRound), players, checkNotNull(activePlayerId))
)

/** Called under the engine lock. An invalid or superseded command has no effect. */
internal fun GameState.advanceAuction(event: AuctionEvent): GameState? {
    val current = checkNotNull(auction)
    if (event.turnId != current.turnId || (timerRemaining == 0 && event !is AuctionExpired)) return null
    val next = when (event) {
        is AuctionTick -> return copy(timerRemaining = (timerRemaining - 1).coerceAtLeast(0))
        is AuctionBid -> {
            if (event.playerId != current.bidderId || !current.accepts(event.amount)) return null
            current.decide(event.amount)
        }
        is AuctionPass -> {
            if (event.playerId != current.bidderId || !current.canPass) return null
            current.decide(null)
        }
        is ChooseBidder -> {
            if (event.playerId !in current.tiedIds) return null
            current.turn(event.playerId)
        }
        is AuctionExpired -> when (current.stage) {
            AuctionStage.TIE -> current.turn(current.tiedIds.random())
            AuctionStage.BIDDING -> current.decide(if (current.canPass) null else current.price)
            AuctionStage.WINNER -> return copy(
                auction = current.copy(stage = AuctionStage.ANSWER, turnId = UUID.randomUUID()),
                answerAttempt = AnswerAttempt(checkNotNull(current.leaderId)),
                auctionMediaHold = true, timerRemaining = 0, answerTimerRemaining = 25,
            )
            AuctionStage.ANSWER, AuctionStage.RESULT -> return null
        }
    }
    return withAuctionTurn(next)
}

private fun GameState.withAuctionTurn(next: Auction): GameState {
    val won = next.stage == AuctionStage.WINNER
    return copy(
        auction = next,
        activePlayerId = if (won) next.leaderId else activePlayerId,
        timerRemaining = if (won) 3 else 30,
        answerTimerRemaining = 0,
    )
}

internal fun GameState.settleAuction(multiplier: ScoreMultiplier?): GameState {
    val current = checkNotNull(auction)
    val amount = checkNotNull(current.bid)
    val delta = multiplier?.applyTo(amount) ?: -amount
    return copy(
        players = players.map { player ->
            if (player.id != current.leaderId) player else player.copy(
                score = player.score + delta,
                stats = player.stats.recordAnswer(isCorrect = multiplier != null),
            )
        },
        auction = current.copy(stage = AuctionStage.RESULT, turnId = UUID.randomUUID(), delta = delta),
        auctionMediaHold = false, answerTimerRemaining = 0,
        answerAttempt = answerAttempt?.takeIf { it.point != null },
    )
}
