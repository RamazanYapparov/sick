package com.sick.server.phone

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.sick.engine.GameEngine
import com.sick.engine.GameError
import com.sick.event.*
import com.sick.service.PlayerError
import com.sick.model.ImagePoint
import com.sick.model.MAX_FINAL_TEXT
import java.util.UUID

internal val phoneJson = ObjectMapper()
    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

internal const val PROTOCOL_VERSION = 1
internal const val MAX_MESSAGE_BYTES = 4096L

data class ClientMessage(
    val type: String, val requestId: Long? = null, val playerId: UUID? = null,
    val command: ((UUID) -> GameEvent)? = null,
)

internal fun parseMessage(text: String): ClientMessage {
    require(text.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES) { "Message too large" }
    val node = phoneJson.readTree(text)
    require(node != null && node.isObject) { "Expected a JSON object" }
    fun string(key: String): String {
        val value = node.get(key)
        require(value != null && value.isTextual) { "Missing or invalid $key" }
        return value.textValue()
    }
    fun number(key: String): Long {
        val value = node.get(key)
        require(value != null && value.isIntegralNumber && value.canConvertToLong()) { "Missing or invalid $key" }
        return value.longValue()
    }
    fun integer(key: String): Int {
        val n = number(key)
        require(n in Int.MIN_VALUE..Int.MAX_VALUE)
        return n.toInt()
    }
    fun uuid(key: String): UUID {
        val raw = string(key)
        return UUID.fromString(raw).also { require(it.toString().equals(raw, ignoreCase = true)) }
    }
    fun coordinate(key: String): Double {
        val value = node.get(key)
        require(value != null && value.isNumber && value.doubleValue().isFinite())
        return value.doubleValue()
    }
    val type = string("type")
    val option = type == "submit" && node.has("optionId")
    val point = type == "submit" && node.has("x")
    val fields = when (type) {
        "identify" -> setOf("type", "version", "playerId")
        "buzz", "skip" -> setOf("type", "requestId")
        "select" -> setOf("type", "requestId", "questionId", "selectionTurn")
        "bid" -> setOf("type", "requestId", "turnId", "amount")
        "pass" -> setOf("type", "requestId", "turnId")
        "assignSecret" -> setOf("type", "requestId", "step", "recipientId")
        "chooseSecretPrice" -> setOf("type", "requestId", "step", "amount")
        "removeTheme", "selectFinalTheme" -> setOf("type", "requestId", "step", "themeId")
        "confirmStake" -> setOf("type", "requestId", "step", "amount")
        "draft", "submit" -> if (option || point) {
            val turn = if (node.has("attemptId")) setOf("attemptId") else setOf("step", "version")
            val answer = if (point) setOf("x", "y") else setOf("optionId")
            setOf("type", "requestId", "questionId") + turn + answer
        } else setOf("type", "requestId", "step", "version", "text")
        else -> throw IllegalArgumentException("Unsupported message type")
    }
    require(node.fieldNames().asSequence().all { it in fields }) { "Unexpected field" }
    if (type == "identify") {
        val version = number("version")
        require(version == PROTOCOL_VERSION.toLong()) { "Unsupported protocol version" }
        return ClientMessage(type, playerId = uuid("playerId"))
    }
    val id = number("requestId")
    require(id in 1..9_007_199_254_740_991L) { "Invalid requestId" }
    val command: (UUID) -> GameEvent = when (type) {
        "buzz" -> ::PlayerBuzzed
        "skip" -> ::PlayerSkipped
        "select" -> {
            val question = uuid("questionId")
            val turn = number("selectionTurn")
            fun(player: UUID) = PlayerSelectedQuestion(player, question, turn)
        }
        "bid" -> {
            val turn = uuid("turnId")
            val amount = integer("amount")
            fun(player: UUID) = AuctionBid(player, turn, amount)
        }
        "pass" -> {
            val turn = uuid("turnId")
            fun(player: UUID) = AuctionPass(player, turn)
        }
        "assignSecret" -> {
            val step = uuid("step")
            val recipient = uuid("recipientId")
            fun(player: UUID) = AssignSecret(step, player, recipient)
        }
        "chooseSecretPrice" -> {
            val step = uuid("step")
            val amount = integer("amount")
            fun(player: UUID) = ChooseSecretPrice(step, player, amount)
        }
        "removeTheme", "selectFinalTheme" -> {
            val step = uuid("step")
            val theme = integer("themeId")
            fun(player: UUID) = if (type == "selectFinalTheme") SelectFinalTheme(step, player, theme)
                else RemoveTheme(step, player, theme)
        }
        "confirmStake" -> {
            val step = uuid("step")
            val amount = integer("amount")
            fun(player: UUID) = ConfirmStake(step, player, amount)
        }
        else -> if (node.has("attemptId")) {
            val attempt = uuid("attemptId")
            val question = uuid("questionId")
            if (point) {
                val spot = ImagePoint(coordinate("x"), coordinate("y"))
                fun(player: UUID) = SubmitPoint(player, question, attempt, spot)
            } else {
                val choice = integer("optionId")
                fun(player: UUID) = SubmitOption(player, question, attempt, choice)
            }
        } else {
            val step = uuid("step")
            val version = number("version")
            require(version in 1..9_007_199_254_740_991L)
            if (point) {
                val question = uuid("questionId")
                val spot = ImagePoint(coordinate("x"), coordinate("y"))
                fun(player: UUID) = SubmitFinalPoint(step, player, version, question, spot)
            } else if (option) {
                val question = uuid("questionId")
                val choice = integer("optionId")
                fun(player: UUID) = SubmitFinalOption(step, player, version, question, choice)
            } else {
                val answer = string("text")
                require(answer.length <= MAX_FINAL_TEXT)
                fun(player: UUID) = WriteFinalAnswer(step, player, version, answer, submit = type == "submit")
            }
        }
    }
    return ClientMessage(type, requestId = id, command = command)
}

