package com.sick.model

import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class Player(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    val score: Int = 0,
    val stats: PlayerStats = PlayerStats(),
)

/** Game totals. Only judged answers contribute to accuracy and mean Reaction Time. */
data class PlayerStats(
    val correct: Int = 0,
    val wrong: Int = 0,
    val skipVotes: Int = 0,
    val totalReactionMillis: Long = 0,
) {
    private val answers get() = correct + wrong
    val accuracyPercent: Int? get() = if (answers == 0) null else (100.0 * correct / answers).roundToInt()
    val averageReactionMillis: Long? get() =
        if (answers == 0) null else (totalReactionMillis.toDouble() / answers).roundToLong()

    fun recordAnswer(isCorrect: Boolean, reactionMillis: Long) = copy(
        correct = if (isCorrect) correct + 1 else correct,
        wrong = if (isCorrect) wrong else wrong + 1,
        totalReactionMillis = totalReactionMillis + reactionMillis,
    )
}
