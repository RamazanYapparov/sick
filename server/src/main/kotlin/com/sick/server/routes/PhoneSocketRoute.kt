package com.sick.server.routes

import com.sick.engine.GameEngine
import com.sick.event.*
import com.sick.server.phone.*
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import java.time.Duration

fun Application.installPhoneSocketRoute(
    engine: GameEngine,
    connections: PhoneConnections = PhoneConnections(engine),
    buzzAllowed: () -> Boolean = { true },
) {
    install(WebSockets) {
        pingPeriod = Duration.ofSeconds(15)
        timeout = Duration.ofSeconds(15)
        maxFrameSize = MAX_MESSAGE_BYTES
    }
    environment.monitor.subscribe(ApplicationStopping) { connections.close() }
    routing {
        webSocket("/ws") {
            suspend fun write(value: Any) = withTimeout(5_000) {
                send(Frame.Text(phoneJson.writeValueAsString(value)))
                flush()
            }
            val identity = try {
                val frame = withTimeout(10_000) { incoming.receive() }
                require(frame is Frame.Text) { "Expected text JSON" }
                parseMessage(frame.readText()).also { require(it.type == "identify") { "Identify first" } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                write(mapOf("type" to "error", "reason" to "invalid_identification", "version" to PROTOCOL_VERSION))
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Invalid identification"))
                return@webSocket
            }
            val playerId = identity.playerId!!
            val subscription = connections.open()
            try {
                val initial = subscription.snapshots.receiveCatching().getOrNull()
                if (subscription.ended.isCompleted) {
                    write(mapOf("type" to "sessionEnded", "reason" to subscription.ended.await()))
                    return@webSocket
                }
                if (initial == null || initial.state.findPlayer(playerId) == null) {
                    write(mapOf("type" to "sessionEnded", "reason" to "player_gone"))
                    return@webSocket
                }
                write(mapOf("type" to "ready", "version" to PROTOCOL_VERSION))
                write(mapOf("type" to "state", "view" to phoneView(initial, playerId)))
                val results = subscription.results
                val history = RequestHistory()
                coroutineScope {
                    val reader = launch {
                        try {
                            for (frame in incoming) {
                                val result = try {
                                    require(frame is Frame.Text) { "Expected text JSON" }
                                    val message = parseMessage(frame.readText())
                                    require(message.type != "identify") { "Already identified" }
                                    history.execute(message.requestId!!, engine.snapshot().state.revision) {
                                        if ((message.type == "buzz" || message.type == "skip") && !buzzAllowed()) {
                                            CommandResult(null, "rejected", "paused", "Game is paused", engine.snapshot().state.revision)
                                        } else {
                                            val event = when (message.type) {
                                                "buzz" -> PlayerBuzzed(playerId)
                                                "skip" -> PlayerSkipped(playerId)
                                                "select" -> PlayerSelectedQuestion(playerId, message.questionId!!, message.selectionTurn!!)
                                                else -> error("Unknown command")
                                            }
                                            dispatchPhoneCommand(engine, event).first
                                        }
                                    }
                                } catch (_: IllegalArgumentException) {
                                    CommandResult(null, "rejected", "malformed_message", "Invalid command", engine.snapshot().state.revision)
                                } catch (_: com.fasterxml.jackson.core.JacksonException) {
                                    CommandResult(null, "rejected", "malformed_message", "Invalid JSON", engine.snapshot().state.revision)
                                }
                                if (!subscription.offerResult(result)) break
                            }
                        } finally {
                            results.close()
                        }
                    }
                    try {
                        var running = true
                        while (running) {
                            // Results are not conflated. Terminal signals and results take priority.
                            select<Unit> {
                                subscription.ended.onAwait { reason ->
                                    if (reason != "slow_connection") write(mapOf("type" to "sessionEnded", "reason" to reason))
                                    running = false
                                }
                                results.onReceiveCatching { result ->
                                    if (result.isClosed) running = false else write(result.getOrThrow())
                                }
                                subscription.snapshots.onReceiveCatching { update ->
                                    val snapshot = update.getOrNull()
                                    if (snapshot != null) {
                                        val view = phoneView(snapshot, playerId)
                                        if (view == null) {
                                            write(mapOf("type" to "sessionEnded", "reason" to "player_gone"))
                                            running = false
                                        } else write(mapOf("type" to "state", "view" to view))
                                    } else running = false
                                }
                            }
                        }
                    } finally {
                        reader.cancel()
                        results.cancel()
                    }
                }
            } finally {
                connections.remove(subscription)
            }
        }
    }
}
