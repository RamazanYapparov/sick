package app.state

import app.i18n.language
import app.session.AnswerFeedback
import app.session.MediaSlot
import app.session.PlaybackView
import com.sick.model.Auction
import com.sick.model.AuctionStage
import com.sick.model.GameState
import com.sick.model.ImagePoint
import com.sick.model.PlayerStats
import com.sick.model.Question
import com.sick.model.RoundType
import com.sick.model.canBuzz
import com.sick.service.lowestScoreCandidates
import com.sick.state.GamePhase
import java.util.UUID
import com.sick.model.Answer as PackAnswer

/** What each audience sees, decided once per published state; the windows only lay it out. */
data class AudienceViews(val host: HostView, val sharedDisplay: SharedDisplayView)

/** What the Shared Display shows the room: board, question and scores, never the answer before it is shown. */
data class SharedDisplayView(
    /** Round or multi-question final progress, Lobby or Final Standings. */
    val header: String,
    val panel: Panel,
    val players: List<PlayerView>,
    val chooserTurn: ChooserTurn?,
    val feedback: AnswerFeedback?,
)

/** Present only while the Chooser can pick on their phone, even on consecutive turns by the same player. */
data class ChooserTurn(val selectionTurn: Long, val name: String)

data class HostView(
    val packName: String,
    val phase: GamePhase,
    /** The clickable board; set only while the Chooser picks a question. */
    val board: BoardView?,
    /** The answer in words, or null when no question is in play. */
    val answerSummary: List<String>?,
    /** Preview simple answer images until the answer panel takes over. */
    val answerImages: List<QuestionDisplayItem.Image>,
    val controls: HostControls,
    val panelTitle: String,
    val panel: Panel,
    val players: List<PlayerView>,
    /** Mirrors GameEngine: anyone in the Lobby; once started, only between questions and never the last player. */
    val canRemovePlayers: Boolean,
    val feedback: AnswerFeedback?,
)

/** The main area of a window. Both windows render it the same way; the builder decides what each one gets. */
sealed interface Panel {
    /** Display before a pack is loaded. */
    data object NoPack : Panel

    data class Lobby(val packName: String, val joinUrl: String) : Panel

    data class Board(val board: BoardView) : Panel

    data class FinalSetup(val heading: String, val themes: List<String>, val timer: TimerView?) : Panel
    data class FinalReview(
        val player: String,
        val answer: String?,
        val stake: Int?,
        val scoreChange: Int?,
        val image: ShownItem? = null,
        val baseLabel: String = language.stake,
        val outcomeLabel: String? = null,
    ) : Panel

    data class FinalStandings(val rows: List<Standing>) : Panel

    /** Holds the content back during the reveal so both windows start the media together. */
    data class Revealing(val theme: String, val price: Int) : Panel

    data class Auction(
        val theme: String,
        val price: Int,
        val stage: AuctionStage,
        val timer: TimerView,
        val bidder: String?,
        val leader: String?,
        val bid: Int?,
        val allIn: Boolean,
        /** Newest first. The host gets every action; the room sees only the latest three. */
        val history: List<BidEntry>,
    ) : Panel

    data class Question(
        val theme: String,
        val price: Int?,
        val items: List<ShownItem>,
        val options: List<PackAnswer.Select.Option>?,
        /** Marks the correct option; only the host sees it before the answer is shown. */
        val revealCorrectOption: Boolean,
        /** The wrong choice is highlighted until the next Buzz Window. */
        val rejectedOptionId: Int?,
        val timer: TimerView?,
        /** Only the Shared Display makes sound: the host shows video muted and audio as progress. */
        val ownsSound: Boolean,
        /** Grow the text to fill the panel instead of using the fixed body size. */
        val fitsText: Boolean,
        /** For an auction [price] is the winning bid, not the board price. */
        val winner: String?,
        val priceLabel: String? = null,
    ) : Panel

    data class Answer(
        val answer: PackAnswer,
        /** Simple: the answer's own content. Point: the question image with the spot, or none if it has no image. */
        val items: List<ShownItem>,
        /** The pack's wrong answers; only the host sees them, so the room never takes them for accepted ones. */
        val wrongAnswers: List<String>,
        val ownsSound: Boolean,
        val result: AuctionResult?,
    ) : Panel

    /** Host with no question in play. */
    data object Empty : Panel
}

data class BidEntry(val player: String, val amount: Int?, val allIn: Boolean)
data class AuctionResult(
    val winner: String, val bid: Int, val delta: Int, val paused: Boolean,
    val baseLabel: String = language.winningBid,
)

