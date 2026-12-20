package com.sick.model

import java.util.UUID

data class GameState(
    val pack: Package,
    val revision: Long = 0,
    /** Increments only when entering ChoosingQuestion, independent of score/timer updates. */
    val selectionTurn: Long = 0,
    val players: List<Player> = emptyList(),
    val finalRound: FinalRoundState? = null,
    val auction: Auction? = null,
    val directQuestion: DirectQuestionState? = null,
    val secretQuestion: SecretQuestionState? = null,
    val groupQuestion: GroupQuestionState? = null,
    val auctionMediaHold: Boolean = false,
    val currentRoundIndex: Int = 0,
    val activePlayerId: UUID? = null,
    val currentQuestion: Question<*>? = null,
    val answerAttempt: AnswerAttempt? = null,
    val playedQuestionIds: Set<UUID> = emptySet(),
    val settings: GameSettings = GameSettings(),
    val timerRemaining: Int = 0,
    val answerTimerRemaining: Int = 0,
    val isTimerPaused: Boolean = false,
    val failedBuzzPlayerIds: Set<UUID> = emptySet(),
    val skipVotePlayerIds: Set<UUID> = emptySet(),
    /** Monotonic-clock nanos when the current Buzz Window opened; null before the first reveal of a question. */
    val buzzWindowOpenedAtNanos: Long? = null,
    /** Buzzes of the current Buzz Window in arrival order: the Answering Player's first, then Late Buzzes. */
    val buzzes: List<Buzz> = emptyList(),
) {
    val timerSeconds get() = settings[GameTimerSetting.QUESTION]
    val answerTimerSeconds get() = settings[GameTimerSetting.ANSWER]

    val answeringPlayerId: UUID?
        get() = answerAttempt?.takeIf {
            it.optionId == null && auction?.stage != AuctionStage.RESULT && directQuestion?.stage != DirectStage.Result
        }?.playerId

    val submittedOption: Answer.Select.Option?
        get() = answerAttempt?.optionId?.let { (checkNotNull(currentQuestion).answer as Answer.Select).options[it] }

    val currentRound: Round? get() = pack.rounds.getOrNull(currentRoundIndex)

    val isRoundComplete: Boolean
        get() {
            val round = currentRound ?: return true
            val allQuestionIds = round.themes.flatMap { it.questions }.map { it.id }.toSet()
            return allQuestionIds.all { it in playedQuestionIds }
        }

    val isGameOver: Boolean get() = currentRoundIndex >= pack.rounds.size

    fun findPlayer(id: UUID): Player? = players.find { it.id == id }
}

/** A winning Buzz, Host Pick or auction win. Submissions may stay for the public reveal. */
data class AnswerAttempt(
    val playerId: UUID,
    val id: UUID = UUID.randomUUID(),
    val optionId: Int? = null,
    val point: ImagePoint? = null,
)

internal fun GameState.acceptsPoint(questionId: UUID, point: ImagePoint): Boolean =
    currentQuestion?.id == questionId && currentQuestion.answer is Answer.Point && point.valid

internal fun GameState.option(questionId: UUID, optionId: Int): Answer.Select.Option? {
    val question = currentQuestion?.takeIf { it.id == questionId } ?: return null
    return (question.answer as? Answer.Select)?.options?.getOrNull(optionId)
}

/** A Buzz accepted in the current Buzz Window, with its Reaction Time. */
data class Buzz(val playerId: UUID, val reactionMillis: Long)

/**
 * Returns true if every player has either failed their buzz-in or skipped (voted
 * to skip) on the current question, meaning the round is exhausted and the
 * next event should advance the engine to ShowingAnswer.
 */
fun GameState.allPlayersAccountedFor(): Boolean {
    val allIds = players.map { it.id }.toSet()
    return (skipVotePlayerIds + failedBuzzPlayerIds).containsAll(allIds)
}

/**
 * True if [playerId] may Buzz (or be a Host Pick) in the current Buzz Window: the
 * window is open and the player has not failed, skipped or already buzzed in it.
 * Phase and pause are checked by the engine.
 */
fun GameState.canBuzz(playerId: UUID): Boolean =
    buzzWindowOpenedAtNanos != null &&
        playerId !in failedBuzzPlayerIds &&
        playerId !in skipVotePlayerIds &&
        buzzes.none { it.playerId == playerId }
