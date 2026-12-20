package com.sick.server.phone

import com.sick.engine.EngineSnapshot
import com.sick.model.*
import com.sick.state.GamePhase
import java.util.UUID

data class PhonePlayer(val id: String, val name: String, val score: Int, val role: String)
data class PhoneQuestion(val id: String, val price: Int, val played: Boolean)
data class PhoneTheme(val name: String, val questions: List<PhoneQuestion>)
data class PhoneBoard(val selectionTurn: Long, val themes: List<PhoneTheme>)
data class PhoneOption(val id: Int, val label: String, val text: String)
data class PhonePoint(val questionId: UUID, val attemptId: UUID?, val locked: Boolean, val imageRef: UUID? = null)
data class PhoneChoice(
    val questionId: UUID, val attemptId: UUID?, val options: List<PhoneOption>, val locked: Boolean, val verdict: String?,
)
data class PhoneActions(
    val buzz: Boolean, val skip: Boolean, val select: Boolean,
    val bid: Boolean, val pass: Boolean,
    val removeTheme: Boolean, val selectFinalTheme: Boolean,
    val confirmStake: Boolean, val draft: Boolean, val submit: Boolean,
    val assignSecret: Boolean, val chooseSecretPrice: Boolean,
)
data class PhoneAuction(
    val stage: AuctionStage, val leader: String?, val bid: Int?, val allIn: Boolean, val bidder: String?,
    val remaining: Int?, val turnId: UUID?, val minimum: Int?, val maximum: Int?, val step: Int?, val canPass: Boolean,
)
data class PhoneDirect(
    val kind: DirectKind, val player: String?, val award: Int, val loss: Int,
    val remaining: Int?, val stage: DirectStage, val delta: Int?,
)
data class PhoneRecipient(val id: UUID, val name: String)
data class PhoneSecret(
    val variant: SecretVariant, val stage: String, val actor: String?, val recipient: String?,
    val soloException: Boolean, val theme: String?, val minimum: Int?, val maximum: Int?, val priceStep: Int?,
    val price: Int?, val remaining: Int?, val step: UUID?, val candidates: List<PhoneRecipient>,
)
data class PhoneFinalTheme(val id: Int, val name: String)
data class PhoneFinal(
    val roundIndex: Int, val questionNumber: Int, val totalQuestions: Int,
    val step: UUID, val themes: List<PhoneFinalTheme>, val limit: Int?,
    val confirmed: Boolean, val draft: String?, val version: Long?, val locked: Boolean,
)
data class PhoneGroup(
    val questionId: UUID, val kind: GroupKind, val theme: String, val price: Int?,
    val step: UUID, val remaining: Int, val limit: Int?,
    val confirmed: Boolean, val draft: String?, val version: Long?, val locked: Boolean,
)
data class PhoneView(
    val revision: Long, val phase: String, val round: String?, val chooser: String?, val player: PhonePlayer,
    val status: String, val paused: Boolean, val actions: PhoneActions, val board: PhoneBoard?,
    val auction: PhoneAuction?, val finalRound: PhoneFinal?, val choice: PhoneChoice?, val point: PhonePoint?,
    val directQuestion: PhoneDirect?, val secretQuestion: PhoneSecret?, val groupQuestion: PhoneGroup?,
    // Keep the v1 English status intact. Phones can change language without reconnecting or losing drafts.
    val statusRu: String = status,
)

private class Status(val ru: String, val en: String)
private val correct = Status("Верно", "Correct")
private val wrong = Status("Неверно", "Wrong")
private val submitted = Status("Ответ отправлен", "Answer submitted")
private val lockedAnswer = Status("Ответ зафиксирован", "Answer locked")
private val privateAnswer = Status("Ваш ответ виден только вам", "Your private answer")
private val reviewing = Status("Ведущий проверяет ответы", "The host is reviewing answers")
private val sharedAnswer = Status("Верный ответ на общем экране", "Correct answer on the Shared Display")
private val shown = Status("Ответ показан", "Answer shown")
private val chooseStake = Status("Выберите ставку", "Choose your stake")
private val confirmedStake = Status("Ставка подтверждена", "Stake confirmed")
private val answering = Status("Вы отвечаете", "You are answering")
private fun answeringPlayer(name: String?) =
    Status("Отвечает ${name ?: "другой игрок"}", "${name ?: "Another player"} is answering")

