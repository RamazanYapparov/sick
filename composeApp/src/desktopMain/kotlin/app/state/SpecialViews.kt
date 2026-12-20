package app.state

import app.i18n.language
import app.session.PlaybackView
import com.sick.event.*
import com.sick.model.*
import com.sick.state.GamePhase
import java.util.UUID

/** Content gates also guard native image preloading: selection is not disclosure. */
internal val GamePhase.hidesQuestionContent: Boolean get() = when (this) {
    GamePhase.Auction, GamePhase.SecretAssignment, GamePhase.SecretPrice, GamePhase.ShowingSecretAward,
    GamePhase.RevealingDirectQuestion, GamePhase.GroupBetting, GamePhase.RevealingGroupQuestion,
    GamePhase.FinalThemeElimination, GamePhase.FinalBetting, GamePhase.RevealingFinalQuestion -> true
    else -> false
}

data class SecretPriceProxy(
    val step: UUID, val playerId: UUID, val player: String,
    val minimum: Int, val maximum: Int, val priceStep: Int, val enabled: Boolean,
) {
    fun accepts(amount: Int) = amount in minimum..maximum &&
        if (priceStep > 0) (amount.toLong() - minimum) % priceStep == 0L else amount == minimum || amount == maximum
    val highestChoice: Int get() = if (priceStep > 0)
        (minimum.toLong() + (maximum.toLong() - minimum) / priceStep * priceStep).toInt() else maximum
    fun choose(amount: Int) = ChooseSecretPrice(step, playerId, amount)
}

internal fun GameState.groupReady(): Set<UUID> = groupQuestion?.let { g ->
    when (g.phase) {
        GamePhase.GroupBetting -> g.stakes.keys
        GamePhase.GroupAnswering -> g.answers.filterValues { it.locked }.keys
        else -> emptySet()
    }
}.orEmpty()

private fun GameState.questionTheme() = currentRound?.themes?.firstOrNull { theme ->
    theme.questions.any { it.id == currentQuestion?.id }
}?.name.orEmpty()

private val GroupKind.label get() = when (this) {
    GroupKind.ForAll -> language.text("Вопрос для всех", "For all")
    GroupKind.FirstCorrect -> language.text("Для всех · До первого верного ответа", "For all · First correct")
    GroupKind.StakeAll -> language.text("Ставки для всех", "Stakes for all")
}

