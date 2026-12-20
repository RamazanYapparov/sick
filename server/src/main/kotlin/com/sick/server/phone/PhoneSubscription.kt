package com.sick.server.phone

import com.sick.engine.EngineSnapshot
import com.sick.engine.GameEngine
import com.sick.model.Answer
import com.sick.model.Content
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import java.util.UUID

/** One replaceable snapshot per phone. The callback never builds views or waits for I/O. */
class PhoneSubscription(engine: GameEngine) : AutoCloseable {
    val snapshots = Channel<EngineSnapshot>(Channel.CONFLATED)
    val results = Channel<CommandResult>(32)
    val ended = CompletableDeferred<String>()
    private val observation = engine.observe { snapshots.trySend(it) }

    // One bearer reference per socket, player and question. Pause rotates attempt
    // IDs and collection steps without discarding an unsubmitted local marker.
    private data class Grant(val player: UUID, val round: Int, val point: PhonePoint, val token: UUID = UUID.randomUUID())
    @Volatile private var grant: Grant? = null

    internal fun view(snapshot: EngineSnapshot, player: UUID): PhoneView? {
        val view = phoneView(snapshot, player)
        val point = view?.point
        if (point == null || point.locked) {
            grant = null
            return view
        }
        val round = snapshot.state.currentRoundIndex
        val current = grant?.takeIf { it.point.questionId == point.questionId && it.player == player && it.round == round }
            ?: Grant(player, round, point)
        grant = current
        return view.copy(point = point.copy(imageRef = current.token))
    }

    internal fun resolve(token: UUID, snapshot: EngineSnapshot): Content.Media? {
        val current = grant?.takeIf { it.token == token } ?: return null
        val (state, phase) = snapshot
        if (state.currentRoundIndex != current.round || state.findPlayer(current.player) == null) return null
        val point = state.pointView(phase, current.player) ?: return null
        if (point.questionId != current.point.questionId || point.locked) return null
        return (state.currentQuestion?.answer as? Answer.Point)?.image
    }

    fun offerResult(result: CommandResult): Boolean = results.trySend(result).isSuccess.also {
        if (!it) end("slow_connection")
    }

    fun end(reason: String) {
        ended.complete(reason)
        close()
    }

    override fun close() {
        grant = null
        observation.close()
        snapshots.close()
        results.close()
    }
}

/** Also closes engine observations synchronously before a session is replaced. */
class PhoneConnections(private val engine: GameEngine) : AutoCloseable {
    private val subscriptions = mutableSetOf<PhoneSubscription>()
    private var stopped = false

    @Synchronized fun open(): PhoneSubscription = PhoneSubscription(engine).also {
        if (stopped) it.end("session_replaced") else subscriptions.add(it)
    }

    @Synchronized internal fun resolve(token: UUID): Content.Media? {
        val snapshot = engine.snapshot()
        return subscriptions.firstNotNullOfOrNull { it.resolve(token, snapshot) }
    }

    @Synchronized fun remove(subscription: PhoneSubscription) {
        subscriptions.remove(subscription)
        subscription.close()
    }

    @Synchronized override fun close() {
        stopped = true
        subscriptions.forEach { it.end("session_replaced") }
        subscriptions.clear()
    }
}
