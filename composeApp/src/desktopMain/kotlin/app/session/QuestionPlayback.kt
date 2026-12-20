package app.session

import app.state.QuestionDisplayItem
import app.state.displayContents
import app.state.isPlayable
import app.state.optionText
import com.sick.engine.EngineTransition
import com.sick.engine.GameEngine
import com.sick.engine.GameTimer
import com.sick.event.AnswerShown
import com.sick.event.AnswerTimerExpired
import com.sick.event.AnswerTimerTick
import com.sick.event.AuctionExpired
import com.sick.event.AuctionTick
import com.sick.event.FinalTick
import com.sick.event.DirectTick
import com.sick.event.DirectQuestionRevealed
import com.sick.event.DirectVerdict
import com.sick.event.DirectContinue
import com.sick.event.SecretTick
import com.sick.event.GameEvent
import com.sick.event.HostAccepted
import com.sick.event.HostRejected
import com.sick.event.HostSkippedAnswer
import com.sick.event.PauseTimer
import com.sick.event.QuestionRevealed
import com.sick.event.RejectedOptionShown
import com.sick.event.ResumeTimer
import com.sick.event.SubmitOption
import com.sick.event.SubmitPoint
import com.sick.event.TimerExpired
import com.sick.event.TimerTick
import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.GameState
import com.sick.model.GameTimerSetting.*
import com.sick.state.GamePhase
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private val logger = KotlinLogging.logger {}

/** What the windows render of the question's or answer's content and media. */
data class PlaybackView(
    /**
     * The content on screen, set once when its queue starts: the question's
     * in ShowingQuestion and PlayerAnswering, the answer's in ShowingAnswer,
     * otherwise empty.
     */
    val items: List<QuestionDisplayItem> = emptyList(),
    /** The one media shown right now, or null when none is; its index counts the playable [items]. */
    val media: MediaSlot? = null,
    val canSkipMedia: Boolean = false,
    val canReplayMedia: Boolean = false,
    /** Last judgement, animated once per revision even if the answer panel closes immediately. */
    val feedback: AnswerFeedback? = null,
    val mediaHold: Boolean = false,
)

enum class Verdict { Correct, Wrong, TimedOut }

data class AnswerFeedback(val revision: Long, val playerName: String, val verdict: Verdict, val choice: String? = null)

/**
 * The media at [index] among the playable items of the content on screen (the
 * question's, or the answer's in ShowingAnswer). A player is created per
 * ([generation], [index]) and reports its end with exactly those two values.
 */
data class MediaSlot(
    val index: Int,
    val generation: Int,
    val paused: Boolean,
)

/**
 * Owns the timing of a question: the question and answer timers, the reveal and
 * answer delays, and the media queue (Media Hold, Media Replay, pause on Buzz).
 *
 * Not thread-safe: every call, including [onTransition], must come from one
 * thread, the one [scope] runs on. [onTransition] never calls `engine.process`
 * synchronously, so it is safe to call from an engine listener.
 */
