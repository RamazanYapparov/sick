package com.sick.server.phone

import com.sick.engine.EngineSnapshot
import com.sick.model.canBuzz
import com.sick.state.GamePhase
import java.util.UUID

data class PhonePlayer(val id: String, val name: String, val score: Int, val role: String)
data class PhoneQuestion(val id: String, val price: Int, val played: Boolean)
data class PhoneTheme(val name: String, val questions: List<PhoneQuestion>)
data class PhoneBoard(val selectionTurn: Long, val themes: List<PhoneTheme>)
data class PhoneActions(val buzz: Boolean, val skip: Boolean, val select: Boolean)
data class PhoneView(
    val revision: Long,
    val phase: String,
    val round: String?,
    val chooser: String?,
    val player: PhonePlayer,
    val status: String,
    val paused: Boolean,
    val actions: PhoneActions,
    val board: PhoneBoard?,
)

/** Audience boundary: no question text, answers, media, paths, or Pack objects cross it. */
fun phoneView(snapshot: EngineSnapshot, playerId: UUID): PhoneView? {
    val (state, phase) = snapshot
    val player = state.findPlayer(playerId) ?: return null
    val choosing = phase == GamePhase.ChoosingQuestion && state.activePlayerId == playerId
    val duringQuestion = phase == GamePhase.ShowingQuestion || phase == GamePhase.PlayerAnswering
    val role = when (playerId) {
        state.answeringPlayerId -> "answering"
        state.activePlayerId -> "chooser"
        else -> "player"
    }
    val status = when {
        state.isTimerPaused -> "Paused"
        phase == GamePhase.Lobby -> "Waiting for the host to start"
        phase == GamePhase.ChoosingPlayer -> "The host is naming the Chooser"
        phase == GamePhase.ChoosingQuestion -> if (choosing) "Choose a question" else "${state.players.find { it.id == state.activePlayerId }?.name ?: "The Chooser"} is choosing"
        phase == GamePhase.RevealingQuestion -> "Get ready"
        phase == GamePhase.ShowingAnswer -> "Answer shown"
        phase == GamePhase.RoundEnd -> "Round ended"
        phase == GamePhase.GameOver -> "Game over"
        playerId == state.answeringPlayerId -> "You are answering"
        playerId in state.failedBuzzPlayerIds -> "Your answer was not accepted; wait for the next question"
        playerId in state.skipVotePlayerIds -> "You skipped this question"
        state.buzzes.any { it.playerId == playerId } -> "Late Buzz recorded"
        phase == GamePhase.PlayerAnswering -> "${state.players.find { it.id == state.answeringPlayerId }?.name ?: "Another player"} is answering"
        else -> "Buzz to answer"
    }
    return PhoneView(
        revision = state.revision, phase = phase.name, round = state.currentRound?.name,
        chooser = state.players.find { it.id == state.activePlayerId }?.name,
        player = PhonePlayer(player.id.toString(), player.name, player.score, role),
        status = status, paused = state.isTimerPaused,
        actions = PhoneActions(
            buzz = duringQuestion && !state.isTimerPaused && state.canBuzz(playerId),
            skip = phase == GamePhase.ShowingQuestion && !state.isTimerPaused &&
                playerId !in state.failedBuzzPlayerIds && playerId !in state.skipVotePlayerIds,
            select = choosing,
        ),
        board = if (choosing) PhoneBoard(state.selectionTurn, state.currentRound?.themes.orEmpty().filter { theme ->
            theme.questions.any { it.id !in state.playedQuestionIds }
        }.map { theme ->
            PhoneTheme(theme.name, theme.questions.map { PhoneQuestion(it.id.toString(), it.price, it.id in state.playedQuestionIds) })
        }) else null,
    )
}