/** Audience boundary: no question text, answer keys, media, paths, or Pack objects cross it. */
fun phoneView(snapshot: EngineSnapshot, playerId: UUID): PhoneView? {
    val (state, phase) = snapshot
    val player = state.findPlayer(playerId) ?: return null
    val choosing = phase == GamePhase.ChoosingQuestion && state.activePlayerId == playerId
    val auction = state.auctionView(playerId)
    val direct = state.directView()
    val secret = state.secretView(phase, playerId)
    val group = state.groupView(playerId)
    val final = state.finalView(playerId)
    val observing = state.finalRound != null && final == null
    val themeTurn = !state.isTimerPaused && !final?.themes.isNullOrEmpty()
    val choice = state.choiceView(phase, playerId)
    val point = state.pointView(phase, playerId)
    val bidding = auction?.turnId != null && !state.isTimerPaused
    val duringQuestion = auction == null && direct == null && group == null && secret == null &&
        (phase == GamePhase.ShowingQuestion || phase == GamePhase.PlayerAnswering)
    val role = when {
        observing -> "observer"
        (phase == GamePhase.PlayerAnswering && playerId == state.answeringPlayerId) ||
            (phase == GamePhase.DirectAnswering && playerId == state.directQuestion?.playerId) -> "answering"
        playerId == state.activePlayerId -> "chooser"
        else -> "player"
    }
    val editing = (final?.draft != null || group?.draft != null) && !state.isTimerPaused
    val chooser = state.activePlayerId?.let(state::findPlayer)?.name
    val status = when {
        observing -> if (state.isTimerPaused) Status("Вы наблюдаете за финалом · Пауза", "You're observing the final · Paused")
            else Status("Вы наблюдаете за финалом", "You're observing the final")
        state.isTimerPaused -> Status("Пауза", "Paused")
        phase == GamePhase.SecretAssignment -> if (secret?.step != null)
            Status("Кому передать «Кота в мешке»?", "Assign the Secret")
            else Status("${secret?.actor} выбирает, кому передать «Кота в мешке»", "${secret?.actor} is assigning the Secret")
        phase == GamePhase.SecretPrice -> if (secret?.step != null)
            Status("Выберите цену «Кота в мешке»", "Choose the Secret price")
            else Status("${secret?.actor} выбирает цену «Кота в мешке»", "${secret?.actor} is choosing the Secret price")
        phase == GamePhase.ShowingSecretAward -> Status("${secret?.recipient} получает ${secret?.price}", "${secret?.recipient} receives ${secret?.price}")
        auction?.stage == AuctionStage.TIE -> Status("Ведущий выбирает, кто сделает следующую ставку", "The host is choosing the next bidder")
        auction?.stage == AuctionStage.BIDDING -> if (bidding) Status("Ваша очередь делать ставку", "Your turn to bid")
            else Status("Ставку делает ${auction.bidder}", "${auction.bidder} is bidding")
        auction?.stage == AuctionStage.WINNER -> Status("Аукцион выигран", "Auction won")
        point != null -> if (point.locked) submitted else Status("Отметьте точку", "Mark a spot")
        choice?.verdict == "correct" -> correct
        choice?.verdict == "wrong" -> wrong
        choice != null -> if (choice.locked) submitted else Status("Выберите один ответ", "Choose one answer")
        phase == GamePhase.RevealingDirectQuestion -> Status("Приготовьтесь · Отвечает ${direct?.player}", "Get ready · ${direct?.player} is answering")
        phase == GamePhase.DirectAnswering -> if (state.directQuestion?.playerId == playerId) answering else answeringPlayer(direct?.player)
        phase == GamePhase.ShowingDirectResult -> shown
        phase == GamePhase.GroupBetting -> if (group?.confirmed == true) confirmedStake else chooseStake
        phase == GamePhase.RevealingGroupQuestion -> Status("Приготовьтесь к вопросу для всех", "Get ready for the group question")
        phase == GamePhase.GroupAnswering -> when {
            group?.locked == true -> lockedAnswer
            group?.kind == GroupKind.FirstCorrect -> Status("Отправьте ответ, чтобы участвовать в гонке", "Submit to enter the race")
            else -> privateAnswer
        }
        phase == GamePhase.GroupReview -> reviewing
        phase == GamePhase.ShowingGroupAnswer -> sharedAnswer
        phase == GamePhase.ShowingRejectedOption -> Status("Ждём, когда снова можно будет нажать кнопку", "Waiting for the next Buzz Window")
        phase == GamePhase.FinalThemeElimination -> if (state.settings.playAllThemes) {
            if (themeTurn) Status("Выберите тему", "Choose a theme") else Status("Ждём выбора темы", "Waiting for theme selection")
        } else {
            if (themeTurn) Status("Уберите тему", "Remove a theme") else Status("Ждём удаления темы", "Waiting for theme removal")
        }
        phase == GamePhase.FinalBetting -> if (final!!.confirmed) confirmedStake else chooseStake
        phase == GamePhase.RevealingFinalQuestion -> Status("Приготовьтесь к вопросу финала", "Get ready for the final question")
        phase == GamePhase.FinalAnswering -> if (final!!.locked) lockedAnswer else privateAnswer
        phase == GamePhase.FinalReview -> state.reviewStatus(playerId)
        phase == GamePhase.ShowingFinalAnswer -> sharedAnswer
        phase == GamePhase.Lobby -> Status("Ждём, когда ведущий начнёт игру", "Waiting for the host to start")
        phase == GamePhase.ChoosingPlayer -> Status("Ведущий решает, кто выберет вопрос", "The host is naming the Chooser")
        phase == GamePhase.ChoosingQuestion -> if (choosing) Status("Выберите вопрос", "Choose a question")
            else Status("Вопрос выбирает ${chooser ?: "выбирающий"}", "${chooser ?: "The Chooser"} is choosing")
        phase == GamePhase.RevealingQuestion -> Status("Приготовьтесь", "Get ready")
        phase == GamePhase.ShowingAnswer -> shown
        phase == GamePhase.RoundEnd -> Status("Раунд завершён", "Round ended")
        phase == GamePhase.GameOver -> Status("Игра окончена", "Game over")
        playerId == state.answeringPlayerId -> answering
        playerId in state.failedBuzzPlayerIds -> Status("Ответ не принят. Дождитесь следующего вопроса", "Your answer was not accepted; wait for the next question")
        playerId in state.skipVotePlayerIds -> Status("Вы пропустили вопрос", "You skipped this question")
        state.buzzes.any { it.playerId == playerId } -> Status("Позднее нажатие учтено", "Late Buzz recorded")
        phase == GamePhase.PlayerAnswering -> answeringPlayer(state.answeringPlayerId?.let(state::findPlayer)?.name)
        else -> Status("Нажмите кнопку, чтобы ответить", "Buzz to answer")
    }
    return PhoneView(
        revision = state.revision, phase = phase.name, round = state.currentRound?.name,
        chooser = chooser, status = status.en, statusRu = status.ru, paused = state.isTimerPaused,
        player = PhonePlayer(player.id.toString(), player.name, player.score, role),
        actions = PhoneActions(
            buzz = duringQuestion && !state.isTimerPaused && state.canBuzz(playerId),
            skip = duringQuestion && phase == GamePhase.ShowingQuestion && !state.isTimerPaused &&
                playerId !in state.failedBuzzPlayerIds && playerId !in state.skipVotePlayerIds,
            select = choosing, bid = bidding, pass = bidding && auction?.canPass == true,
            removeTheme = themeTurn && !state.settings.playAllThemes,
            selectFinalTheme = themeTurn && state.settings.playAllThemes,
            confirmStake = !state.isTimerPaused && ((final?.limit != null && !final.confirmed) || (group?.limit != null && !group.confirmed)),
            draft = editing, submit = !state.isTimerPaused && (editing || choice?.locked == false || point?.locked == false),
            assignSecret = !state.isTimerPaused && phase == GamePhase.SecretAssignment && secret?.step != null,
            chooseSecretPrice = !state.isTimerPaused && phase == GamePhase.SecretPrice && secret?.step != null,
        ),
        auction = auction, finalRound = final, choice = choice, point = point,
        directQuestion = direct, secretQuestion = secret, groupQuestion = group,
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
        a.stage, a.leaderId?.let(::findPlayer)?.name, a.bid, a.allIn, a.bidderId?.let(::findPlayer)?.name,
        when (a.stage) {
            AuctionStage.RESULT -> null
            AuctionStage.ANSWER -> answerTimerRemaining.takeIf { answerAttempt?.point == null }
            else -> timerRemaining
        },
        a.turnId.takeIf { bidding }, a.minimum.takeIf { bidding }, a.maximum.takeIf { bidding },
        a.step.takeIf { bidding }, bidding && a.canPass,
    )
}

