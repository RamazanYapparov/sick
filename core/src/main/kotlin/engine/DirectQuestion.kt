package com.sick.engine

import com.sick.event.*
import com.sick.model.*
import com.sick.service.ScoreMultiplier
import java.util.UUID

internal fun GameState.startDirect(kind: DirectKind, playerId: UUID, award: Int, loss: Int): GameState {
    val seconds = settings[GameTimerSetting.ANNOUNCEMENT]
    if (seconds == 0) return openDirect(kind, playerId, award, loss)
    return copy(
        directQuestion = DirectQuestionState(kind, playerId, award, loss, seconds),
        timerRemaining = seconds, answerTimerRemaining = 0,
    )
}

internal fun GameState.openDirect(kind: DirectKind, playerId: UUID, award: Int, loss: Int): GameState = copy(
    directQuestion = DirectQuestionState(kind, playerId, award, loss, seconds = 0, stage = DirectStage.Answer, mediaHold = true),
    answerAttempt = AnswerAttempt(playerId),
    timerRemaining = 0, answerTimerRemaining = settings[GameTimerSetting.SOLO_ANSWER],
)

internal fun GameState.settleDirect(multiplier: ScoreMultiplier?): GameState {
    val direct = checkNotNull(directQuestion)
    val delta = multiplier?.applyTo(direct.correctAward) ?: -direct.loss
    return copy(
        players = players.map { player ->
            if (player.id != direct.playerId) player else player.copy(
                score = player.score + delta, stats = player.stats.recordAnswer(multiplier != null),
            )
        },
        directQuestion = direct.copy(stage = DirectStage.Result, step = UUID.randomUUID(), seconds = 0, mediaHold = false, delta = delta),
        auction = auction?.copy(stage = AuctionStage.RESULT, turnId = UUID.randomUUID(), delta = delta),
        auctionMediaHold = false, answerTimerRemaining = 0,
        answerAttempt = answerAttempt?.takeIf { it.point != null },
    )
}

internal fun GameState.advanceDirect(event: DirectEvent): GameState? {
    val d = directQuestion ?: return null
    if (event.step != d.step || isTimerPaused) return null
    return when (event) {
        is DirectContinue -> if (d.stage == DirectStage.Result) exitRegularQuestion() else null
        is DirectTick -> if (d.stage != DirectStage.Announcement || d.seconds != event.fromSeconds || d.seconds <= 0) null
            else if (d.seconds == 1) openDirect(d.kind, d.playerId, d.correctAward, d.loss)
            else copy(directQuestion = d.copy(seconds = d.seconds - 1), timerRemaining = d.seconds - 1)
        is DirectQuestionRevealed -> if (d.stage != DirectStage.Answer || !d.mediaHold) null
            else copy(directQuestion = d.copy(mediaHold = false))
        is DirectVerdict -> if (d.stage != DirectStage.Answer || currentQuestion?.answer is Answer.Select) null
            else settleDirect(if (event.correct) event.multiplier else null)
    }
}

internal fun GameState.startSecret(type: Question.Type.Secret): GameState {
    val chooser = checkNotNull(activePlayerId)
    val roster = players.map { it.id }
    val eligible = roster.filter { !type.exceptCurrent || it != chooser }
    val boardPrices = checkNotNull(currentRound).themes.flatMap { it.questions }.map { it.price }.filter { it > 0 }
    val nominal = checkNotNull(currentQuestion).price
    val rule = type.pricingRule?.takeUnless { it.maximum == 0 }
    val minimum = rule?.minimum ?: boardPrices.minOrNull() ?: nominal
    val maximum = rule?.maximum ?: boardPrices.maxOrNull() ?: nominal
    require(minimum >= 0 && maximum >= minimum && (rule?.step ?: 0) >= 0)
    val theme = type.themeOverride?.takeIf { it.isNotBlank() } ?: checkNotNull(currentRound).themes
        .first { theme -> theme.questions.any { it.id == currentQuestion?.id } }.name
    val s = SecretQuestionState(
        chooser, roster, type.variant, theme, eligible.ifEmpty { listOf(chooser) }, minimum, maximum, rule?.step ?: 0,
        seconds = settings[GameTimerSetting.SECRET_RECIPIENT], soloException = eligible.isEmpty(),
    )
    val entered = copy(secretQuestion = s, timerRemaining = s.seconds, answerTimerRemaining = 0)
    return if (s.candidates.size == 1) entered.assignSecret(s.candidates.single()) else entered
}

private fun GameState.assignSecret(recipient: UUID): GameState {
    val s = checkNotNull(secretQuestion).copy(
        recipientId = recipient, step = UUID.randomUUID(), seconds = settings[GameTimerSetting.SECRET_PRICE],
    )
    val assigned = copy(secretQuestion = s, activePlayerId = recipient, timerRemaining = s.seconds)
    return if (s.minimum == s.maximum) assigned.priceSecret(s.minimum) else assigned
}

private fun GameState.priceSecret(amount: Int): GameState {
    val s = checkNotNull(secretQuestion).copy(selectedPrice = amount, step = UUID.randomUUID(), seconds = 0)
    val priced = copy(secretQuestion = s, timerRemaining = 0)
    return if (s.variant == SecretVariant.NoQuestion) priced.copy(
        players = players.map { if (it.id == s.recipientId) it.copy(score = it.score + amount) else it },
    ) else priced.startDirect(DirectKind.Secret, checkNotNull(s.recipientId), amount, amount)
}

internal fun GameState.advanceSecret(event: SecretEvent, choose: (List<Int>) -> Int): GameState? {
    val s = secretQuestion ?: return null
    if (s.step != event.step || isTimerPaused) return null
    if (event is SecretContinue) return if (s.variant == SecretVariant.NoQuestion && s.selectedPrice != null) exitRegularQuestion() else null
    if (s.selectedPrice != null) return null
    return when (event) {
        is SecretContinue -> null
        is AssignSecret -> if (s.recipientId != null || event.playerId != s.chooserId || event.recipientId !in s.candidates) null
            else assignSecret(event.recipientId)
        is ChooseSecretPrice -> if (s.recipientId != event.playerId || !s.accepts(event.amount)) null else priceSecret(event.amount)
        is SecretTick -> if (s.seconds <= 0 || s.seconds != event.fromSeconds) null
            else if (s.seconds > 1) copy(secretQuestion = s.copy(seconds = s.seconds - 1), timerRemaining = s.seconds - 1)
            else if (s.recipientId == null) assignSecret(s.candidates[choose(s.candidates.indices.toList())])
            else priceSecret(s.minimum)
    }
}

internal fun GameState.exitRegularQuestion() = copy(
    currentQuestion = null, answerAttempt = null, auction = null, auctionMediaHold = false,
    directQuestion = null, secretQuestion = null, groupQuestion = null,
    failedBuzzPlayerIds = emptySet(), skipVotePlayerIds = emptySet(), buzzes = emptyList(), buzzWindowOpenedAtNanos = null,
    timerRemaining = 0, answerTimerRemaining = 0, isTimerPaused = false,
)