data class CommandResult(
    val requestId: Long?, val outcome: String, val reason: String?, val message: String?, val revision: Long,
    val type: String = "result",
)

/** Used by HTTP and WebSocket alike; the engine authorizes the command under its lock. */
internal fun dispatchPhoneCommand(engine: GameEngine, event: GameEvent): Pair<CommandResult, GameError?> {
    val observed = engine.processObserved(event)
    val revision = observed.snapshot.state.revision
    return observed.result.fold(
        ifLeft = { error ->
            val reason = when (error) {
                is GameError.PlayerError -> if (error.inner is PlayerError.NotFound) "player_gone" else "player_error"
                is GameError.ForbiddenSelection -> "forbidden_selection"
                is GameError.StaleSelection -> "stale_turn"
                is GameError.QuestionUnavailable, is GameError.QuestionNotFound -> "question_unavailable"
                is GameError.InvalidEvent -> if (observed.snapshot.state.isTimerPaused &&
                    (event is PlayerBuzzed || event is PlayerSkipped || event is SubmitOption || event is SubmitPoint ||
                        event is AuctionBid || event is AuctionPass || event is FinalPlayerEvent ||
                        event is AssignSecret || event is ChooseSecretPrice)
                ) "paused" else "wrong_phase_or_ineligible"
            }
            val message = when {
                error !is GameError.InvalidEvent -> error.message
                reason == "paused" -> "Game is paused"
                event is FinalPlayerEvent -> "This private question action is no longer available"
                event is AssignSecret || event is ChooseSecretPrice -> "This Secret action is no longer available"
                event is AuctionBid || event is AuctionPass -> "This auction action is not available"
                event is SubmitOption || event is SubmitPoint -> "This answer is no longer available"
                event is PlayerBuzzed -> "Buzz is unavailable right now"
                event is PlayerSkipped -> "Skip is unavailable right now"
                else -> "Question selection is unavailable right now"
            }
            CommandResult(null, "rejected", reason, message, revision) to error
        },
        ifRight = { state ->
            val late = event is PlayerBuzzed && state.answeringPlayerId != event.playerId
            CommandResult(null, if (late) "late_buzz" else "accepted", null, null, revision) to null
        },
    )
}

/** Monotonic IDs let us reject evicted requests forever using bounded memory. */
internal class RequestHistory(private val capacity: Int = 64) {
    private var highWater = 0L
    private val results = linkedMapOf<Long, CommandResult>()

    fun execute(id: Long, revision: Long, command: () -> CommandResult): CommandResult {
        results[id]?.let { return it }
        if (id <= highWater) return CommandResult(id, "rejected", "expired_request", "Request ID has already expired", revision)
        highWater = id
        return command().copy(requestId = id).also {
            results[id] = it
            if (results.size > capacity) results.remove(results.keys.first())
        }
    }
}