private fun GameState.directView(): PhoneDirect? = directQuestion?.let { d ->
    PhoneDirect(d.kind, findPlayer(d.playerId)?.name, d.correctAward, d.loss,
        when (d.stage) {
            DirectStage.Result -> null
            DirectStage.Answer -> answerTimerRemaining.takeIf { answerAttempt?.point == null }
            DirectStage.Announcement -> d.seconds
        }, d.stage, d.delta)
}

private fun GameState.secretView(phase: GamePhase, id: UUID): PhoneSecret? {
    val s = secretQuestion ?: return null
    val assigning = phase == GamePhase.SecretAssignment
    val pricing = phase == GamePhase.SecretPrice
    val award = phase == GamePhase.ShowingSecretAward
    val actor = if (assigning) s.chooserId else s.recipientId
    val acting = (assigning || pricing) && actor == id
    val disclosed = s.variant == SecretVariant.PublicPrice || s.recipientId != null
    val priceVisible = s.variant != SecretVariant.NoQuestion || award
    val rangeVisible = disclosed && (priceVisible || (pricing && acting))
    return PhoneSecret(
        s.variant, if (assigning) "assignment" else if (pricing) "price" else if (award) "award" else "question",
        actor?.let(::findPlayer)?.name, s.recipientId?.let(::findPlayer)?.name, s.soloException,
        s.theme.takeIf { disclosed }, s.minimum.takeIf { rangeVisible }, s.maximum.takeIf { rangeVisible },
        s.priceStep.takeIf { rangeVisible }, s.selectedPrice.takeIf { priceVisible },
        s.seconds.takeIf { assigning || pricing }, s.step.takeIf { acting },
        if (assigning && acting) s.candidates.mapNotNull { candidate -> findPlayer(candidate)?.let { PhoneRecipient(it.id, it.name) } } else emptyList(),
    )
}

