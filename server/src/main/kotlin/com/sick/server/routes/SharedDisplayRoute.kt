package com.sick.server.routes

import io.ktor.http.ContentType
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

/** One renderer for all spectators. Only the latest complete JPEG matters to a slow or new viewer. */
internal fun Application.installSharedDisplayRoute(frames: Flow<ByteArray>, audio: Flow<ByteArray>) {
    val page = checkNotNull(javaClass.getResource("/display.html")).readText()
    val stream = frames.conflate().shareIn(this, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    val stopped = CompletableDeferred<Unit>()
    environment.monitor.subscribe(ApplicationStopping) { stopped.complete(Unit) }
    routing {
        get("/display") { call.respondText(page, ContentType.Text.Html) }
        webSocket("/display/ws") { forward(stream, stopped) }
        // Only opt-in viewers subscribe. Unlike a JPEG, PCM must not be conflated or replayed.
        webSocket("/display/audio") { forward(audio, stopped) }
    }
}

private suspend fun WebSocketSession.forward(packets: Flow<ByteArray>, stopped: CompletableDeferred<Unit>) {
    val writer = launch {
        packets.collect { bytes ->
            withTimeout(5_000) {
                send(Frame.Binary(fin = true, data = bytes))
                flush()
            }
        }
    }
    try {
        select<Unit> {
            stopped.onAwait { }
            writer.onJoin { }
            // There are no spectator commands. Disconnect on input or close.
            incoming.onReceiveCatching { }
        }
    } finally {
        writer.cancel()
    }
}
