package com.sick.server.phone

import com.sick.engine.EngineSnapshot
import com.sick.engine.GameEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel

/** One replaceable snapshot per phone. The callback never builds views or waits for I/O. */
class PhoneSubscription(engine: GameEngine) : AutoCloseable {
    val snapshots = Channel<EngineSnapshot>(Channel.CONFLATED)
    val results = Channel<CommandResult>(32)
    val ended = CompletableDeferred<String>()
    private val observation = engine.observe { snapshots.trySend(it) }

    fun offerResult(result: CommandResult): Boolean = results.trySend(result).isSuccess.also {
        if (!it) end("slow_connection")
    }

    fun end(reason: String) {
        ended.complete(reason)
        close()
    }

    override fun close() {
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
