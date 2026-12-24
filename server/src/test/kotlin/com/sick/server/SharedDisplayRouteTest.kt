package com.sick.server

import com.sick.server.routes.installSharedDisplayRoute
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readBytes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SharedDisplayRouteTest {
    @Test fun `late viewers see the current frame and leaving does not stop the other viewer`() = testApplication {
        val frames = MutableSharedFlow<ByteArray>()
        val audio = MutableSharedFlow<ByteArray>()
        application {
            install(io.ktor.server.websocket.WebSockets)
            installSharedDisplayRoute(frames, audio)
        }
        val sockets = createClient { install(WebSockets) }
        assertTrue(client.get("/display").contentType()?.match(ContentType.Text.Html) == true)
        suspend fun WebSocketSession.frame() = withTimeout(5_000) {
            assertIs<Frame.Binary>(incoming.receive()).readBytes()
        }
        val board = byteArrayOf(1)
        val question = byteArrayOf(2)
        val answer = byteArrayOf(3)
        sockets.webSocket("/display/ws") {
            withTimeout(5_000) { frames.subscriptionCount.first { it == 1 } }
            frames.emit(board)
            assertContentEquals(board, frame())
            assertEquals(0, audio.subscriptionCount.value)
            sockets.webSocket("/display/audio") {
                withTimeout(5_000) { audio.subscriptionCount.first { it == 1 } }
                val samples = byteArrayOf(1, 2, 3, 4)
                audio.emit(samples)
                audio.emit(ByteArray(0)) // Pause discards scheduled audio, not the connection.
                assertContentEquals(samples, frame())
                assertContentEquals(ByteArray(0), frame())
            }
            withTimeout(5_000) { audio.subscriptionCount.first { it == 0 } }
            frames.emit(question)
            assertContentEquals(question, frame())
            sockets.webSocket("/display/ws") {
                assertContentEquals(question, frame())
                send(Frame.Text("buzz"))
                assertTrue(withTimeout(5_000) { incoming.receiveCatching().isClosed })
            }
            frames.emit(answer)
            assertContentEquals(answer, frame())
        }
        withTimeout(5_000) { frames.subscriptionCount.first { it == 0 } }
    }
}