private fun GameState.reviewStatus(id: UUID): Status {
    val final = checkNotNull(finalRound)
    if (currentQuestion?.answer is Answer.Select && final.stage == ReviewStage.Outcome && final.reviewing == id) {
        return if (checkNotNull(final.scoreChange) > 0) correct else wrong
    }
    return reviewing
}

internal fun GameState.pointView(phase: GamePhase, id: UUID): PhonePoint? {
    val question = currentQuestion ?: return null
    if (question.answer !is Answer.Point) return null
    val locked = when {
        (phase == GamePhase.PlayerAnswering && answeringPlayerId == id) ||
            (phase == GamePhase.DirectAnswering && directQuestion?.playerId == id) -> answerAttempt?.point != null
        phase == GamePhase.FinalAnswering && finalRound?.roster?.contains(id) == true -> finalRound?.answers?.get(id)?.locked == true
        phase == GamePhase.GroupAnswering && groupQuestion?.roster?.contains(id) == true -> groupQuestion?.answers?.get(id)?.locked == true
        else -> return null
    }
    return PhonePoint(question.id, answerAttempt?.id, locked)
}

private fun GameState.choiceView(phase: GamePhase, id: UUID): PhoneChoice? {
    val question = currentQuestion ?: return null
    val answer = question.answer as? Answer.Select ?: return null
    val collection = phase == GamePhase.FinalAnswering || phase == GamePhase.GroupAnswering
    val locked = when {
        (phase == GamePhase.PlayerAnswering && answeringPlayerId == id) ||
            (phase == GamePhase.DirectAnswering && directQuestion?.playerId == id) -> false
        (phase == GamePhase.ShowingRejectedOption || phase == GamePhase.ShowingAnswer || phase == GamePhase.ShowingDirectResult) &&
            answerAttempt?.playerId == id && submittedOption != null -> true
        phase == GamePhase.FinalAnswering && finalRound?.roster?.contains(id) == true -> finalRound?.answers?.get(id)?.locked == true
        phase == GamePhase.GroupAnswering && groupQuestion?.roster?.contains(id) == true -> groupQuestion?.answers?.get(id)?.locked == true
        else -> return null
    }
    return PhoneChoice(question.id, answerAttempt?.id,
        if (locked) emptyList() else answer.options.mapIndexed { index, option -> PhoneOption(index, option.name, option.answer) },
        locked, if (collection) null else submittedOption?.let { if (it.correct) "correct" else "wrong" })
}

private fun GameState.groupView(id: UUID): PhoneGroup? {
    val g = groupQuestion ?: return null
    val answer = g.answers[id]
    val editing = g.phase == GamePhase.GroupAnswering && id in g.roster && answer?.locked != true
    val question = checkNotNull(currentQuestion)
    val theme = checkNotNull(currentRound).themes.first { theme -> theme.questions.any { it.id == question.id } }.name
    return PhoneGroup(question.id, g.kind, theme, question.price.takeUnless { g.kind == GroupKind.StakeAll }, g.step, g.seconds,
        g.limits[id].takeIf { g.phase == GamePhase.GroupBetting }, id in g.stakes,
        if (editing && currentQuestion?.answer is Answer.Simple) answer?.text.orEmpty() else null,
        if (editing) answer?.version ?: 0L else null, answer?.locked == true)
}

private fun GameState.finalView(id: UUID): PhoneFinal? {
    val f = finalRound ?: return null
    if (id !in f.roster) return null
    val answer = f.answers[id]
    val editing = f.phase == GamePhase.FinalAnswering && answer?.locked != true
    val themes = if (f.phase == GamePhase.FinalThemeElimination && f.remover == id) {
        val round = checkNotNull(currentRound)
        f.themes.map { PhoneFinalTheme(it, round.themes[it].name) }
    } else emptyList()
    return PhoneFinal(currentRoundIndex, f.questionNumber, f.totalQuestions, f.step, themes,
        f.limits[id].takeIf { f.phase == GamePhase.FinalBetting }, id in f.stakes,
        if (editing && currentQuestion?.answer is Answer.Simple) answer?.text.orEmpty() else null,
        if (editing) answer?.version ?: 0L else null, answer?.locked == true)
}
