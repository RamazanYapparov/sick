package com.sick.event

import com.sick.model.GameSettings
import com.sick.model.ImagePoint
import com.sick.service.ScoreMultiplier
import java.util.UUID

sealed interface GameEvent

// Lobby
data class PlayerJoined(val name: String) : GameEvent
data class PlayerLeft(val playerId: UUID) : GameEvent
data class PlayerRenamed(val playerId: UUID, val newName: String) : GameEvent
data class ConfigureGame(val settings: GameSettings) : GameEvent
data object StartGame : GameEvent

// Player/question selection
data class SelectActivePlayer(val playerId: UUID) : GameEvent
data class QuestionSelected(val questionId: UUID) : GameEvent
data class PlayerSelectedQuestion(val playerId: UUID, val questionId: UUID, val selectionTurn: Long) : GameEvent
data object QuestionRevealed : GameEvent

// During question display
data class PlayerBuzzed(val playerId: UUID) : GameEvent
data class PlayerSkipped(val playerId: UUID) : GameEvent
data class SubmitOption(val playerId: UUID, val questionId: UUID, val attemptId: UUID, val optionId: Int) : GameEvent
data class SubmitPoint(val playerId: UUID, val questionId: UUID, val attemptId: UUID, val point: ImagePoint) : GameEvent
data class RejectedOptionShown(val attemptId: UUID) : GameEvent
data object PauseTimer : GameEvent
data object ResumeTimer : GameEvent
data object TimerTick : GameEvent
data object TimerExpired : GameEvent
sealed interface AnswerTimerEvent : GameEvent {
    val attemptId: UUID
}
data class AnswerTimerTick(override val attemptId: UUID) : AnswerTimerEvent
data class AnswerTimerExpired(override val attemptId: UUID) : AnswerTimerEvent
data object SkipQuestion : GameEvent

// Host judging
/** Host accepts the answer: the Answering Player gains the question price scaled by [multiplier]. */
data class HostAccepted(val multiplier: ScoreMultiplier = ScoreMultiplier.FULL) : GameEvent
data object HostRejected : GameEvent
/** Host dismisses the answer without scoring: the player is out for this question, others may still buzz. */
data object HostSkippedAnswer : GameEvent
data class AdjustPlayerScore(val playerId: UUID, val delta: Int) : GameEvent

// Answer reveal
data object AnswerShown : GameEvent

// Round/game flow
data object SkipRound : GameEvent
data object NextRound : GameEvent
