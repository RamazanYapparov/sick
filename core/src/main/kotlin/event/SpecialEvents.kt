package com.sick.event

import com.sick.service.ScoreMultiplier
import java.util.UUID

sealed interface SecretEvent : GameEvent { val step: UUID }
data class AssignSecret(override val step: UUID, val playerId: UUID, val recipientId: UUID) : SecretEvent
data class ChooseSecretPrice(override val step: UUID, val playerId: UUID, val amount: Int) : SecretEvent
data class SecretTick(override val step: UUID, val fromSeconds: Int) : SecretEvent
data class SecretContinue(override val step: UUID) : SecretEvent
sealed interface DirectEvent : GameEvent { val step: UUID }
data class DirectTick(override val step: UUID, val fromSeconds: Int) : DirectEvent
data class DirectContinue(override val step: UUID) : DirectEvent
data class DirectQuestionRevealed(override val step: UUID) : DirectEvent
data class DirectVerdict(override val step: UUID, val correct: Boolean, val multiplier: ScoreMultiplier = ScoreMultiplier.FULL) : DirectEvent