internal fun GameState.specialPanel(host: Boolean, picture: PointPicture?): Panel? {
    val secret = secretQuestion
    if (secret != null && directQuestion == null) {
        val timer = TimerView(secret.seconds, isTimerPaused).takeIf { secret.seconds > 0 }
        val player = findPlayer(secret.recipientId ?: secret.chooserId)!!.name
        val solo = if (secret.soloException) language.text("Один игрок · ", "Solo exception · ") else ""
        if (secret.selectedPrice != null) return Panel.FinalReview(
            player, "$solo${language.text("Кот без вопроса", "Secret without a question")} · ${secret.theme}",
            secret.selectedPrice, secret.selectedPrice,
            baseLabel = language.text("Приз", "Award"), outcomeLabel = language.text("Начислено", "Awarded"),
        )
        val assignment = secret.recipientId == null
        val discloseTheme = secret.variant == SecretVariant.PublicPrice || !assignment
        val disclosePrice = secret.variant == SecretVariant.PublicPrice ||
            (!assignment && secret.variant != SecretVariant.NoQuestion)
        return Panel.FinalSetup(
            "$solo${language.secret} · $player " + if (assignment) language.text("выбирает игрока", "assigns a player")
                else language.text("выбирает цену", "chooses a price"),
            buildList {
                if (discloseTheme) add(secret.theme)
                if (disclosePrice) {
                    add("${language.price} ${secret.minimum}–${secret.maximum}" +
                        if (secret.priceStep > 0) " · ${language.text("шаг", "step")} ${secret.priceStep}" else "")
                }
                if (assignment) addAll(secret.candidates.map { findPlayer(it)!!.name })
            }, timer,
        )
    }
    directQuestion?.takeIf { it.stage == DirectStage.Announcement && it.kind != DirectKind.Auction }?.let { d ->
        val label = if (d.kind == DirectKind.NoRisk) language.noRisk else language.secret
        val solo = if (secret?.soloException == true) language.text(" · Один игрок", " · Solo exception") else ""
        return Panel.FinalSetup("$label · ${findPlayer(d.playerId)!!.name}$solo",
            listOf(secret?.theme ?: questionTheme(), "${language.potentialAward} ${d.correctAward}"),
            TimerView(d.seconds, isTimerPaused))
    }
    val g = groupQuestion ?: return null
    val timer = TimerView(g.seconds, isTimerPaused).takeIf { g.seconds > 0 }
    return when (g.phase) {
        GamePhase.GroupBetting, GamePhase.RevealingGroupQuestion -> Panel.FinalSetup(
            "${g.kind.label} · ${if (g.phase == GamePhase.GroupBetting) language.placeStakes else language.getReady}",
            listOf(questionTheme()) + if (g.kind == GroupKind.StakeAll) emptyList() else listOf(language.points(currentQuestion!!.price)), timer,
        )
        GamePhase.GroupReview -> g.reviewing?.let { id ->
            val revealed = g.answers[id].takeUnless { g.stage == ReviewStage.Name }
            Panel.FinalReview(
                player = findPlayer(id)!!.name,
                answer = revealed?.takeIf { it.point == null }?.let {
                    it.optionId?.let(::optionText) ?: it.text.ifBlank { language.noAnswer }
                } ?: language.noAnswer.takeIf { g.stage != ReviewStage.Name && revealed?.point == null },
                image = revealed?.point?.let { submitted ->
                    val target = currentQuestion!!.answer as Answer.Point
                    ShownItem(target.image.toDisplayItem(), point = target.takeIf { host },
                        submittedPoint = submitted, picture = picture)
                },
                stake = g.stakes[id].takeIf { g.stage == ReviewStage.Outcome },
                scoreChange = g.scoreChange.takeIf { g.stage == ReviewStage.Outcome },
                baseLabel = if (g.kind == GroupKind.StakeAll) language.stake else language.price,
            )
        } ?: Panel.FinalSetup("${g.kind.label} · ${language.text("Нет ответов", "No submitted answers")}", emptyList(), null)
        GamePhase.GroupAnswering, GamePhase.ShowingGroupAnswer -> null
    }
}