/** A question or answer item as a window shows it. */
data class ShownItem(
    val item: QuestionDisplayItem,
    /** Set when this item is the media playing right now; other playable items are not shown. */
    val media: MediaSlot? = null,
    /** Point Answer to mark on this image. */
    val point: PackAnswer.Point? = null,
    val submittedPoint: ImagePoint? = null,
    val picture: PointPicture? = null,
)

/** The running timer: the question timer in ShowingQuestion, the answer timer in PlayerAnswering. */
data class TimerView(val seconds: Int, val paused: Boolean, val mediaHold: Boolean = false)

/** A player's part in the current question; independent of being the Chooser. */
enum class QuestionRole { Answering, Failed, Skipped, Ready }

data class PlayerView(
    val id: UUID,
    val name: String,
    val score: Int,
    val role: QuestionRole?,
    val isChooser: Boolean,
    /** Reaction Time of this player's Buzz in the current Buzz Window, Late Buzz included. */
    val reactionMillis: Long?,
)

data class Standing(val rank: Int, val name: String, val score: Int, val stats: PlayerStats) {
    val isWinner get() = rank == 1
}

data class BoardView(
    /** Themes to show: those with an unplayed question, or all of them when [showCompleted]. */
    val themes: List<BoardThemeState>,
    val hasCompletedThemes: Boolean,
    val showCompleted: Boolean,
)

data class BoardThemeState(
    val name: String,
    val questions: List<BoardQuestionState>,
)

data class BoardQuestionState(
    val id: UUID,
    val price: Int,
    val played: Boolean,
)

/** The host's controls for the current phase, with availability already decided. */
sealed interface HostControls {
    data class Lobby(val canStart: Boolean) : HostControls

    /** Players the host may name Chooser: those with the lowest score. */
    data class ChoosingPlayer(val candidates: List<PlayerChoice>) : HostControls

    data class ChoosingQuestion(val chooserName: String?) : HostControls

    data object Revealing : HostControls

    data class Auction(
        val timer: TimerView,
        val turnId: UUID,
        val bidder: ProxyBid?,
        val tied: List<PlayerChoice>,
    ) : HostControls

    data class Question(
        val timer: TimerView,
        val canSkipMedia: Boolean,
        val canReplayMedia: Boolean,
        /** Players the engine would accept as a Host Pick. */
        val picks: List<PlayerChoice>,
        val canPick: Boolean,
    ) : HostControls

    data class Answering(
        val playerName: String,
        val timer: TimerView?,
        val canJudge: Boolean,
        val auction: AuctionPlayback?,
    ) : HostControls

    data object ShowingRejectedOption : HostControls

    data class ShowingAnswer(val auctionPaused: Boolean?) : HostControls

    data class Final(
        val prompt: String,
        val actions: List<FinalAction>,
        val judgment: FinalJudgment?,
        val skipMedia: MediaSlot?,
        val replayStep: UUID?,
        val secretPrice: SecretPriceProxy? = null,
    ) : HostControls

    data class RoundEnd(val lastRound: Boolean) : HostControls

    data object GameOver : HostControls
}

data class PlayerChoice(val id: UUID, val name: String, val highlighted: Boolean = false)

data class AuctionPlayback(val paused: Boolean, val canSkipMedia: Boolean, val canReplayMedia: Boolean)

data class ProxyBid(val player: PlayerChoice, private val auction: Auction) {
    val minimum get() = auction.minimum
    val maximum get() = auction.maximum
    val step get() = auction.step
    val canPass get() = auction.canPass
    val allInOnly get() = minimum == maximum

    fun accepts(amount: Int) = auction.accepts(amount)

    /** Reach the nearest ordinary step from an off-step number, including a typed All in. */
    fun lower(amount: Int): Int? = if (amount <= minimum) null else
        ((amount - 1) / step * step).takeIf { it in minimum..maximum }

    fun higher(amount: Int): Int? = if (amount >= maximum) null else
        ((amount / step + 1L) * step).takeIf { it in minimum.toLong()..maximum.toLong() }?.toInt()
}

/**
 * Decides what the host and the Shared Display show for [state] in [phase].
 * The question's and answer's content comes in [playback]; a Point Answer
 * carries its image. Nothing here touches the disk, so it is cheap to call on
 * every published state.
 */
