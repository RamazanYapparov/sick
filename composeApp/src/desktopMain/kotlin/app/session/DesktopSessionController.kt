package app.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.i18n.Language
import app.i18n.UiMessage
import app.i18n.language
import app.i18n.uiMessage
import app.session.PackScanner
import app.session.ScannedPackInfo
import app.state.AudioPlaybackState
import app.state.DesktopUiState
import app.state.HostSession
import app.state.audienceViews
import app.state.hidesQuestionContent
import app.ui.media.PointImages
import app.ui.media.SharedDisplayMedia
import app.ui.window.sharedDisplayFrames
import com.sick.engine.EngineSnapshot
import com.sick.engine.EngineTransition
import com.sick.engine.GameEngine
import com.sick.event.AdjustPlayerScore
import com.sick.event.AnswerShown
import com.sick.event.AuctionBid
import com.sick.event.AuctionPass
import com.sick.event.ChooseBidder
import com.sick.event.ConfigureGame
import com.sick.event.GameEvent
import com.sick.event.HostAccepted
import com.sick.event.HostRejected
import com.sick.event.HostSkippedAnswer
import com.sick.event.NextRound
import com.sick.event.PauseTimer
import com.sick.event.PlayerBuzzed
import com.sick.event.PlayerLeft
import com.sick.event.QuestionSelected
import com.sick.event.ResumeTimer
import com.sick.event.SelectActivePlayer
import com.sick.event.SkipQuestion
import com.sick.event.SkipRound
import com.sick.event.StartGame
import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.GameSettings
import com.sick.model.Package
import com.sick.server.GameServer
import com.sick.service.ScoreMultiplier
import com.sick.service.lowestScoreCandidates
import com.sick.siq.OpenedPack
import com.sick.siq.SiqPack
import com.sick.state.GamePhase
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.UUID

private val logger = KotlinLogging.logger {}

