package com.sick.engine

import arrow.core.Either
import arrow.core.left
import arrow.core.raise.either
import arrow.core.raise.ensure
import arrow.core.raise.ensureNotNull
import com.sick.event.*
import com.sick.model.*
import com.sick.service.*
import com.sick.state.*
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.UUID

private val logger = KotlinLogging.logger {}

sealed class GameError(val message: String) {
    class InvalidEvent(event: GameEvent, phase: GamePhase) :
        GameError("Cannot process ${event::class.simpleName} in phase ${phase.name}")

    class PlayerError(val inner: com.sick.service.PlayerError) : GameError(inner.message)
    class QuestionNotFound(id: UUID) : GameError("Question $id not found")
    class ForbiddenSelection : GameError("Only the Chooser may select a question")
    class StaleSelection : GameError("The question selection turn has ended")
    class QuestionUnavailable : GameError("Question is played or outside the current round")
}

/**
 * [clock] is a monotonic nanosecond source used only to measure Reaction Time
 * (see docs/adr/0001-reaction-time-measured-at-host.md); tests inject a fake one.
 */
class GameEngine(
    pack: Package,
    private val chooseTheme: (List<Int>) -> Int = { it.random() },
    private val clock: () -> Long = System::nanoTime,
) {
    private val finalRound = FinalRound(chooseTheme)

    private val lock = Any()

    private var _state: GameState = GameState(pack = pack)
    val state: GameState get() = synchronized(lock) { _state }

    private var _phase: GamePhase = GamePhase.Lobby
    val phase: GamePhase get() = synchronized(lock) { _phase }

    private var _previousState: GameState = GameState(pack = pack)
    val previousState: GameState get() = synchronized(lock) { _previousState }

    private var _previousPhase: GamePhase = GamePhase.Lobby
    val previousPhase: GamePhase get() = synchronized(lock) { _previousPhase }

    // Listeners run under `lock` so addListener / removeListener / notifyListeners
    // are all serialised. The listener type therefore does not need to be
    // CopyOnWriteArrayList; we keep a regular ArrayList.
    private val listeners = mutableListOf<(EngineTransition) -> Unit>()

    /**
     * Subscribe to transitions. Each successful `process(event)` calls every
     * registered listener once with an [EngineTransition]. Listeners are invoked
     * UNDER the engine's monitor lock so they observe a consistent view, but
     * because the lock is reentrant a listener could synchronously re-enter
     * `engine.process` — DO NOT do that. Dispatch from listeners via an external
     * coroutine or another thread's queue.
     */
    fun addListener(listener: (EngineTransition) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun removeListener(listener: (EngineTransition) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    fun snapshot(): EngineSnapshot = synchronized(lock) { EngineSnapshot(_state, _phase) }

    /** Atomically subscribe and hand off the initial snapshot. Callbacks must only enqueue. */
    fun observe(listener: (EngineSnapshot) -> Unit): AutoCloseable = synchronized(lock) {
        val adapter: (EngineTransition) -> Unit = { listener(EngineSnapshot(it.state, it.phase)) }
        listeners.add(adapter)
        listener(EngineSnapshot(_state, _phase))
        AutoCloseable { removeListener(adapter) }
    }

    /** Correlate a command result with the exact revision at which it was decided. */
    fun processObserved(event: GameEvent): EngineResult = synchronized(lock) {
        EngineResult(process(event), EngineSnapshot(_state, _phase))
    }

    fun process(event: GameEvent): Either<GameError, GameState> = synchronized(lock) {
        logger.trace { "process: event=${event::class.simpleName}, phase=$_phase, thread=${Thread.currentThread().name}" }

        validateEventForPhase(event)?.let {
            logger.warn { "process: rejected ${event::class.simpleName} in phase $_phase: ${it.message}" }
            return@synchronized it.left()
        }

        return@synchronized applyEvent(event).map { newState ->
            val oldState = _state
            val oldPhase = _phase
            _previousState = if ((oldState.finalRound != null &&
                    oldState.finalRound.questionNumber != newState.finalRound?.questionNumber) ||
                (oldState.groupQuestion != null && newState.groupQuestion == null) ||
                (oldState.secretQuestion != null && newState.secretQuestion == null)
            ) oldState.copy(finalRound = null, groupQuestion = null, secretQuestion = null) else oldState
            _previousPhase = oldPhase
            _state = newState
            _phase = nextPhase(event, oldState)
            _state = _state.copy(
                revision = oldState.revision + 1,
                selectionTurn = oldState.selectionTurn + if (_phase == GamePhase.ChoosingQuestion && oldPhase != _phase) 1 else 0,
            )
            logger.debug { "process: ${event::class.simpleName} $_previousPhase -> $_phase (${_state.timerRemaining}s)" }
            notifyListeners(event, oldState)
            _state
        }
    }

    private fun validateEventForPhase(event: GameEvent): GameError? {
        _state.groupQuestion?.let { group ->
            return when {
                event is AdjustPlayerScore || event is FinalEvent -> null
                event == SkipQuestion && !group.collectionClosed -> null
                else -> GameError.InvalidEvent(event, _phase)
            }
        }
        if (_state.auction == null && (_state.directQuestion != null || _state.secretQuestion != null)) {
            val direct = _state.directQuestion
            val allowed = when {
                event is AdjustPlayerScore -> true
                event == SkipQuestion -> direct?.stage != DirectStage.Result && _phase != GamePhase.ShowingSecretAward
                event == PauseTimer -> !_state.isTimerPaused
                event == ResumeTimer -> _state.isTimerPaused
                _state.isTimerPaused -> false
                event is DirectEvent -> direct != null
                event is SecretEvent -> direct == null
                event is SubmitOption || event is SubmitPoint -> direct?.stage == DirectStage.Answer
                event is AnswerTimerEvent -> direct?.stage == DirectStage.Answer && !direct.mediaHold &&
                    event.attemptId == _state.answerAttempt?.id && _state.answerAttempt?.point == null
                else -> false
            }
            return if (allowed) null else GameError.InvalidEvent(event, _phase)
        }
        if (_state.auction != null) {
            if (_state.isTimerPaused && event !is ResumeTimer && event !is AdjustPlayerScore && event !is SkipQuestion)
                return GameError.InvalidEvent(event, _phase)
            when (event) {
                is PlayerBuzzed, HostSkippedAnswer -> return GameError.InvalidEvent(event, _phase)
                QuestionRevealed -> if (_state.auctionMediaHold) return null
                is AnswerTimerEvent -> if (_state.auctionMediaHold) return GameError.InvalidEvent(event, _phase)
                PauseTimer -> if (!_state.isTimerPaused) return null
                ResumeTimer -> if (_state.isTimerPaused) return null
                else -> Unit
            }
        }
        val allowed = when (_phase) {
            is GamePhase.Group, GamePhase.SecretAssignment, GamePhase.SecretPrice, GamePhase.ShowingSecretAward,
            GamePhase.RevealingDirectQuestion, GamePhase.DirectAnswering, GamePhase.ShowingDirectResult ->
                return GameError.InvalidEvent(event, _phase)
            is GamePhase.Final -> return if (event is FinalEvent || event is AdjustPlayerScore) null
                else GameError.InvalidEvent(event, _phase)
            GamePhase.Lobby -> setOf(
                PlayerJoined::class,
                PlayerLeft::class,
                PlayerRenamed::class,
                ConfigureGame::class,
                StartGame::class,
                AdjustPlayerScore::class,
            )
            GamePhase.ChoosingPlayer -> setOf(SelectActivePlayer::class, SkipRound::class, AdjustPlayerScore::class, PlayerLeft::class)
            GamePhase.ChoosingQuestion -> setOf(QuestionSelected::class, PlayerSelectedQuestion::class, SkipRound::class, AdjustPlayerScore::class, PlayerLeft::class)
            GamePhase.Auction -> return when (event) {
                is AuctionEvent, SkipQuestion, is AdjustPlayerScore -> null
                else -> GameError.InvalidEvent(event, _phase)
            }
            GamePhase.RevealingQuestion -> setOf(QuestionRevealed::class, SkipQuestion::class, AdjustPlayerScore::class)
            GamePhase.ShowingQuestion -> setOf(
                PlayerBuzzed::class,
                PlayerSkipped::class,
                PauseTimer::class,
                ResumeTimer::class,
                TimerTick::class,
                TimerExpired::class,
                SkipQuestion::class,
                AdjustPlayerScore::class,
            )
            GamePhase.PlayerAnswering -> setOf(
                PlayerBuzzed::class,
                SubmitOption::class,
                SubmitPoint::class,
                HostAccepted::class,
                HostRejected::class,
                HostSkippedAnswer::class,
                SkipQuestion::class,
                AdjustPlayerScore::class,
                PauseTimer::class,
                ResumeTimer::class,
                AnswerTimerTick::class,
                AnswerTimerExpired::class,
            )
            GamePhase.ShowingRejectedOption -> setOf(RejectedOptionShown::class, AdjustPlayerScore::class)
            GamePhase.ShowingAnswer -> setOf(AnswerShown::class, AdjustPlayerScore::class)
            GamePhase.RoundEnd -> setOf(NextRound::class, AdjustPlayerScore::class, PlayerLeft::class)
            GamePhase.GameOver -> setOf(AdjustPlayerScore::class, PlayerLeft::class)
        }
        if (event::class !in allowed) {
            return GameError.InvalidEvent(event, _phase)
        }

        return when (event) {
            is PauseTimer -> if (_state.isTimerPaused || _state.answerAttempt?.point != null) {
                GameError.InvalidEvent(event, _phase)
            } else null
            is ResumeTimer -> if (!_state.isTimerPaused) GameError.InvalidEvent(event, _phase) else null
            is PlayerBuzzed, is PlayerSkipped -> if (_state.isTimerPaused) GameError.InvalidEvent(event, _phase) else null
            is HostAccepted, HostRejected -> if (_state.currentQuestion?.answer is Answer.Select) {
                GameError.InvalidEvent(event, _phase)
            } else null
            // Playback runs on the EDT and may not have seen a phone submission yet.
            is AnswerTimerEvent -> {
                val attempt = _state.answerAttempt
                if (attempt == null || attempt.id != event.attemptId || attempt.point != null ||
                    (event is AnswerTimerExpired && _state.isTimerPaused)
                ) GameError.InvalidEvent(event, _phase) else null
            }
            // A started game keeps at least one player.
            is PlayerLeft -> if (_phase != GamePhase.Lobby && _state.players.size <= 1) GameError.InvalidEvent(event, _phase) else null
            else -> null
        }
    }

    private fun applyEvent(event: GameEvent): Either<GameError, GameState> = either {
        when (event) {
            is PlayerJoined  -> _state.addPlayer(event.name).mapLeft { GameError.PlayerError(it) }.bind()
            is PlayerLeft    -> _state.removePlayer(event.playerId).mapLeft { GameError.PlayerError(it) }.bind()
                .let { if (it.activePlayerId == event.playerId) it.copy(activePlayerId = null) else it }
            is PlayerRenamed -> _state.renamePlayer(event.playerId, event.newName).mapLeft { GameError.PlayerError(it) }.bind()
            is ConfigureGame -> _state.copy(settings = event.settings.copy(timers = java.util.Map.copyOf(event.settings.timers)))
            is StartGame, is NextRound -> {
                val index = if (event == StartGame) 0 else _state.currentRoundIndex + 1
                val entering = _state.copy(
                    currentRoundIndex = index, currentQuestion = null, answerAttempt = null,
                    finalRound = null, auction = null, directQuestion = null, secretQuestion = null, groupQuestion = null,
                    auctionMediaHold = false,
                    buzzWindowOpenedAtNanos = null, buzzes = emptyList(),
                    failedBuzzPlayerIds = emptySet(), skipVotePlayerIds = emptySet(),
                    timerRemaining = 0, answerTimerRemaining = 0, isTimerPaused = false,
                )
                if (entering.currentRound?.type == RoundType.Final) {
                    ensure(entering.players.isNotEmpty()) { GameError.InvalidEvent(event, _phase) }
                    finalRound.enter(entering.copy(activePlayerId = null))
                } else entering
            }
            is FinalEvent -> if (_state.groupQuestion != null) _state.applyGroup(event, _phase).bind()
                else finalRound.apply(_state, event).bind()
            is DirectEvent -> ensureNotNull(_state.advanceDirect(event)) { GameError.InvalidEvent(event, _phase) }
            is SecretEvent -> ensureNotNull(_state.advanceSecret(event, chooseTheme)) { GameError.InvalidEvent(event, _phase) }
            is AuctionEvent -> ensureNotNull(_state.advanceAuction(event)) { GameError.InvalidEvent(event, _phase) }

            is SelectActivePlayer -> _state.copy(activePlayerId = event.playerId)

            is QuestionSelected, is PlayerSelectedQuestion -> {
                val questionId = when (event) {
                    is QuestionSelected -> event.questionId
                    is PlayerSelectedQuestion -> {
                        ensureKnownPlayer(event.playerId).bind()
                        ensure(event.playerId == _state.activePlayerId) { GameError.ForbiddenSelection() }
                        ensure(event.selectionTurn == _state.selectionTurn) { GameError.StaleSelection() }
                        event.questionId
                    }
                    else -> error("Not a selection")
                }
                val question = ensureNotNull(findQuestion(questionId)) { GameError.QuestionNotFound(questionId) }
                ensure(questionId !in _state.playedQuestionIds &&
                    _state.currentRound?.themes?.any { theme -> theme.questions.any { it.id == questionId } } == true
                ) { GameError.QuestionUnavailable() }
                val selected = _state.copy(
                    currentQuestion = question,
                    playedQuestionIds = _state.playedQuestionIds + questionId,
                    answerAttempt = null,
                    timerRemaining = _state.timerSeconds,
                    answerTimerRemaining = _state.answerTimerSeconds,
                    isTimerPaused = false,
                    failedBuzzPlayerIds = emptySet(),
                    skipVotePlayerIds = emptySet(),
                    buzzWindowOpenedAtNanos = null,
                    buzzes = emptyList(),
                )
                if (question.type != Question.Type.Simple) {
                    ensureKnownPlayer(ensureNotNull(selected.activePlayerId) { GameError.ForbiddenSelection() }).bind()
                }
                when (val type = question.type) {
                    Question.Type.Stake -> selected.startAuction()
                    Question.Type.NoRisk -> selected.startDirect(DirectKind.NoRisk, checkNotNull(selected.activePlayerId), question.price * 2, 0)
                    is Question.Type.Secret -> selected.startSecret(type)
                    is Question.Type.ForAll -> selected.startGroup(if (type.firstCorrect) GroupKind.FirstCorrect else GroupKind.ForAll)
                    Question.Type.StakeAll -> selected.startGroup(GroupKind.StakeAll)
                    Question.Type.Simple -> selected
                }
            }

            is QuestionRevealed -> if (_state.auctionMediaHold) _state.copy(
                auctionMediaHold = false, directQuestion = _state.directQuestion?.copy(mediaHold = false),
            )
                else _state.withOpenBuzzWindow()

            // Both a phone Buzz and a Host Pick arrive here. In ShowingQuestion the
            // first one makes the Answering Player; in PlayerAnswering it is a Late Buzz.
            is PlayerBuzzed -> {
                ensureKnownPlayer(event.playerId).bind()
                ensure(_state.canBuzz(event.playerId)) { GameError.InvalidEvent(event, _phase) }
                val openedAt = ensureNotNull(_state.buzzWindowOpenedAtNanos) { GameError.InvalidEvent(event, _phase) }
                val buzzes = _state.buzzes + Buzz(event.playerId, (clock() - openedAt) / 1_000_000)
                if (_phase == GamePhase.ShowingQuestion) {
                    _state.copy(
                        answerAttempt = AnswerAttempt(event.playerId),
                        answerTimerRemaining = _state.answerTimerSeconds,
                        buzzes = buzzes,
                    )
                } else {
                    _state.copy(buzzes = buzzes)
                }
            }

            is SubmitPoint -> {
                val attempt = ensureNotNull(_state.answerAttempt) { GameError.InvalidEvent(event, _phase) }
                ensure(!_state.isTimerPaused && attempt.point == null && attempt.playerId == event.playerId &&
                    attempt.id == event.attemptId && _state.acceptsPoint(event.questionId, event.point)
                ) { GameError.InvalidEvent(event, _phase) }
                _state.copy(answerAttempt = attempt.copy(point = event.point))
            }
            is SubmitOption -> {
                val attempt = ensureNotNull(_state.answerAttempt) { GameError.InvalidEvent(event, _phase) }
                ensure(!_state.isTimerPaused && event.playerId == _state.answeringPlayerId &&
                    attempt.id == event.attemptId
                ) { GameError.InvalidEvent(event, _phase) }
                val option = ensureNotNull(_state.option(event.questionId, event.optionId)) {
                    GameError.InvalidEvent(event, _phase)
                }
                val scored = if (option.correct) {
                    finalizePlayerSuccess(event, ScoreMultiplier.FULL).bind()
                } else {
                    finalizePlayerFailure(event, penalize = true).bind()
                }
                scored.copy(answerAttempt = attempt.copy(optionId = event.optionId))
            }
            is RejectedOptionShown -> {
                ensure(event.attemptId == _state.answerAttempt?.id) { GameError.InvalidEvent(event, _phase) }
                _state.withOpenBuzzWindow()
            }

            is PlayerSkipped -> {
                ensure(event.playerId !in _state.failedBuzzPlayerIds) { GameError.InvalidEvent(event, _phase) }
                ensure(event.playerId !in _state.skipVotePlayerIds) { GameError.InvalidEvent(event, _phase) }
                val voted = _state.updatePlayer(event.playerId) { player ->
                    player.copy(stats = player.stats.copy(skipVotes = player.stats.skipVotes + 1))
                }.mapLeft { GameError.PlayerError(it) }.bind()
                    .copy(skipVotePlayerIds = _state.skipVotePlayerIds + event.playerId)
                if (voted.allPlayersAccountedFor()) {
                    voted.copy(
                        skipVotePlayerIds = emptySet(),
                        failedBuzzPlayerIds = emptySet(),
                        answerAttempt = null,
                        timerRemaining = 0,
                        isTimerPaused = false,
                    )
                } else {
                    voted
                }
            }

            is PauseTimer -> _state.copy(
                isTimerPaused = true,
                directQuestion = _state.directQuestion?.copy(step = UUID.randomUUID()),
                secretQuestion = _state.secretQuestion?.copy(step = UUID.randomUUID()),
                answerAttempt = if (_state.directQuestion != null) _state.answerAttempt?.copy(id = UUID.randomUUID()) else _state.answerAttempt,
            )
            // Resuming a paused question opens a fresh Buzz Window; resuming while
            // a player answers keeps the current one.
            is ResumeTimer -> if (_phase == GamePhase.ShowingQuestion) {
                _state.copy(isTimerPaused = false).withOpenBuzzWindow()
            } else {
                _state.copy(
                    isTimerPaused = false,
                    directQuestion = _state.directQuestion?.copy(step = UUID.randomUUID()),
                    secretQuestion = _state.secretQuestion?.copy(step = UUID.randomUUID()),
                    answerAttempt = if (_state.directQuestion != null) _state.answerAttempt?.copy(id = UUID.randomUUID()) else _state.answerAttempt,
                )
            }
            is TimerTick -> if (_state.isTimerPaused) {
                _state
            } else {
                _state.copy(timerRemaining = (_state.timerRemaining - 1).coerceAtLeast(0))
            }
            is AnswerTimerTick -> if (_state.isTimerPaused) {
                _state
            } else {
                _state.copy(answerTimerRemaining = (_state.answerTimerRemaining - 1).coerceAtLeast(0))
            }
            is AnswerTimerExpired -> finalizePlayerFailure(event, penalize = true).bind()
            is TimerExpired -> if (_state.isTimerPaused) {
                _state
            } else {
                _state.copy(answerAttempt = null, isTimerPaused = false)
            }
            is SkipQuestion -> if (_state.auction != null || _state.directQuestion != null ||
                _state.secretQuestion != null || _state.groupQuestion != null
            ) _state.exitQuestion() else _state.copy(
                answerAttempt = null,
                timerRemaining = 0,
                isTimerPaused = false,
                failedBuzzPlayerIds = emptySet(),
            )

            is HostAccepted -> finalizePlayerSuccess(event, event.multiplier).bind()
            is HostRejected -> finalizePlayerFailure(event, penalize = true).bind()
            is HostSkippedAnswer -> finalizePlayerFailure(event, penalize = false).bind()

            is AnswerShown -> _state.exitQuestion()

            is SkipRound -> {
                val allRoundIds = _state.currentRound
                    ?.themes?.flatMap { it.questions }?.map { it.id }?.toSet()
                    ?: emptySet()
                _state.copy(
                    playedQuestionIds = _state.playedQuestionIds + allRoundIds,
                    currentQuestion = null,
                    answerAttempt = null,
                    timerRemaining = 0,
                    isTimerPaused = false,
                    failedBuzzPlayerIds = emptySet(),
                    buzzWindowOpenedAtNanos = null,
                    buzzes = emptyList(),
                )
            }

            is AdjustPlayerScore -> _state.updatePlayer(event.playerId) { player ->
                player.copy(score = player.score + event.delta)
            }.mapLeft { GameError.PlayerError(it) }.bind()
        }
    }

    private fun GameState.exitQuestion() = exitRegularQuestion()

    private fun finalizePlayerSuccess(event: GameEvent, multiplier: ScoreMultiplier): Either<GameError, GameState> = either {
        if (_state.directQuestion != null) return@either _state.settleDirect(multiplier)
        val playerId = ensureNotNull(_state.answeringPlayerId) { GameError.InvalidEvent(event, _phase) }
        val question = ensureNotNull(_state.currentQuestion) { GameError.InvalidEvent(event, _phase) }
        _state.updatePlayer(playerId) { player ->
            player.addScore(question.price, multiplier).copy(
                stats = player.stats.recordAnswer(isCorrect = true, _state.buzzes.first().reactionMillis),
            )
        }.mapLeft { GameError.PlayerError(it) }.bind()
            .copy(activePlayerId = playerId, answerAttempt = null, isTimerPaused = false)
    }

    /**
     * Shared handler for wrong answers, timeouts and Skip Answer:
     * subtract the question price from the answering player when [penalize] is set,
     * flag their buzz as failed, and either reset per-question bookkeeping (if that
     * was the last player accounted for) or leave the question open for the rest.
     */
    private fun finalizePlayerFailure(
        event: GameEvent,
        penalize: Boolean,
    ): Either<GameError, GameState> = either {
        if (_state.directQuestion != null) return@either _state.settleDirect(null)
        val pid = ensureNotNull(_state.answeringPlayerId) { GameError.InvalidEvent(event, _phase) }
        val question = ensureNotNull(_state.currentQuestion) { GameError.InvalidEvent(event, _phase) }
        val newFailedIds = _state.failedBuzzPlayerIds + pid
        val allAccounted = _state.copy(failedBuzzPlayerIds = newFailedIds).allPlayersAccountedFor()
        val afterDeduction = if (penalize) {
            _state.updatePlayer(pid) { player ->
                player.subtractScore(question.price).copy(
                    stats = player.stats.recordAnswer(isCorrect = false, _state.buzzes.first().reactionMillis),
                )
            }.mapLeft { GameError.PlayerError(it) }.bind()
        } else {
            _state
        }
        if (allAccounted) {
            afterDeduction.copy(
                answerAttempt = null,
                skipVotePlayerIds = emptySet(),
                failedBuzzPlayerIds = emptySet(),
                timerRemaining = 0,
                answerTimerRemaining = _state.answerTimerSeconds,
                isTimerPaused = false,
            )
        } else {
            val remaining = afterDeduction.copy(
                answerAttempt = null,
                failedBuzzPlayerIds = newFailedIds,
                answerTimerRemaining = _state.answerTimerSeconds,
            )
            if (event is SubmitOption) {
                remaining.copy(buzzWindowOpenedAtNanos = null, isTimerPaused = false)
            } else remaining.withOpenBuzzWindow()
        }
    }

    private fun GameState.withOpenBuzzWindow(): GameState =
        copy(buzzWindowOpenedAtNanos = clock(), buzzes = emptyList(), answerAttempt = null)

    private fun nextPhase(event: GameEvent, oldState: GameState): GamePhase {
        _state.groupQuestion?.let { return it.phase }
        if (_state.auction == null) {
            _state.directQuestion?.let { direct ->
                return when (direct.stage) {
                    DirectStage.Announcement -> GamePhase.RevealingDirectQuestion
                    DirectStage.Answer -> GamePhase.DirectAnswering
                    DirectStage.Result -> GamePhase.ShowingDirectResult
                }
            }
            _state.secretQuestion?.let { secret ->
                return when {
                    secret.selectedPrice != null -> GamePhase.ShowingSecretAward
                    secret.recipientId != null -> GamePhase.SecretPrice
                    else -> GamePhase.SecretAssignment
                }
            }
        }
        if (oldState.groupQuestion != null || oldState.secretQuestion != null ||
            (oldState.directQuestion != null && oldState.auction == null)
        ) return afterQuestion()
        return when (event) {
        is DirectEvent, is SecretEvent -> _phase
        is StartGame, is NextRound -> _state.finalRound?.phase ?: when {
            _state.isGameOver -> GamePhase.GameOver
            _state.currentRound?.type == RoundType.Final -> GamePhase.RoundEnd
            else -> GamePhase.ChoosingPlayer
        }
        is FinalEvent -> _state.finalRound?.phase ?: GamePhase.RoundEnd
        is SelectActivePlayer -> GamePhase.ChoosingQuestion
        is QuestionSelected, is PlayerSelectedQuestion, is AuctionEvent -> when (_state.auction?.stage) {
            null -> GamePhase.RevealingQuestion
            AuctionStage.ANSWER -> GamePhase.PlayerAnswering
            else -> GamePhase.Auction
        }
        is QuestionRevealed, is RejectedOptionShown ->
            if (_state.auction != null) GamePhase.PlayerAnswering else GamePhase.ShowingQuestion
        is PlayerBuzzed -> GamePhase.PlayerAnswering
        is PlayerSkipped -> {
            val newSkipVotes = oldState.skipVotePlayerIds + event.playerId
            if (oldState.copy(skipVotePlayerIds = newSkipVotes).allPlayersAccountedFor()) {
                GamePhase.ShowingAnswer
            } else {
                GamePhase.ShowingQuestion
            }
        }
        is TimerExpired -> if (_state.isTimerPaused) GamePhase.ShowingQuestion else GamePhase.ShowingAnswer
        is SkipQuestion -> if (oldState.auction != null) afterQuestion() else GamePhase.ShowingAnswer
        is HostAccepted -> GamePhase.ShowingAnswer
        // Failure bookkeeping is cleared when the last eligible player answers.
        is SubmitOption -> if (event.playerId in _state.failedBuzzPlayerIds) GamePhase.ShowingRejectedOption
            else GamePhase.ShowingAnswer
        is HostRejected, is HostSkippedAnswer, is AnswerTimerExpired -> nextFailurePhase(oldState, oldState.answeringPlayerId)
        is SkipRound -> GamePhase.RoundEnd
        is AnswerShown -> afterQuestion()
        // The host picks a new chooser when the current one is removed.
        is PlayerLeft -> if (_phase == GamePhase.ChoosingQuestion && oldState.activePlayerId == event.playerId) GamePhase.ChoosingPlayer else _phase
        // Phase-preserving events: every arm keeps the FSM in `_phase`.
        is PauseTimer, is ResumeTimer,
        is PlayerJoined, is PlayerRenamed, is ConfigureGame,
        is TimerTick, is AdjustPlayerScore, is AnswerTimerTick, is SubmitPoint -> _phase
    }

    }

    private fun afterQuestion() = when {
        _state.isGameOver -> GamePhase.GameOver
        _state.isRoundComplete -> GamePhase.RoundEnd
        else -> GamePhase.ChoosingQuestion
    }

    private fun nextFailurePhase(oldState: GameState, playerId: UUID?): GamePhase {
        if (oldState.auction != null) return GamePhase.ShowingAnswer
        val newFailedIds =
            if (playerId != null) oldState.failedBuzzPlayerIds + playerId
            else oldState.failedBuzzPlayerIds
        val candidate = oldState.copy(failedBuzzPlayerIds = newFailedIds)
        return if (candidate.allPlayersAccountedFor()) GamePhase.ShowingAnswer else GamePhase.ShowingQuestion
    }

    /** A phone may still hold the id of a player the host removed, or of a game the host has since replaced. */
    private fun ensureKnownPlayer(id: UUID): Either<GameError, Unit> = either {
        ensureNotNull(_state.findPlayer(id)) { GameError.PlayerError(PlayerError.NotFound(id)) }
    }

    private fun findQuestion(id: UUID): Question<*>? =
        _state.pack.rounds
            .flatMap { it.themes }
            .flatMap { it.questions }
            .find { it.id == id }

    private fun notifyListeners(event: GameEvent, oldState: GameState) {
        val transition = EngineTransition(event, oldState, _state, _previousPhase, _phase)
        listeners.forEach { it(transition) }
    }
}
