package com.sick.server.phone

import com.sick.engine.EngineSnapshot
import com.sick.model.Answer
import com.sick.model.AuctionStage
import com.sick.model.canBuzz
import com.sick.model.GameState
import com.sick.model.ReviewStage
import com.sick.state.GamePhase
import java.util.UUID

data class PhonePlayer(val id: String, val name: String, val score: Int, val role: String)
data class PhoneQuestion(val id: String, val price: Int, val played: Boolean)
data class PhoneTheme(val name: String, val questions: List<PhoneQuestion>)
data class PhoneBoard(val selectionTurn: Long, val themes: List<PhoneTheme>)
data class PhoneOption(val id: Int, val label: String, val text: String)
data class PhonePoint(
    val questionId: UUID,
    val attemptId: UUID?,
    val locked: Boolean,
    val imageRef: UUID? = null,
)
data class PhoneChoice(
    val questionId: UUID,
    val attemptId: UUID?,
    val options: List<PhoneOption>,
    val locked: Boolean,
    val verdict: String?,
)
data class PhoneActions(
    val buzz: Boolean, val skip: Boolean, val select: Boolean,
    val bid: Boolean, val pass: Boolean,
    val removeTheme: Boolean, val confirmStake: Boolean, val draft: Boolean, val submit: Boolean,
)
data class PhoneAuction(
    val stage: AuctionStage,
    val leader: String?,
    val bid: Int?,
    val allIn: Boolean,
    val bidder: String?,
    val remaining: Int?,
    val turnId: UUID?,
    val minimum: Int?,
    val maximum: Int?,
    val step: Int?,
    val canPass: Boolean,
)
data class PhoneFinalTheme(val id: Int, val name: String)
data class PhoneFinal(
    val roundIndex: Int,
    val step: UUID,
    val themes: List<PhoneFinalTheme>,
    val limit: Int?,
    val confirmed: Boolean,
    val draft: String?,
    val version: Long?,
    val locked: Boolean,
)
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
    val auction: PhoneAuction?,
    val finalRound: PhoneFinal?,
    val choice: PhoneChoice?,
    val point: PhonePoint?,
)

/** Audience boundary: no question text, answer keys, media, paths, or Pack objects cross it. */
fun phoneView(snapshot: EngineSnapshot, playerId: UUID): PhoneView? {
    val (state, phase) = snapshot
    val player = state.findPlayer(playerId) ?: return null
    val choosing = phase == GamePhase.ChoosingQuestion && state.activePlayerId == playerId
    val auction = state.auctionView(playerId)
    val bidding = auction?.turnId != null && !state.isTimerPaused
    val duringQuestion = auction == null && (phase == GamePhase.ShowingQuestion || phase == GamePhase.PlayerAnswering)
    val role = when {
        phase == GamePhase.PlayerAnswering && playerId == state.answeringPlayerId -> "answering"
        playerId == state.activePlayerId -> "chooser"
        else -> "player"
    }
    val final = state.finalView(playerId)
    val choice = state.choiceView(phase, playerId)
    val point = state.pointView(phase, playerId)
    val editing = final?.draft != null && !state.isTimerPaused
    val status = when {
        state.isTimerPaused -> "Paused"
        auction?.stage == AuctionStage.TIE -> "The host is choosing the next bidder"
        auction?.stage == AuctionStage.BIDDING -> if (bidding) "Your turn to bid" else "${auction.bidder} is bidding"
        auction?.stage == AuctionStage.WINNER -> "Auction won"
        point != null -> if (point.locked) "Answer submitted" else "Mark a spot"
        choice?.verdict == "correct" -> "Correct"
        choice?.verdict == "wrong" -> "Wrong"
        choice != null -> if (choice.locked) "Answer submitted" else "Choose one answer"
        phase == GamePhase.ShowingRejectedOption -> "Waiting for the next Buzz Window"
        phase == GamePhase.FinalThemeElimination -> if (final!!.themes.isEmpty()) "Waiting for theme removal" else "Remove a theme"
        phase == GamePhase.FinalBetting -> if (final!!.confirmed) "Stake confirmed" else "Choose your stake"
        phase == GamePhase.RevealingFinalQuestion -> "Get ready for the final question"
        phase == GamePhase.FinalAnswering -> if (final!!.locked) "Answer locked" else "Your private answer"
        phase == GamePhase.FinalReview -> state.reviewStatus(playerId)
        phase == GamePhase.ShowingFinalAnswer -> "Correct answer on the Shared Display"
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
            bid = bidding, pass = bidding && auction?.canPass == true,
            removeTheme = !state.isTimerPaused && !final?.themes.isNullOrEmpty(),
            confirmStake = !state.isTimerPaused && final?.limit != null && !final.confirmed,
            draft = editing, submit = !state.isTimerPaused && (editing || choice?.locked == false || point?.locked == false),
        ),
        auction = auction,
        finalRound = final,
        choice = choice,
        point = point,
        board = if (choosing) PhoneBoard(state.selectionTurn, state.currentRound?.themes.orEmpty().filter { theme ->
            theme.questions.any { it.id !in state.playedQuestionIds }
        }.map { theme ->
            PhoneTheme(theme.name, theme.questions.map { PhoneQuestion(it.id.toString(), it.price, it.id in state.playedQuestionIds) })
        }) else null,
    )
}