fun audienceViews(
    state: GameState,
    phase: GamePhase,
    playback: PlaybackView,
    joinUrl: String,
    showCompleted: Boolean,
    pointPicture: PointPicture? = null,
): AudienceViews {
    val hasPack = state.pack.rounds.isNotEmpty()
    val packName = if (hasPack) state.pack.name else language.text("не загружен", "not loaded")
    val board by lazy(LazyThreadSafetyMode.NONE) { boardView(state, showCompleted) }
    val question = state.currentQuestion
    // The host can linger on RoundEnd before confirming the end of the game.
    val showResults = phase == GamePhase.GameOver || (phase == GamePhase.RoundEnd && state.onLastRound)
    val standings = if (showResults) finalStandings(state) else null
    val players = playerViews(state, showResults)
    val finalProgress = state.finalRound?.takeIf { state.settings.playAllThemes }?.let {
        "${language.text("Финал · Вопрос", "Final · Question")} ${it.questionNumber} ${language.text("из", "of")} ${it.totalQuestions}"
    }

    fun panelFor(host: Boolean): Panel? = state.specialPanel(host, pointPicture) ?: state.finalPanel(host, pointPicture) ?: question?.let {
        questionPanel(state, phase, it, playback, host, pointPicture)
    }

    val hostPanel = standings ?: panelFor(host = true) ?: Panel.Empty
    val sharedDisplayPanel = if (hostPanel is Panel.Auction) {
        hostPanel.copy(history = hostPanel.history.take(3))
    } else standings ?: panelFor(host = false) ?: when {
        !hasPack -> Panel.NoPack
        phase == GamePhase.Lobby -> Panel.Lobby(packName, joinUrl)
        phase == GamePhase.RoundEnd && state.currentRound?.type == RoundType.Final ->
            Panel.FinalSetup(language.text("Раунд завершён", "Round complete"), emptyList(), null)
        else -> Panel.Board(board)
    }

    val hostAnswer = question?.answer?.takeUnless { phase.hidesQuestionContent }
    val suggestion = when (hostPanel) {
        is Panel.Question -> hostPanel.items.firstNotNullOfOrNull { it.suggestion() }
        is Panel.FinalReview -> hostPanel.image?.suggestion()
        else -> null
    }
    return AudienceViews(
        host = HostView(
            packName = packName,
            phase = phase,
            board = if (phase == GamePhase.ChoosingQuestion) board else null,
            answerSummary = hostAnswer?.hostSummary()?.plus(listOfNotNull(suggestion)),
            answerImages = if (hostPanel is Panel.Answer) emptyList() else {
                (hostAnswer as? PackAnswer.Simple)?.contents.orEmpty()
                    .mapNotNull { it.toDisplayItem() as? QuestionDisplayItem.Image }
            },
            controls = hostControls(state, phase, playback, hasPack),
            panelTitle = finalProgress ?: when (hostPanel) {
                is Panel.FinalStandings -> language.standings
                is Panel.Auction -> language.text("Аукцион", "Auction")
                is Panel.Answer -> language.text("Ответ", "Answer")
                is Panel.FinalSetup, is Panel.FinalReview -> if (state.finalRound != null) language.text("Финал", "Final Round")
                    else language.text("Особый вопрос", "Special Question")
                else -> language.text("Текущий вопрос", "Current Question")
            },
            panel = hostPanel,
            players = players,
            canRemovePlayers = phase == GamePhase.Lobby || (phase in BETWEEN_QUESTIONS && state.players.size > 1),
            feedback = playback.feedback,
        ),
        sharedDisplay = SharedDisplayView(
            header = finalProgress ?: when {
                showResults -> language.standings
                state.currentRound != null -> "${language.text("Раунд", "Round")} ${state.currentRoundIndex + 1} / ${state.pack.rounds.size}"
                else -> language.lobby
            },
            panel = sharedDisplayPanel,
            feedback = playback.feedback,
            players = if (showResults) emptyList() else players,
            chooserTurn = if (phase == GamePhase.ChoosingQuestion) {
                players.firstOrNull { it.isChooser }?.let { ChooserTurn(state.selectionTurn, it.name) }
            } else null,
        ),
    )
}

private val GameState.onLastRound get() = currentRoundIndex == pack.rounds.lastIndex

private fun finalStandings(state: GameState): Panel.FinalStandings {
    val sorted = state.players.sortedByDescending { it.score }
    var rank = 0
    return Panel.FinalStandings(sorted.mapIndexed { index, player ->
        if (index == 0 || player.score != sorted[index - 1].score) rank = index + 1
        Standing(rank, player.name, player.score, player.stats)
    })
}

private val BETWEEN_QUESTIONS = setOf(
    GamePhase.ChoosingPlayer,
    GamePhase.ChoosingQuestion,
    GamePhase.RoundEnd,
    GamePhase.GameOver,
)