class QuestionPlayback(
    private val engine: GameEngine,
    private val scope: CoroutineScope,
) {
    private companion object {
        // Native callbacks can outlive a reset. Never reuse a slot across playback instances.
        val generations = java.util.concurrent.atomic.AtomicInteger()
    }

    private data class Track(val index: Int, val ended: Boolean)

    private val questionTimer = GameTimer(
        onTick = { engine.process(TimerTick) },
        onExpired = { engine.process(TimerExpired) },
        scope = scope,
        name = "question-timer",
    )
    private var answerTimer: GameTimer? = null
    private var auctionTimer: GameTimer? = null
    private var answerDelayRemaining = 0
    private var finalClock: Job? = null
    private var delayJob: Job? = null

    private var phase: GamePhase = engine.phase
    private var state: GameState = engine.state
    private var items: List<QuestionDisplayItem> = emptyList()
    private var queueSize = 0
    private var track: Track? = null
    private var generation = 0
    private var mediaHold = false
    private var endedWhilePaused = false
    private var feedback: AnswerFeedback? = null
    private var closed = false

    val view: PlaybackView
        get() {
            val answering = phase == GamePhase.PlayerAnswering
            val isQuestion = phase == GamePhase.ShowingQuestion || phase == GamePhase.FinalAnswering ||
                phase == GamePhase.GroupAnswering || phase == GamePhase.DirectAnswering ||
                (answering && state.auction != null)
            val persistentResult = phase == GamePhase.ShowingDirectResult || phase == GamePhase.ShowingGroupAnswer
            val current = track
            val paused = (answering && state.auction == null) || phase == GamePhase.ShowingRejectedOption || state.isTimerPaused
            return PlaybackView(
                items = items,
                media = current?.let { MediaSlot(it.index, generation, paused = paused && !it.ended) },
                canSkipMedia = (isQuestion || persistentResult || phase == GamePhase.ShowingFinalAnswer) &&
                    current?.ended == false && !state.isTimerPaused,
                canReplayMedia = isQuestion && !state.isTimerPaused && !mediaHold &&
                    !state.auctionMediaHold && state.directQuestion?.mediaHold != true && queueSize > 0,
                feedback = feedback,
                mediaHold = mediaHold,
            )
        }

    fun onTransition(transition: EngineTransition) {
        if (closed) return
        phase = transition.phase
        state = transition.state
        feedback = when (val event = transition.event) {
            is SubmitOption -> transition.feedback(
                if ((checkNotNull(state.currentQuestion).answer as Answer.Select).options[event.optionId].correct)
                    Verdict.Correct else Verdict.Wrong
            )
            is DirectVerdict -> transition.feedback(if (event.correct) Verdict.Correct else Verdict.Wrong)
            is HostAccepted -> transition.feedback(Verdict.Correct)
            HostRejected -> transition.feedback(Verdict.Wrong)
            is AnswerTimerExpired -> transition.feedback(Verdict.TimedOut)
            HostSkippedAnswer, is RejectedOptionShown -> null
            // A skip or question timeout can reveal the answer without judging anyone.
            else -> if (phase == GamePhase.ShowingAnswer && transition.previousPhase != phase) null else feedback
        }
        if (phase == GamePhase.Auction) {
            if (phase != transition.previousPhase) {
                feedback = null
                stopTimers()
                delayJob?.cancel()
                clearMedia()
            }
            if (state.auction?.turnId != transition.previousState.auction?.turnId ||
                state.isTimerPaused != transition.previousState.isTimerPaused) {
                syncAuctionClock()
            }
            return
        }
        if (phase == GamePhase.SecretAssignment || phase == GamePhase.SecretPrice ||
            phase == GamePhase.ShowingSecretAward || phase == GamePhase.RevealingDirectQuestion ||
            phase == GamePhase.DirectAnswering || phase == GamePhase.ShowingDirectResult) {
            if (phase != transition.previousPhase) {
                stopTimers()
                delayJob?.cancel()
                clearMedia()
                when (phase) {
                    GamePhase.DirectAnswering -> {
                        feedback = null
                        startQueue(state.currentQuestion?.contents.orEmpty())
                        mediaHold = queueSize > 0
                    }
                    GamePhase.ShowingDirectResult -> {
                        startQueue((state.currentQuestion?.answer as? Answer.Simple)?.contents.orEmpty())
                        answerDelayRemaining = if (queueSize == 0) state.settings[SHOW_ANSWER] else 0
                    }
                    else -> feedback = null
                }
            }
            if (state.isTimerPaused) {
                stopTimers()
                delayJob?.cancel()
            } else {
                consumePausedCompletion()
                if (phase == GamePhase.DirectAnswering &&
                    (phase != transition.previousPhase || state.directQuestion?.step != transition.previousState.directQuestion?.step ||
                        transition.event is DirectQuestionRevealed)) startAnswerTimer()
                if (phase == GamePhase.ShowingDirectResult &&
                    (phase != transition.previousPhase || transition.previousState.isTimerPaused)) resumeAnswerDelay()
                if (transition.event is SubmitPoint) answerTimer?.stop()
                if (state.secretQuestion?.step != transition.previousState.secretQuestion?.step ||
                    state.directQuestion?.step != transition.previousState.directQuestion?.step) syncSpecialClock()
            }
            return
        }
        if (phase is GamePhase.Final || phase is GamePhase.Group) {
            feedback = null
            if (phase != transition.previousPhase ||
                state.finalRound?.questionNumber != transition.previousState.finalRound?.questionNumber) {
                stopTimers()
                delayJob?.cancel()
                clearMedia()
                when (phase) {
                    GamePhase.FinalAnswering, GamePhase.GroupAnswering -> {
                        startQueue(state.currentQuestion?.contents.orEmpty())
                        mediaHold = queueSize > 0
                    }
                    GamePhase.ShowingFinalAnswer, GamePhase.ShowingGroupAnswer ->
                        startQueue((state.currentQuestion?.answer as? Answer.Simple)?.contents.orEmpty())
                    else -> Unit
                }
            }
            if (!state.isTimerPaused) consumePausedCompletion()
            if (state.finalRound?.step != transition.previousState.finalRound?.step ||
                state.groupQuestion?.step != transition.previousState.groupQuestion?.step) syncFinalClock()
            return
        }
        if (transition.phase != transition.previousPhase) {
            enter(transition.previousPhase)
            return
        }
        when (transition.event) {
            is SubmitPoint -> answerTimer?.stop()
            QuestionRevealed -> if (phase == GamePhase.PlayerAnswering) startAnswerTimer()
            PauseTimer -> {
                stopTimers()
                delayJob?.cancel()
            }
            ResumeTimer -> {
                if (endedWhilePaused) {
                    endedWhilePaused = false
                    // Advance the slot before publishing this transition, but defer any engine event.
                    finishTrack(checkNotNull(track), resuming = true)
                }
                when (phase) {
                    GamePhase.PlayerAnswering -> startAnswerTimer()
                    GamePhase.ShowingAnswer -> resumeAnswerDelay()
                    else -> startQuestionTimerIfDue(offsetSeconds = 0)
                }
            }
            else -> Unit
        }
    }

    private fun EngineTransition.feedback(verdict: Verdict): AnswerFeedback {
        // Judging clears the Answering Player, including when a wrong answer ends the question.
        val player = checkNotNull(previousState.answeringPlayerId?.let(previousState::findPlayer))
        val choice = (event as? SubmitOption)?.optionId?.let { state.optionText(it) }
            ?: state.answerAttempt?.optionId?.let { state.optionText(it) }
        return AnswerFeedback(state.revision, player.name, verdict, choice)
    }

    /** A player at ([generation], [index]) finished, failed, or could not start. Stale and duplicate reports are ignored. */
    fun onMediaEnded(generation: Int, index: Int) {
        val current = track ?: return
        if (closed || generation != this.generation || index != current.index || current.ended) return
        // A native completion can already be queued when Pause reaches the EDT.
        endedWhilePaused = state.isTimerPaused || engine.state.isTimerPaused
        if (!endedWhilePaused) finishTrack(current, resuming = false)
    }

    private fun consumePausedCompletion() {
        if (!endedWhilePaused) return
        endedWhilePaused = false
        track?.let { finishTrack(it, resuming = true) }
    }

    private fun finishTrack(current: Track, resuming: Boolean) {
        if (current.index + 1 < queueSize) {
            track = Track(current.index + 1, ended = false)
            return
        }
        track = current.copy(ended = true)
        if (resuming) {
            // Resume rebinds the clock or schedules the step-bound hold release.
            mediaHold = false
        } else if (phase == GamePhase.ShowingAnswer || phase == GamePhase.ShowingDirectResult) {
            engine.process(answerContinuation())
        } else if (mediaHold) {
            endMediaHold()
        }
    }

    /** Stops the question's media; during the Media Hold this starts the question timer. */
    fun skipMedia() {
        if (closed || !view.canSkipMedia) return
        track = null
        if (phase == GamePhase.ShowingDirectResult) engine.process(answerContinuation())
        else if (mediaHold) endMediaHold()
    }

    /** Media Replay: plays the question's media again from the first one while the question timer runs. */
    fun replayMedia() {
        if (closed || !view.canReplayMedia) return
        generation = generations.incrementAndGet()
        track = Track(0, ended = false)
    }

    /** Stops the timers and pending delays; every later call is ignored. */
    fun close() {
        closed = true
        delayJob?.cancel()
        stopTimers()
        clearMedia()
    }

    private fun enter(previousPhase: GamePhase) {
        logger.debug { "playback: $previousPhase -> $phase" }
        delayJob?.cancel()
        delayJob = null
        when (phase) {
            GamePhase.RevealingQuestion -> {
                feedback = null
                stopTimers()
                clearMedia()
                after(state.settings[ANNOUNCEMENT] * 1000L, QuestionRevealed)
            }
            GamePhase.ShowingQuestion -> {
                answerTimer?.stop()
                if (previousPhase == GamePhase.RevealingQuestion) {
                    startQueue(state.currentQuestion?.contents.orEmpty())
                    mediaHold = queueSize > 0
                    startQuestionTimerIfDue(offsetSeconds = state.settings[QUESTION_OFFSET])
                } else {
                    startQuestionTimerIfDue(offsetSeconds = 0)
                }
            }
            GamePhase.PlayerAnswering -> {
                stopTimers()
                if (state.auction != null) {
                    feedback = null
                    startQueue(state.currentQuestion?.contents.orEmpty())
                    mediaHold = queueSize > 0
                }
                startAnswerTimer()
            }
            GamePhase.ShowingRejectedOption -> {
                stopTimers()
                after(state.settings[WRONG_OPTION] * 1000L, RejectedOptionShown(checkNotNull(state.answerAttempt).id))
            }
            GamePhase.ShowingAnswer -> {
                stopTimers()
                mediaHold = false
                startQueue((state.currentQuestion?.answer as? Answer.Simple)?.contents.orEmpty())
                if (queueSize == 0) {
                    answerDelayRemaining = state.settings[SHOW_ANSWER]
                    resumeAnswerDelay()
                }
            }
            else -> {
                stopTimers()
                clearMedia()
            }
        }
    }

    private fun startQueue(contents: List<Content>) {
        endedWhilePaused = false
        generation = generations.incrementAndGet()
        items = displayContents(contents)
        queueSize = items.count { it.isPlayable() }
        track = if (queueSize > 0) Track(0, ended = false) else null
    }

    private fun clearMedia() {
        endedWhilePaused = false
        items = emptyList()
        queueSize = 0
        track = null
        mediaHold = false
    }

    private fun endMediaHold() {
        mediaHold = false
        when {
            phase == GamePhase.FinalAnswering || phase == GamePhase.GroupAnswering -> syncFinalClock()
            phase == GamePhase.DirectAnswering -> engine.process(DirectQuestionRevealed(checkNotNull(state.directQuestion).step))
            state.auctionMediaHold -> engine.process(QuestionRevealed)
            else -> startQuestionTimerIfDue(offsetSeconds = 0)
        }
    }

    private fun syncAuctionClock() {
        auctionTimer?.stop()
        if (state.isTimerPaused) return
        val turn = checkNotNull(state.auction).turnId
        auctionTimer = GameTimer(
            onTick = { engine.process(AuctionTick(turn)) },
            onExpired = { engine.process(AuctionExpired(turn)) },
            scope = scope,
            name = "auction-timer",
        ).also { it.start(state.timerRemaining) }
    }

    private fun answerContinuation(): GameEvent = if (phase == GamePhase.ShowingDirectResult) {
        DirectContinue(checkNotNull(state.directQuestion).step)
    } else AnswerShown

    private fun resumeAnswerDelay() {
        val continuation = answerContinuation()
        if (track != null || answerDelayRemaining == 0) {
            if (track?.ended != false) after(0, continuation)
            return
        }
        delayJob = scope.launch {
            while (answerDelayRemaining > 0) {
                delay(1_000)
                answerDelayRemaining--
            }
            engine.process(continuation)
        }
    }

    /** Only a new step or the end of Media Hold starts a clock. Edits and ticks leave it running. */
    private fun syncFinalClock() {
        finalClock?.cancel()
        val step = state.finalRound?.step ?: state.groupQuestion?.step ?: return
        val seconds = state.finalRound?.seconds ?: state.groupQuestion!!.seconds
        if (state.isTimerPaused || mediaHold || seconds == 0) return
        finalClock = scope.launch {
            for (remaining in seconds downTo 1) {
                delay(1000)
                if (engine.process(FinalTick(step, remaining)).isLeft()) break
            }
        }
    }

    private fun syncSpecialClock() {
        finalClock?.cancel()
        val secret = state.secretQuestion?.takeIf {
            phase == GamePhase.SecretAssignment || phase == GamePhase.SecretPrice
        }
        val direct = state.directQuestion?.takeIf { phase == GamePhase.RevealingDirectQuestion }
        val step = secret?.step ?: direct?.step ?: return
        val seconds = secret?.seconds ?: direct!!.seconds
        if (state.isTimerPaused || seconds == 0) return
        finalClock = scope.launch {
            for (remaining in seconds downTo 1) {
                delay(1000)
                val event = if (secret != null) SecretTick(step, remaining) else DirectTick(step, remaining)
                if (engine.process(event).isLeft()) break
            }
        }
    }

    private fun startAnswerTimer() {
        val attempt = checkNotNull(state.answerAttempt)
        if (state.isTimerPaused) return
        if (state.auctionMediaHold || state.directQuestion?.mediaHold == true) {
            // Without playable media release the hold on the next dispatch, never inside the listener.
            if (!mediaHold) after(0,
                if (phase == GamePhase.DirectAnswering) DirectQuestionRevealed(checkNotNull(state.directQuestion).step)
                else QuestionRevealed)
            return
        }
        if (attempt.point != null) return
        answerTimer?.stop()
        answerTimer = GameTimer(
            onTick = { engine.process(AnswerTimerTick(attempt.id)) },
            onExpired = { engine.process(AnswerTimerExpired(attempt.id)) },
            scope = scope,
            name = "answer-timer",
        ).also { it.start(state.answerTimerRemaining) }
    }

    private fun startQuestionTimerIfDue(offsetSeconds: Int) {
        if (phase != GamePhase.ShowingQuestion || state.isTimerPaused || mediaHold || state.timerRemaining <= 0) return
        questionTimer.start(state.timerRemaining, offsetSeconds)
    }

    private fun stopTimers() {
        finalClock?.cancel()
        finalClock = null
        auctionTimer?.stop()
        auctionTimer = null
        questionTimer.stop()
        answerTimer?.stop()
    }

    /** The engine rejects [event] if the phase moved on meanwhile; entering a new phase also cancels this. */
    private fun after(delayMs: Long, event: GameEvent) {
        delayJob = scope.launch {
            if (delayMs == 0L) yield() else delay(delayMs)
            engine.process(event)
        }
    }
}
