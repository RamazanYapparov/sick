package com.sick.model

import com.sick.engine.ThemeTurnOrder
import com.sick.state.GamePhase
import java.util.UUID

const val MAX_FINAL_TEXT = 512

data class FinalAnswer(
    val text: String = "",
    val version: Long = 0,
    val locked: Boolean = false,
    val optionId: Int? = null,
    val point: ImagePoint? = null,
) {
    val missing get() = point == null && optionId == null && text.isBlank()
}

enum class ReviewStage { Name, Answer, Outcome }

data class FinalRoundState(
    val roster: List<UUID>,
    /** Original indices in the round, stable even when theme names repeat. */
    val themes: List<Int>,
    val order: ThemeTurnOrder,
    val totalQuestions: Int,
    val questionNumber: Int,
    /** Themes put aside while the selected question is played. */
    val remainingThemes: List<Int> = emptyList(),
    val phase: GamePhase.Final = GamePhase.FinalThemeElimination,
    val step: UUID = UUID.randomUUID(),
    val seconds: Int = 0,
    val limits: Map<UUID, Int> = emptyMap(),
    val stakes: Map<UUID, Int> = emptyMap(),
    val answers: Map<UUID, FinalAnswer> = emptyMap(),
    val reviewOrder: List<UUID> = emptyList(),
    val cursor: Int = 0,
    val stage: ReviewStage = ReviewStage.Name,
    val scoreChange: Int? = null,
) {
    val candidates get() = if (themes.size > 1) order.candidates else emptyList()
    val remover get() = candidates.singleOrNull()
    val reviewing get() = reviewOrder[cursor]
}
