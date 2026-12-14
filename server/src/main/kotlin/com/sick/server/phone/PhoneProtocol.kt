package com.sick.server.phone

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.sick.engine.GameEngine
import com.sick.engine.GameError
import com.sick.event.*
import com.sick.service.PlayerError
import java.util.UUID

internal val phoneJson = ObjectMapper()
    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

internal const val PROTOCOL_VERSION = 1
internal const val MAX_MESSAGE_BYTES = 4096L

data class ClientMessage(
    val type: String, val requestId: Long? = null, val playerId: UUID? = null,
    val version: Int? = null, val questionId: UUID? = null, val selectionTurn: Long? = null,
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
    val type = string("type")
    val fields = when (type) {
        "identify" -> setOf("type", "version", "playerId")
        "buzz", "skip" -> setOf("type", "requestId")
        "select" -> setOf("type", "requestId", "questionId", "selectionTurn")
        else -> throw IllegalArgumentException("Unsupported message type")
    }
    require(node.fieldNames().asSequence().all { it in fields }) { "Unexpected field" }
    if (type == "identify") {
        val version = number("version")
        require(version == PROTOCOL_VERSION.toLong()) { "Unsupported protocol version" }
        return ClientMessage(type, playerId = UUID.fromString(string("playerId")), version = version.toInt())
    }
    val id = number("requestId")
    require(id in 1..9_007_199_254_740_991L) { "Invalid requestId" }
    return ClientMessage(type, requestId = id,
        questionId = if (type == "select") UUID.fromString(string("questionId")) else null,
        selectionTurn = if (type == "select") number("selectionTurn") else null)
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
                    (event is PlayerBuzzed || event is PlayerSkipped)
                ) "paused" else "wrong_phase_or_ineligible"
            }
            val message = when {
                error !is GameError.InvalidEvent -> error.message
                reason == "paused" -> "Game is paused"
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