internal fun GameState.specialControls(playback: PlaybackView): HostControls.Final {
    val actions = mutableListOf<FinalAction>()
    var judgment: FinalJudgment? = null
    var price: SecretPriceProxy? = null
    val g = groupQuestion
    val d = directQuestion
    val s = secretQuestion
    val step = g?.step ?: d?.step ?: checkNotNull(s).step
    fun action(label: String, event: GameEvent, duringPause: Boolean = false) {
        if (!isTimerPaused || duringPause) actions.add(FinalAction(label, event))
    }
    val prompt = when {
        g != null -> {
            val ready = language.readiness(groupReady().size, g.roster.size)
            when (g.phase) {
                GamePhase.GroupBetting -> { action(language.closeBetting, CloseBetting(step)); "${g.kind.label} · $ready" }
                GamePhase.RevealingGroupQuestion -> "${g.kind.label} · ${language.getReady}"
                GamePhase.GroupAnswering -> {
                    action(language.closeAnswers, CloseAnswers(step))
                    if (g.kind == GroupKind.FirstCorrect && g.pending != null && !isTimerPaused && currentQuestion?.answer !is Answer.Select) {
                        judgment = FinalJudgment(step)
                    }
                    val pending = g.pending.takeIf { g.kind == GroupKind.FirstCorrect }?.let { id ->
                        val answer = g.answers.getValue(id)
                        val text = answer.optionId?.let(::optionText) ?: answer.text.takeIf { it.isNotBlank() }
                            ?: if (answer.point != null) language.text("Точка на изображении", "Submitted point") else language.noAnswer
                        " · ${language.text("Оцените ответ игрока", "Judge")} ${findPlayer(id)!!.name}: $text"
                    }.orEmpty()
                    "${g.kind.label} · $ready$pending"
                }
                GamePhase.GroupReview -> {
                    val player = g.reviewing?.let { "${findPlayer(it)!!.name} · ${g.cursor + 1} / ${g.reviewOrder.size}" }
                        ?: language.text("Нет ответов", "No submitted answers")
                    when (g.stage) {
                        ReviewStage.Name -> "$player · ${language.reviewTimer(isTimerPaused, g.seconds)}"
                        ReviewStage.Answer -> {
                            if (!isTimerPaused && g.reviewing != null) judgment = FinalJudgment(step)
                            player
                        }
                        ReviewStage.Outcome -> {
                            action(language.advanceReview(g.cursor >= g.reviewOrder.lastIndex), AdvanceReview(step))
                            player
                        }
                    }
                }
                GamePhase.ShowingGroupAnswer -> { action(language.proceed, EndFinal(step)); language.correctAnswer }
            }
        }
        d != null -> when (d.stage) {
            DirectStage.Announcement -> "${if (d.kind == DirectKind.NoRisk) language.noRisk else language.secret} · ${language.seconds(d.seconds)}"
            DirectStage.Answer -> {
                if (!isTimerPaused && currentQuestion?.answer !is Answer.Select) judgment = FinalJudgment(step, direct = true)
                "${findPlayer(d.playerId)!!.name} · " + if (answerAttempt?.point != null) language.text("Точка отправлена", "Point submitted") else
                    "${language.seconds(answerTimerRemaining)}${if (d.mediaHold) " · ${language.mediaHold}" else ""}"
            }
            DirectStage.Result -> { action(language.proceed, DirectContinue(step)); language.text("Ответ показан", "Answer revealed") }
        }
        s != null -> {
            when {
                s.selectedPrice != null -> { action(language.proceed, SecretContinue(step)); language.text("Приз за кота в мешке", "Secret award") }
                s.recipientId == null -> {
                    s.candidates.forEach { action(findPlayer(it)!!.name, AssignSecret(step, s.chooserId, it)) }
                    "${language.text("Передайте кота за игрока", "Assign Secret for")} ${findPlayer(s.chooserId)!!.name} · ${language.seconds(s.seconds)}"
                }
                else -> {
                    val recipientId = checkNotNull(s.recipientId)
                    price = SecretPriceProxy(step, recipientId, findPlayer(recipientId)!!.name,
                        s.minimum, s.maximum, s.priceStep, !isTimerPaused)
                    "${language.text("Выберите цену кота в мешке", "Choose Secret price")} · ${language.seconds(s.seconds)}"
                }
            }
        }
        else -> error("Special controls without a special question")
    }
    val canSkip = g?.collectionClosed != true && d?.stage != DirectStage.Result &&
        (d != null || s?.selectedPrice == null)
    if (g != null) {
        if (g.seconds > 0 || isTimerPaused || playback.media != null) action(
            if (isTimerPaused) language.resume else language.pause, PauseFinal(step, !isTimerPaused), true)
        if (canSkip) action(language.skipQuestion, SkipFinal(step), true)
    } else {
        action(if (isTimerPaused) language.resume else language.pause, if (isTimerPaused) ResumeTimer else PauseTimer, true)
        if (canSkip) action(language.skipQuestion, SkipQuestion, true)
    }
    return HostControls.Final(prompt, actions, judgment,
        playback.media.takeIf { playback.canSkipMedia && !isTimerPaused },
        step.takeIf { playback.canReplayMedia }, price)
}