private fun questionPanel(
    state: GameState,
    phase: GamePhase,
    question: Question<*>,
    playback: PlaybackView,
    host: Boolean,
    picture: PointPicture?,
): Panel {
    val theme = state.currentRound?.themes
        ?.firstOrNull { theme -> theme.questions.any { it.id == question.id } }
        ?.name ?: language.text("Вопрос", "Question")
    val items = playback.items
    return when (phase) {
        GamePhase.RevealingQuestion -> Panel.Revealing(theme, question.price)
        GamePhase.Auction -> with(checkNotNull(state.auction)) {
            Panel.Auction(
                theme, question.price, stage, questionTimer(state),
                bidderId?.let { state.findPlayer(it)!!.name },
                leaderId?.let { state.findPlayer(it)!!.name },
                bid, allIn,
                history.asReversed().map { BidEntry(state.findPlayer(it.playerId)!!.name, it.amount, it.allIn) },
            )
        }
        GamePhase.ShowingAnswer, GamePhase.ShowingFinalAnswer,
        GamePhase.ShowingDirectResult, GamePhase.ShowingGroupAnswer -> Panel.Answer(
            answer = question.answer,
            items = when (val answer = question.answer) {
                is PackAnswer.Simple -> items.shown(playback.media)
                is PackAnswer.Select -> emptyList()
                is PackAnswer.Point -> listOf(ShownItem(
                    answer.image.toDisplayItem(), point = answer, picture = picture,
                    submittedPoint = state.answerAttempt?.point,
                ))
            },
            wrongAnswers = (question.answer as? PackAnswer.Simple)?.wrong?.takeIf { host }.orEmpty(),
            ownsSound = !host,
            result = state.auction?.let {
                AuctionResult(state.findPlayer(it.leaderId!!)!!.name, it.bid!!, it.delta!!, state.isTimerPaused)
            } ?: state.directQuestion?.let {
                AuctionResult(state.findPlayer(it.playerId)!!.name, it.correctAward, it.delta!!,
                    state.isTimerPaused, language.potentialAward)
            },
        )
        else -> {
            // The host sees the answer while the question plays; the room only once it is shown.
            val point = (question.answer as? PackAnswer.Point)?.takeIf { host }
            Panel.Question(
                theme = state.secretQuestion?.theme ?: theme,
                price = state.directQuestion?.correctAward ?: question.price.takeUnless { phase == GamePhase.FinalAnswering },
                winner = state.directQuestion?.playerId?.let { state.findPlayer(it)!!.name },
                priceLabel = state.directQuestion?.takeUnless { state.auction != null }?.let { language.potentialAward },
                items = items.shown(playback.media, point, if (host) {
                    state.answerAttempt?.point ?: state.groupQuestion?.takeIf {
                        it.kind == com.sick.model.GroupKind.FirstCorrect && phase == GamePhase.GroupAnswering
                    }?.let { group -> group.pending?.let { group.answers[it]?.point } }
                } else null, picture),
                options = (question.answer as? PackAnswer.Select)?.options?.map {
                    if (host) it else it.copy(correct = false)
                },
                revealCorrectOption = host,
                rejectedOptionId = state.answerAttempt?.optionId?.takeIf { phase == GamePhase.ShowingRejectedOption },
                timer = timerView(state, phase, playback),
                ownsSound = !host,
                fitsText = !host,
            )
        }
    }
}

/** Attaches [media] to the playable item it plays, counted in play order, and [point] to the first image. */
internal fun List<QuestionDisplayItem>.shown(
    media: MediaSlot?,
    point: PackAnswer.Point? = null,
    submittedPoint: ImagePoint? = null,
    picture: PointPicture? = null,
): List<ShownItem> {
    val pointAt = if (point != null || picture != null) indexOfFirst { it is QuestionDisplayItem.Image } else -1
    var mediaIndex = 0
    return mapIndexed { index, item ->
        val slot = if (item.isPlayable()) {
            val playOrder = mediaIndex++
            media?.takeIf { it.index == playOrder }
        } else {
            null
        }
        if (index == pointAt) ShownItem(item, slot, point, submittedPoint, picture) else ShownItem(item, slot)
    }
}

private fun timerView(state: GameState, phase: GamePhase, playback: PlaybackView): TimerView? = when (phase) {
    GamePhase.FinalAnswering -> TimerView(checkNotNull(state.finalRound).seconds, state.isTimerPaused)
    GamePhase.GroupAnswering -> TimerView(checkNotNull(state.groupQuestion).seconds, state.isTimerPaused,
        mediaHold = playback.mediaHold)
    GamePhase.ShowingQuestion -> questionTimer(state)
    GamePhase.PlayerAnswering, GamePhase.DirectAnswering -> answerTimer(state)
    else -> null
}

