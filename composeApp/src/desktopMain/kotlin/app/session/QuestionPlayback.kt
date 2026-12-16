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
import com.sick.event.FinalTick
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
import com.sick.state.GamePhase
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
        const val TIMER_OFFSET_SECONDS = 3
        const val REVEAL_DELAY_MS = 3_000L
        const val ANSWER_DELAY_MS = 4_000L
        const val REJECTED_OPTION_MS = 2_000L
    }

    private data class Track(val index: Int, val ended: Boolean)

    private val questionTimer = GameTimer(
        onTick = { engine.process(TimerTick) },
        onExpired = { engine.process(TimerExpired) },
        scope = scope,
        name = "question-timer",
    )
    private var answerTimer: GameTimer? = null
    private var finalClock: Job? = null
    private var delayJob: Job? = null

    private var phase: GamePhase = engine.phase
    private var state: GameState = engine.state
    private var items: List<QuestionDisplayItem> = emptyList()
    private var queueSize = 0
    private var track: Track? = null
    private var generation = 0
    private var mediaHold = false
    private var feedback: AnswerFeedback? = null
    private var closed = false

    val view: PlaybackView
        get() {
            val isQuestion = phase == GamePhase.ShowingQuestion || phase == GamePhase.FinalAnswering
            val current = track
            val paused = phase == GamePhase.PlayerAnswering || phase == GamePhase.ShowingRejectedOption || state.isTimerPaused
            return PlaybackView(
                items = items,
                media = current?.let { MediaSlot(it.index, generation, paused = paused && !it.ended) },
                canSkipMedia = (isQuestion || phase == GamePhase.ShowingFinalAnswer) && current?.ended == false,
                canReplayMedia = isQuestion && !state.isTimerPaused && !mediaHold && queueSize > 0,
                feedback = feedback,
            )
        }

    fun onTransition(transition: EngineTransition) {
        if (closed) return
        phase = transition.phase
        state = transition.state
        feedback = when (transition.event) {
            is SubmitOption -> transition.feedback(
                if (checkNotNull(state.submittedOption).correct) Verdict.Correct else Verdict.Wrong
            )
            is HostAccepted -> transition.feedback(Verdict.Correct)
            HostRejected -> transition.feedback(Verdict.Wrong)
            is AnswerTimerExpired -> transition.feedback(Verdict.TimedOut)
            HostSkippedAnswer, is RejectedOptionShown -> null
            // A skip or question timeout can reveal the answer without judging anyone.
            else -> if (phase == GamePhase.ShowingAnswer && transition.previousPhase != phase) null else feedback
        }
        if (phase is GamePhase.Final) {
            feedback = null
            if (phase != transition.previousPhase) {
                stopTimers()
                delayJob?.cancel()
                clearMedia()
                when (phase) {
                    GamePhase.FinalAnswering -> {
                        startQueue(state.currentQuestion?.contents.orEmpty())
                        mediaHold = queueSize > 0
                    }
                    GamePhase.ShowingFinalAnswer ->
                        startQueue((state.currentQuestion?.answer as? Answer.Simple)?.contents.orEmpty())
                    else -> Unit
                }
            }
            if (state.finalRound?.step != transition.previousState.finalRound?.step) syncFinalClock()
            return
        }
        if (transition.phase != transition.previousPhase) {
            enter(transition.previousPhase)
            return
        }
        when (transition.event) {
            is SubmitPoint -> answerTimer?.stop()
            PauseTimer -> {
                questionTimer.stop()
                answerTimer?.stop()
            }
            ResumeTimer -> if (phase == GamePhase.PlayerAnswering) startAnswerTimer()
                else startQuestionTimerIfDue(offsetSeconds = 0)
            else -> Unit
        }
    }

    private fun EngineTransition.feedback(verdict: Verdict): AnswerFeedback {
        // Judging clears the Answering Player, including when a wrong answer ends the question.
        val player = checkNotNull(previousState.answeringPlayerId?.let(previousState::findPlayer))
        val choice = state.answerAttempt?.optionId?.let { state.optionText(it) }
        return AnswerFeedback(state.revision, player.name, verdict, choice)
    }

    /** A player at ([generation], [index]) finished, failed, or could not start. Stale and duplicate reports are ignored. */
    fun onMediaEnded(generation: Int, index: Int) {
        val current = track ?: return
        if (closed || generation != this.generation || index != current.index || current.ended) return
        if (index + 1 < queueSize) {
            track = Track(index + 1, ended = false)
            return
        }
        track = current.copy(ended = true)
        if (phase == GamePhase.ShowingAnswer) {
            engine.process(AnswerShown)
        } else if (mediaHold) {
            endMediaHold()
        }
    }

    /** Stops the question's media; during the Media Hold this starts the question timer. */
    fun skipMedia() {
        if (closed || !view.canSkipMedia) return
        track = null
        if (mediaHold) endMediaHold()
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
                after(REVEAL_DELAY_MS, QuestionRevealed)
            }
            GamePhase.ShowingQuestion -> {
                answerTimer?.stop()
                if (previousPhase == GamePhase.RevealingQuestion) {
                    startQueue(state.currentQuestion?.contents.orEmpty())
                    mediaHold = queueSize > 0
                    startQuestionTimerIfDue(offsetSeconds = TIMER_OFFSET_SECONDS)
                } else {
                    startQuestionTimerIfDue(offsetSeconds = 0)
                }
            }
            GamePhase.PlayerAnswering -> {
                questionTimer.stop()
                startAnswerTimer()
            }
            GamePhase.ShowingRejectedOption -> {
                stopTimers()
                after(REJECTED_OPTION_MS, RejectedOptionShown(checkNotNull(state.answerAttempt).id))
            }
            GamePhase.ShowingAnswer -> {
                stopTimers()
                mediaHold = false
                startQueue((state.currentQuestion?.answer as? Answer.Simple)?.contents.orEmpty())
                if (queueSize == 0) after(ANSWER_DELAY_MS, AnswerShown)
            }
            else -> {
                stopTimers()
                clearMedia()
            }
        }
    }

    private fun startQueue(contents: List<Content>) {
        generation = generations.incrementAndGet()
        items = displayContents(contents)
        queueSize = items.count { it.isPlayable() }
        track = if (queueSize > 0) Track(0, ended = false) else null
    }

    private fun clearMedia() {
        items = emptyList()
        queueSize = 0
        track = null
        mediaHold = false
    }

    private fun endMediaHold() {
        mediaHold = false
        if (phase == GamePhase.FinalAnswering) syncFinalClock()
        else startQuestionTimerIfDue(offsetSeconds = 0)
    }

    /** Only a new step or the end of Media Hold starts a clock. Edits and ticks leave it running. */
    private fun syncFinalClock() {
        finalClock?.cancel()
        val final = state.finalRound ?: return
        if (state.isTimerPaused || mediaHold || final.seconds == 0) return
        finalClock = scope.launch {
            for (remaining in final.seconds downTo 1) {
                delay(1000)
                if (engine.process(FinalTick(final.step, remaining)).isLeft()) break
            }
        }
    }

    private fun startAnswerTimer() {
        val attempt = checkNotNull(state.answerAttempt)
        if (state.isTimerPaused || attempt.point != null) return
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
        questionTimer.stop()
        answerTimer?.stop()
    }

    /** The engine rejects [event] if the phase moved on meanwhile; entering a new phase also cancels this. */
    private fun after(delayMs: Long, event: GameEvent) {
        delayJob = scope.launch {
            delay(delayMs)
            engine.process(event)
        }
    }
}
