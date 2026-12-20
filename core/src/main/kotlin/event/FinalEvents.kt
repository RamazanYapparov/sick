package com.sick.event

import com.sick.model.ImagePoint
import com.sick.service.ScoreMultiplier
import java.util.UUID

/** The step identifies a single turn, collection interval or review action across all rounds and sessions. */
sealed interface FinalEvent : GameEvent {
    val step: UUID
}

sealed interface FinalThemeEvent : FinalEvent {
    val themeId: Int
}

sealed interface FinalHostEvent : FinalEvent
data class PickRemover(override val step: UUID, val playerId: UUID) : FinalHostEvent
data class HostRemoveTheme(override val step: UUID, override val themeId: Int) : FinalHostEvent, FinalThemeEvent
data class HostSelectFinalTheme(override val step: UUID, override val themeId: Int) : FinalHostEvent, FinalThemeEvent
data class CloseBetting(override val step: UUID) : FinalHostEvent
data class CloseAnswers(override val step: UUID) : FinalHostEvent
data class JudgeFinalAnswer(
    override val step: UUID,
    val correct: Boolean,
    val multiplier: ScoreMultiplier = ScoreMultiplier.FULL,
) : FinalHostEvent
data class AdvanceReview(override val step: UUID) : FinalHostEvent
data class EndFinal(override val step: UUID) : FinalHostEvent
data class SkipFinal(override val step: UUID) : FinalHostEvent
data class SkipFinalQuestion(override val step: UUID) : FinalHostEvent
data class PauseFinal(override val step: UUID, val paused: Boolean) : FinalHostEvent

data class FinalTick(override val step: UUID, val fromSeconds: Int) : FinalEvent

sealed interface FinalPlayerEvent : FinalEvent {
    val playerId: UUID
}
data class RemoveTheme(override val step: UUID, override val playerId: UUID, override val themeId: Int) : FinalPlayerEvent, FinalThemeEvent
data class SelectFinalTheme(override val step: UUID, override val playerId: UUID, override val themeId: Int) : FinalPlayerEvent, FinalThemeEvent
data class ConfirmStake(override val step: UUID, override val playerId: UUID, val amount: Int) : FinalPlayerEvent

sealed interface FinalAnswerEvent : FinalPlayerEvent {
    val version: Long
}

data class SubmitFinalPoint(
    override val step: UUID,
    override val playerId: UUID,
    override val version: Long,
    val questionId: UUID,
    val point: ImagePoint,
) : FinalAnswerEvent

data class SubmitFinalOption(
    override val step: UUID,
    override val playerId: UUID,
    override val version: Long,
    val questionId: UUID,
    val optionId: Int,
) : FinalAnswerEvent

/** Submit includes the current text, even if its last edit hasn't been sent as a draft. */
data class WriteFinalAnswer(
    override val step: UUID,
    override val playerId: UUID,
    override val version: Long,
    val text: String,
    val submit: Boolean,
) : FinalAnswerEvent