class DesktopSessionController(
    private val scope: CoroutineScope,
    private val port: Int = 8080,
    private val packHistory: PackHistory = PackHistory(),
    startupArgs: Array<String> = emptyArray(),
) {
    /** The loaded pack; its extracted media live until it is closed. */
    private var openedPack: OpenedPack? = null
    private var loadedPackPath: String? = null
    /** The loaded Pack's [ScannedPackInfo.key]; null for the empty game. */
    private var loadedPackKey: String? = null
    private var scannedPacks: List<ScannedPackInfo> = emptyList()
    private var isScanningPacks: Boolean = false

    /** Where there is no Recycle Bin, deleting a pack is permanent. */
    val canMoveToTrash: Boolean =
        Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)

    /** The local Shared Display plays the media. The host and web viewers only mirror it. */
    val audioPlayback = AudioPlaybackState()
    internal val displayMedia = SharedDisplayMedia()

    private var engine = GameEngine(emptyPack())
    private var pointImages = createPointImages(engine)
    private var server = createServer(engine, pointImages)
    private var displayed = engine.snapshot()
    private var playback: QuestionPlayback = QuestionPlayback(engine, scope)
    private var engineListener: (EngineTransition) -> Unit = bindEngine(engine, playback)

    private var showCompleted = false

    private var stateChangeCount = 0L

    private var joinUrl: String = lanUrl()

    var uiState by mutableStateOf(withGameViews(previous = null))
        private set

    init {
        if (startupArgs.isNotEmpty()) {
            val argument = startupArgs.singleOrNull()
            if (argument.isNullOrBlank()) {
                setError(UiMessage(
                    "Укажите путь к одному пакету. Если в пути есть пробелы, заключите его в кавычки.",
                    "Expected one Pack path. Put paths containing spaces in quotes.",
                ))
            } else {
                try {
                    loadPack(Path.of(argument).toAbsolutePath())
                } catch (error: InvalidPathException) {
                    setError(UiMessage("Некорректный путь к пакету: ${error.input}", "Invalid Pack path: ${error.input}"))
                }
            }
        }
        // A successful load already started the replacement session's server.
        if (openedPack == null) server.start()
    }

    fun dispose() {
        playback.close()
        engine.removeListener(engineListener)
        server.stop()
        pointImages.close()
        openedPack?.close()
    }

    fun loadPackFromDialog() {
        val path = pickSiqFile() ?: return
        loadPack(path)
    }

    internal fun changeLanguage(selection: Language) {
        if (language == selection) return
        language = selection
        // The audience snapshots also contain prompts and summaries built outside Compose.
        publishState()
    }

    fun showGameSettings() {
        updateSession { copy(showGameSettings = true) }
    }

    fun hideGameSettings() {
        updateSession { copy(showGameSettings = false) }
    }

    fun applyGameSettings(settings: GameSettings) {
        dispatch(ConfigureGame(settings))
        hideGameSettings()
    }

    fun showPackBrowser() {
        updateSession { copy(showPackBrowser = true) }
        if (scannedPacks.isEmpty() && !isScanningPacks) {
            refreshLocalPacks()
        }
    }

    fun hidePackBrowser() {
        updateSession { copy(showPackBrowser = false) }
    }

    fun refreshLocalPacks() {
        if (isScanningPacks) return
        isScanningPacks = true
        updateSession { copy(isScanningPacks = true) }
        scope.launch {
            val packs = withContext(Dispatchers.IO) {
                PackScanner.scan()
            }
            scannedPacks = packs
            isScanningPacks = false
            updateSession { copy(scannedPacks = packs, isScanningPacks = false) }
        }
    }

    fun chooseLocalPack(path: Path) {
        hidePackBrowser()
        loadPack(path)
    }

    /** Moves the pack file to the Recycle Bin, or deletes it where there is none. Its history is kept. */
    fun deletePack(path: Path) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (canMoveToTrash) {
                        check(Desktop.getDesktop().moveToTrash(path.toFile())) { "Could not move $path to the Recycle Bin" }
                    } else {
                        Files.delete(path)
                    }
                }
            }
            result
                .onSuccess {
                    val remaining = scannedPacks.filterNot { it.path == path }
                    scannedPacks = remaining
                    updateSession { copy(scannedPacks = remaining) }
                    setInfo(UiMessage("Удалён файл: ${path.fileName}", "Deleted ${path.fileName}"))
                }
                .onFailure { error ->
                    logger.error(error) { "Failed to delete $path" }
                    setError(if (canMoveToTrash) UiMessage("Не удалось переместить в корзину: $path", "Could not move $path to the Recycle Bin")
                        else UiMessage("Не удалось удалить файл: $path", "Failed to delete $path"))
                }
        }
    }

    fun resetGame() {
        val pack = openedPack?.pack
        replaceSession(pack ?: emptyPack())
        setInfo(
            if (pack != null) UiMessage("Игра начата заново с тем же пакетом.", "Game reset with current pack.")
            else UiMessage("Игра создана. Загрузите пакет, чтобы начать.", "Empty game created. Load a pack to start playing.")
        )
    }

    fun finalAction(event: GameEvent) = dispatch(event)
    fun startGame() = dispatch(StartGame)
    fun selectActivePlayer(playerId: UUID) = dispatch(SelectActivePlayer(playerId))
    fun selectQuestion(questionId: UUID) {
        dispatch(QuestionSelected(questionId))
    }
    fun chooseBidder(playerId: UUID, turnId: UUID) = dispatch(ChooseBidder(playerId, turnId))
    fun bid(playerId: UUID, turnId: UUID, amount: Int) = dispatch(AuctionBid(playerId, turnId, amount))
    fun pass(playerId: UUID, turnId: UUID) = dispatch(AuctionPass(playerId, turnId))
    fun chooseAnsweringPlayer(playerId: UUID) = dispatch(PlayerBuzzed(playerId))
    fun markAnswerCorrect(multiplier: ScoreMultiplier) = dispatch(HostAccepted(multiplier))
    fun markAnswerWrong() = dispatch(HostRejected)
    fun skipAnswer() = dispatch(HostSkippedAnswer)
    fun skipQuestion() = dispatch(SkipQuestion)
    fun skipRound() = dispatch(SkipRound)
    fun showAnswer() = dispatch(AnswerShown)
    fun nextRound() = dispatch(NextRound)
    fun adjustScore(playerId: UUID, delta: Int) = dispatch(AdjustPlayerScore(playerId, delta))
    fun removePlayer(playerId: UUID) = dispatch(PlayerLeft(playerId))

    fun pauseTimer() = dispatch(PauseTimer)
    fun resumeTimer() = dispatch(ResumeTimer)

    fun toggleShowCompleted() {
        showCompleted = !showCompleted
        publishState()
    }

    /** Single host entry point. */
    private fun dispatch(event: GameEvent) {
        logger.debug { "dispatch: ${event::class.simpleName}, previousPhase=${engine.previousPhase}, thread=${Thread.currentThread().name}" }
        engine.process(event).fold(
            ifLeft = { error ->
                logger.warn { "dispatch: ${event::class.simpleName} rejected: ${error.message}" }
                setError(error.uiMessage())
            },
            ifRight = {
                logger.debug { "dispatch: ${event::class.simpleName} OK -> ${engine.phase.name}" }
                // The engine listener publishes once playback has seen the transition.
                clearMessages()
                autoSelectIfSingleCandidate()
            },
        )
    }

    private fun autoSelectIfSingleCandidate() {
        if (engine.phase == GamePhase.ChoosingPlayer) {
            val candidates = engine.state.lowestScoreCandidates()
            if (candidates.size == 1) {
                selectActivePlayer(candidates.single().id)
            }
        }
    }

    /** A media player finished, failed, or could not start; vlcj reports this on its own event thread. */
    fun mediaEnded(generation: Int, index: Int) = onEdt {
        playback.onMediaEnded(generation, index)
        publishState()
    }

    fun skipFinalMedia(slot: MediaSlot) {
        if (currentPlaybackStep() != null && playback.view.media == slot) skipMedia()
    }

    fun replayFinalMedia(step: UUID) {
        if (currentPlaybackStep() == step) replayMedia()
    }

    private fun currentPlaybackStep(): UUID? = displayed.state.let {
        it.finalRound?.step ?: it.groupQuestion?.step ?: it.directQuestion?.step ?: it.secretQuestion?.step
    }

    fun skipMedia() {
        playback.skipMedia()
        publishState()
    }

    fun replayMedia() {
        playback.replayMedia()
        publishState()
    }

    private fun loadPack(path: Path) {
        runCatching { SiqPack.open(path) }
            .onSuccess { opened ->
                val previous = openedPack
                openedPack = opened
                loadedPackPath = path.toString()
                loadedPackKey = PackScanner.scanFile(path)?.key
                replaceSession(opened.pack)
                // A media player may still hold one of its files; what is left is deleted at exit.
                previous?.close()
                setInfo(UiMessage("Загружен пакет: ${opened.pack.name}", "Loaded pack: ${opened.pack.name}"))
                logger.info { "Loaded pack: ${opened.pack.name} from $path" }
                logPackContents(opened.pack)
            }
            .onFailure { error ->
                setError(when (error) {
                    is java.nio.file.NoSuchFileException -> UiMessage("Файл не найден: $path", "File not found: $path")
                    is java.nio.file.AccessDeniedException -> UiMessage("Нет доступа к файлу: $path", "Access denied: $path")
                    else -> UiMessage("Не удалось загрузить пакет: $path", "Failed to load pack: $path")
                })
                logger.error(error) { "Failed to load pack from $path" }
            }
    }

    private fun logPackContents(pack: Package) {
        logger.info { "=== Pack: ${pack.name} ===" }
        logger.info { "Author: ${pack.author} | Logo: ${pack.logo} | Tags: ${pack.tags}" }
        pack.rounds.forEachIndexed { ri, round ->
            logger.info { "  Round ${ri + 1}: \"${round.name}\" (${round.type})" }
            round.themes.forEachIndexed { ti, theme ->
                logger.info { "    Theme ${ti + 1}: \"${theme.name}\" — ${theme.questions.size} questions" }
                theme.questions.forEach { q ->
                    val contentSummary = q.contents.joinToString(", ") {
                        when (it) {
                            is Content.Text -> "Text"
                            is Content.Media -> when (val source = it.source) {
                                is Content.Media.Source.Local -> "${it.type}(${source.path.fileName})"
                                is Content.Media.Source.Remote -> "${it.type}(${source.url})"
                            }
                        }
                    }
                    val answerSummary = when (val a = q.answer) {
                        is Answer.Simple -> {
                            val c = if (a.contents.isNotEmpty()) " | Contents: ${a.contents.size}" else ""
                            "Simple(right=${a.right}, wrong=${a.wrong}$c)"
                        }
                        is Answer.Select -> "Select(options=${a.options.map { "${it.name}=${it.answer}" }})"
                        is Answer.Point -> a.toString()
                    }
                    logger.info { "      [${q.price}] ${q.type::class.simpleName} | Content: $contentSummary | Answer: $answerSummary" }
                }
            }
        }
        logger.info { "=== End Pack ===" }
    }

    private fun replaceSession(pack: Package) {
        playback.close()
        engine.removeListener(engineListener)
        server.stop()
        pointImages.close()

        // Apply may still be queued for display. Take the accepted settings from the engine.
        val settings = engine.state.settings
        engine = GameEngine(pack)
        check(engine.process(ConfigureGame(settings)).isRight())
        displayed = engine.snapshot()
        pointImages = createPointImages(engine)
        server = createServer(engine, pointImages)
        playback = QuestionPlayback(engine, scope)
        engineListener = bindEngine(engine, playback)
        server.start()
        joinUrl = lanUrl()
        publishState()
        logger.info { "Session replaced with new pack: ${pack.name}" }
    }

    /**
     * Engine listeners run under the engine lock on whichever thread called
     * `engine.process`: the EDT for host actions and timers, a Ktor worker for
     * phone requests. The work is always queued to the EDT, never run inline:
     * playback and Compose state are EDT-only, the queue keeps transitions in
     * engine order whatever thread they came from, and the lock is released
     * before any UI work, so a waiting Buzz is not delayed by it (its Reaction
     * Time is read under the lock). A transition still queued when the session
     * is replaced reaches only its own, closed playback.
     */
    private fun bindEngine(target: GameEngine, targetPlayback: QuestionPlayback): (EngineTransition) -> Unit {
        val listener: (EngineTransition) -> Unit = { transition ->
            EventQueue.invokeLater {
                targetPlayback.onTransition(transition)
                if (targetPlayback === playback) {
                    // Pair the views with the exact transition playback has consumed, even if a
                    // phone has already moved the engine to the next phase on a worker thread.
                    displayed = EngineSnapshot(transition.state, transition.phase)
                    val point = transition.state.currentQuestion?.answer as? Answer.Point
                    if (point != null && !transition.phase.hidesQuestionContent &&
                        (transition.previousState.currentQuestion == null || transition.previousPhase.hidesQuestionContent)
                    ) {
                        val images = pointImages
                        scope.launch(Dispatchers.IO) { images.preload(point.image) }
                    }
                    if (transition.previousPhase == GamePhase.ChoosingQuestion && transition.state.currentQuestion != null) {
                        showCompleted = false
                    }
                    loadedPackKey?.let { packHistory.record(it, transition, System.currentTimeMillis()) }
                    publishState()
                }
            }
        }
        target.addListener(listener)
        return listener
    }

    private fun onEdt(block: () -> Unit) {
        if (EventQueue.isDispatchThread()) block() else EventQueue.invokeLater(block)
    }

    private fun publishState() {
        stateChangeCount++
        if (!EventQueue.isDispatchThread()) {
            logger.warn { "publishState() called from non-EDT thread: ${Thread.currentThread().name} (count=$stateChangeCount)" }
        }
        uiState = withGameViews(uiState)
    }

    /** [previous] with fresh audience views and session fields; the initial state when it is null. */
    private fun withGameViews(previous: DesktopUiState?): DesktopUiState {
        val url = joinUrl
        val (host, sharedDisplay) = audienceViews(
            state = displayed.state,
            phase = displayed.phase,
            playback = playback.view,
            joinUrl = url,
            showCompleted = showCompleted,
            pointPicture = if (displayed.phase.hidesQuestionContent) null else
                (displayed.state.currentQuestion?.answer as? Answer.Point)?.let { pointImages.picture(it.image) },
        )
        val session = (previous?.session ?: HostSession(url, displayed.state.settings)).copy(
            serverUrl = url,
            settings = displayed.state.settings,
            loadedPackPath = loadedPackPath,
            scannedPacks = scannedPacks,
            isScanningPacks = isScanningPacks,
            packHistory = packHistory.records,
        )
        return previous?.copy(host = host, sharedDisplay = sharedDisplay, session = session)
            ?: DesktopUiState(host, sharedDisplay, session)
    }

    private fun updateSession(change: HostSession.() -> HostSession) {
        uiState = uiState.copy(session = uiState.session.change())
    }

    private fun setError(message: UiMessage) {
        updateSession { copy(errorMessage = message, infoMessage = null) }
    }

    private fun setInfo(message: UiMessage) {
        updateSession { copy(infoMessage = message, errorMessage = null) }
    }

    private fun clearMessages() {
        updateSession { copy(errorMessage = null, infoMessage = null) }
    }

    private fun createPointImages(target: GameEngine) = PointImages(
        isCurrent = { image -> (target.state.currentQuestion?.answer as? Answer.Point)?.image === image },
    ) {
        EventQueue.invokeLater { if (engine === target) publishState() }
    }

    private fun createServer(target: GameEngine, images: PointImages) =
        GameServer(
            engine = target,
            displayFrames = sharedDisplayFrames(displayMedia, audioPlayback) { uiState.sharedDisplay },
            displayAudio = displayMedia.webAudio.packets,
            port = port,
            pointImage = images::png,
            buzzAllowed = { !target.state.isTimerPaused },
        )

    /** Looked up when the server (re)starts, not on every published state: it walks every network interface. */
    private fun lanUrl() = "http://${resolveLanIp()}:$port"

    private fun emptyPack() = Package(
        name = "Game",
        logo = "",
        tags = emptyList(),
        author = "",
        rounds = emptyList(),
    )
}
