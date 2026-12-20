package com.sick.model

import com.sick.service.ScoreMultiplier
import com.sick.state.GamePhase
import java.util.UUID

enum class DirectKind { Auction, NoRisk, Secret }
enum class DirectStage { Announcement, Answer, Result }
data class DirectQuestionState(
    val kind: DirectKind,
    val playerId: UUID,
    val correctAward: Int,
    val loss: Int,
    val step: UUID = UUID.randomUUID(),
    val seconds: Int = 3,
    val stage: DirectStage = DirectStage.Announcement,
    val mediaHold: Boolean = false,
    val delta: Int? = null,
)

data class SecretQuestionState(
    val chooserId: UUID,
    val roster: List<UUID>,
    val variant: SecretVariant,
    val theme: String,
    val candidates: List<UUID>,
    val minimum: Int,
    val maximum: Int,
    val priceStep: Int,
    val recipientId: UUID? = null,
    val soloException: Boolean = false,
    val selectedPrice: Int? = null,
    val step: UUID = UUID.randomUUID(),
    val seconds: Int = 30,
) {
    fun accepts(amount: Int): Boolean = amount in minimum..maximum &&
        if (priceStep > 0) (amount.toLong() - minimum) % priceStep == 0L else amount == minimum || amount == maximum
}

enum class GroupKind { ForAll, FirstCorrect, StakeAll }
data class GroupVerdict(val correct: Boolean, val multiplier: ScoreMultiplier = ScoreMultiplier.FULL)
data class GroupQuestionState(
    val kind: GroupKind,
    val roster: List<UUID>,
    val chooserId: UUID,
    val phase: GamePhase.Group = GamePhase.RevealingGroupQuestion,
    val step: UUID = UUID.randomUUID(),
    val seconds: Int = 3,
    val limits: Map<UUID, Int> = emptyMap(),
    val stakes: Map<UUID, Int> = emptyMap(),
    val answers: Map<UUID, FinalAnswer> = emptyMap(),
    val reviewOrder: List<UUID> = emptyList(),
    val cursor: Int = 0,
    val stage: ReviewStage = ReviewStage.Name,
    val scoreChange: Int? = null,
    val submissionOrder: List<UUID> = emptyList(),
    val verdicts: Map<UUID, GroupVerdict> = emptyMap(),
    val collectionClosed: Boolean = false,
) {
    val reviewing: UUID? get() = reviewOrder.getOrNull(cursor)
    val pending: UUID? get() = submissionOrder.firstOrNull { it !in verdicts }
}