private fun questionTimer(state: GameState) = TimerView(state.timerRemaining, state.isTimerPaused)

private fun answerTimer(state: GameState) =
    if (state.answerAttempt?.point == null) {
        TimerView(state.answerTimerRemaining, state.isTimerPaused,
            state.directQuestion?.mediaHold ?: state.auctionMediaHold)
    } else null

private fun playerViews(state: GameState, showResults: Boolean): List<PlayerView> {
    val groupReady = state.groupReady()
    val reactions = state.buzzes.associate { it.playerId to it.reactionMillis }
    return state.players.map { player ->
        PlayerView(
            id = player.id,
            name = player.name,
            score = player.score,
            role = when {
                player.id in groupReady || state.finalRound?.isReady(player.id) == true -> QuestionRole.Ready
                player.id == state.answeringPlayerId -> if (state.auction?.stage == AuctionStage.RESULT) null else QuestionRole.Answering
                player.id in state.failedBuzzPlayerIds -> QuestionRole.Failed
                player.id in state.skipVotePlayerIds -> QuestionRole.Skipped
                else -> null
            },
            isChooser = !showResults && player.id == state.activePlayerId,
            reactionMillis = if (showResults) null else reactions[player.id],
        )
    }
}

private fun boardView(state: GameState, showCompleted: Boolean): BoardView {
    val themes = state.currentRound?.themes.orEmpty().map { theme ->
        BoardThemeState(
            name = theme.name,
            questions = theme.questions.map { question ->
                BoardQuestionState(question.id, question.price, played = question.id in state.playedQuestionIds)
            },
        )
    }
    val (completed, open) = themes.partition { theme -> theme.questions.all { it.played } }
    return BoardView(
        themes = if (showCompleted) themes else open,
        hasCompletedThemes = completed.isNotEmpty(),
        showCompleted = showCompleted,
    )
}

private fun hostControls(state: GameState, phase: GamePhase, playback: PlaybackView, hasPack: Boolean): HostControls {
    fun nameOf(id: UUID?) = id?.let(state::findPlayer)?.name
    fun choice(id: UUID) = PlayerChoice(id, checkNotNull(nameOf(id)))
    return when (phase) {
        is GamePhase.Final -> state.finalControls(playback)
        is GamePhase.Group, GamePhase.SecretAssignment, GamePhase.SecretPrice, GamePhase.ShowingSecretAward,
        GamePhase.RevealingDirectQuestion, GamePhase.DirectAnswering, GamePhase.ShowingDirectResult ->
            state.specialControls(playback)
        GamePhase.Lobby -> HostControls.Lobby(canStart = hasPack && state.players.isNotEmpty())
        GamePhase.ChoosingPlayer -> HostControls.ChoosingPlayer(
            state.lowestScoreCandidates().map { PlayerChoice(it.id, it.name, highlighted = it.id == state.activePlayerId) },
        )
        GamePhase.ChoosingQuestion -> HostControls.ChoosingQuestion(nameOf(state.activePlayerId))
        GamePhase.RevealingQuestion -> HostControls.Revealing
        GamePhase.Auction -> with(checkNotNull(state.auction)) {
            HostControls.Auction(
                timer = questionTimer(state),
                turnId = turnId,
                bidder = bidderId?.let { ProxyBid(choice(it), this) },
                tied = tiedIds.map(::choice),
            )
        }
        GamePhase.ShowingQuestion -> HostControls.Question(
            timer = questionTimer(state),
            canSkipMedia = playback.canSkipMedia,
            canReplayMedia = playback.canReplayMedia,
            picks = state.players.filter { state.canBuzz(it.id) }.map { PlayerChoice(it.id, it.name) },
            canPick = !state.isTimerPaused,
        )
        GamePhase.PlayerAnswering -> HostControls.Answering(
            playerName = nameOf(state.answeringPlayerId) ?: language.text("Неизвестный игрок", "Unknown"),
            timer = answerTimer(state),
            canJudge = state.currentQuestion?.answer !is PackAnswer.Select,
            auction = state.auction?.let {
                AuctionPlayback(state.isTimerPaused, playback.canSkipMedia, playback.canReplayMedia)
            },
        )
        GamePhase.ShowingRejectedOption -> HostControls.ShowingRejectedOption
        GamePhase.ShowingAnswer -> HostControls.ShowingAnswer(state.auction?.let { state.isTimerPaused })
        GamePhase.RoundEnd -> HostControls.RoundEnd(lastRound = state.onLastRound)
        GamePhase.GameOver -> HostControls.GameOver
    }
}
