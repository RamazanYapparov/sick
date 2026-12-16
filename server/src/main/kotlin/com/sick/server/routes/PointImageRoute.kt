package com.sick.server.routes

import com.sick.model.Content
import com.sick.server.phone.PhoneConnections
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.util.UUID

private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

internal fun Application.installPointImageRoute(connections: PhoneConnections, png: (Content.Media) -> ByteArray?) {
    val slots = Semaphore(16)
    routing {
        get("/point-image/{ref}") {
            call.response.header(HttpHeaders.CacheControl, "private, no-store")
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header("Cross-Origin-Resource-Policy", "same-origin")
            val raw = call.parameters["ref"]
            val token = raw?.takeIf { it.length == 36 }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val image = token?.let(connections::resolve) ?: return@get call.respond(HttpStatusCode.NotFound)
            if (!slots.tryAcquire()) return@get call.respond(HttpStatusCode.ServiceUnavailable)
            try {
                val bytes = try {
                    withContext(Dispatchers.IO) { png(image) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                // A slow decode can outlive an attempt, connection or Pack.
                if (connections.resolve(token) !== image || bytes == null || bytes.size !in 1..MAX_IMAGE_BYTES) {
                    return@get call.respond(HttpStatusCode.NotFound)
                }
                call.respondBytes(bytes, ContentType.Image.PNG)
            } finally {
                slots.release()
            }
        }
    }
}
