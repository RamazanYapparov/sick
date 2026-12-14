package com.sick.server

import com.sick.event.AdjustPlayerScore
import com.sick.server.phone.*
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class PhoneSubscriptionTest {
    @Test fun `result overflow ends slow connection instead of silently losing acknowledgements`() = runBlocking {
        val engine = phoneEngine()
        val subscription = PhoneSubscription(engine)
        repeat(32) { assertTrue(subscription.offerResult(CommandResult(it.toLong(), "accepted", null, null, 1))) }
        assertFalse(subscription.offerResult(CommandResult(33, "accepted", null, null, 1)))
        assertEquals("slow_connection", subscription.ended.await())
        assertTrue(subscription.snapshots.receiveCatching().isSuccess) // final buffered snapshot
        assertTrue(subscription.snapshots.receiveCatching().isClosed)
        engine.process(AdjustPlayerScore(engine.state.players.first().id, 1))
        assertEquals(1, engine.state.players.first().score)
        subscription.close()
    }
    @Test fun `slow subscriber keeps only latest full snapshot without blocking engine`() = runBlocking {
        val engine = phoneEngine()
        val alice = engine.state.players.first().id
        val subscription = PhoneSubscription(engine)
        val initial = subscription.snapshots.receive()
        repeat(2000) { engine.process(AdjustPlayerScore(alice, 1)) }
        val latest = subscription.snapshots.receive()
        assertEquals(initial.state.revision + 2000, latest.state.revision)
        assertEquals(2000, latest.state.findPlayer(alice)!!.score)
        assertTrue(subscription.snapshots.tryReceive().isFailure)
        subscription.close()
        engine.process(AdjustPlayerScore(alice, 1))
        assertTrue(subscription.snapshots.tryReceive().isClosed)
    }

    @Test fun `subscription racing a transition cannot miss the latest revision`() {
        val engine = phoneEngine()
        val player = engine.state.players.first().id
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val start = CountDownLatch(1)
                val observer = pool.submit<PhoneSubscription> { start.await(); PhoneSubscription(engine) }
                val mutation = pool.submit { start.await(); engine.process(AdjustPlayerScore(player, 1)) }
                start.countDown()
                val subscription = observer.get(3, TimeUnit.SECONDS)
                mutation.get(3, TimeUnit.SECONDS)
                assertEquals(engine.snapshot(), subscription.snapshots.tryReceive().getOrThrow())
                subscription.close()
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun `session replacement ends current and future subscriptions and removes observations`() = runBlocking {
        val engine = phoneEngine()
        val connections = PhoneConnections(engine)
        val subscription = connections.open()
        subscription.snapshots.tryReceive()
        connections.close()
        assertEquals("session_replaced", subscription.ended.await())
        engine.process(AdjustPlayerScore(engine.state.players.first().id, 1))
        assertTrue(subscription.snapshots.tryReceive().isClosed)
        assertTrue(connections.open().ended.isCompleted)
    }

    @Test fun `request history never executes duplicated or evicted IDs`() {
        val history = RequestHistory(capacity = 2)
        var executions = 0
        fun execute(id: Long) = history.execute(id, 100) {
            executions++
            CommandResult(null, "accepted", null, null, id)
        }
        val first = execute(1)
        assertEquals(first, execute(1))
        execute(2)
        execute(3)
        assertEquals("expired_request", execute(1).reason)
        assertEquals(3, executions)
    }
}