private fun GameState.auctionView(id: UUID): PhoneAuction? {
    val a = auction ?: return null
    val bidding = a.stage == AuctionStage.BIDDING && a.bidderId == id
    return PhoneAuction(
        stage = a.stage,
        leader = a.leaderId?.let(::findPlayer)?.name,
        bid = a.bid,
        allIn = a.allIn,
        bidder = a.bidderId?.let(::findPlayer)?.name,
        remaining = when (a.stage) {
            AuctionStage.RESULT -> null
            AuctionStage.ANSWER -> answerTimerRemaining.takeIf { answerAttempt?.point == null }
            else -> timerRemaining
        },
        turnId = if (bidding) a.turnId else null,
        minimum = if (bidding) a.minimum else null,
        maximum = if (bidding) a.maximum else null,
        step = if (bidding) a.step else null,
        canPass = bidding && a.canPass,
    )
}

private fun GameState.reviewStatus(id: UUID): String {
    val final = checkNotNull(finalRound)
    if (currentQuestion?.answer is Answer.Select && final.stage == ReviewStage.Outcome && final.reviewing == id) {
        return if (checkNotNull(final.scoreChange) > 0) "Correct" else "Wrong"
    }
    return "The host is reviewing answers"
}

internal fun GameState.pointView(phase: GamePhase, id: UUID): PhonePoint? {
    val question = currentQuestion ?: return null
    if (question.answer !is Answer.Point) return null
    val final = finalRound
    val locked = when {
        phase == GamePhase.PlayerAnswering && answeringPlayerId == id -> answerAttempt?.point != null
        phase == GamePhase.FinalAnswering && final != null && id in final.roster -> final.answers[id]?.locked == true
        else -> return null
    }
    return PhonePoint(question.id, answerAttempt?.id, locked)
}

private fun GameState.choiceView(phase: GamePhase, id: UUID): PhoneChoice? {
    val question = currentQuestion ?: return null
    val answer = question.answer as? Answer.Select ?: return null
    val final = finalRound
    val locked = when {
        phase == GamePhase.PlayerAnswering && answeringPlayerId == id -> false
        (phase == GamePhase.ShowingRejectedOption || phase == GamePhase.ShowingAnswer) &&
            answerAttempt?.playerId == id && submittedOption != null -> true
        phase == GamePhase.FinalAnswering && final != null && id in final.roster -> final.answers[id]?.locked == true
        else -> return null
    }
    return PhoneChoice(
        questionId = question.id,
        attemptId = answerAttempt?.id,
        options = if (locked) emptyList() else answer.options.mapIndexed { index, option ->
            PhoneOption(index, option.name, option.answer)
        },
        locked = locked,
        verdict = submittedOption?.let { if (it.correct) "correct" else "wrong" },
    )
}

private fun GameState.finalView(id: UUID): PhoneFinal? {
    val f = finalRound ?: return null
    val answer = f.answers[id]
    val editing = f.phase == GamePhase.FinalAnswering && answer?.locked != true
    return PhoneFinal(
        roundIndex = currentRoundIndex,
        step = f.step,
        themes = if (f.remover == id) f.themes.map {
            PhoneFinalTheme(it, checkNotNull(currentRound).themes[it].name)
        } else emptyList(),
        limit = f.limits[id].takeIf { f.phase == GamePhase.FinalBetting },
        confirmed = id in f.stakes,
        draft = if (editing && currentQuestion?.answer is Answer.Simple) answer?.text.orEmpty() else null,
        version = if (editing) answer?.version ?: 0L else null,
        locked = answer?.locked == true,
    )
}
