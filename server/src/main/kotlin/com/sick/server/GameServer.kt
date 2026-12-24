package com.sick.server

import com.sick.engine.GameEngine
import com.sick.model.Content
import com.sick.server.routes.installPointImageRoute
import com.sick.server.routes.installBuzzRoute
import com.sick.server.routes.installJoinRoute
import com.sick.server.routes.installPageRoute
import com.sick.server.routes.installSharedDisplayRoute
import com.sick.server.routes.installSkipRoute
import com.sick.server.routes.installPhoneSocketRoute
import com.sick.server.phone.PhoneConnections
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.flow.Flow

class GameServer(
    private val engine: GameEngine,
    private val displayFrames: Flow<ByteArray>,
    private val displayAudio: Flow<ByteArray>,
    val port: Int = 8080,
    private val pointImage: (Content.Media) -> ByteArray? = { null },
    private val buzzAllowed: () -> Boolean = { true },
) {
    private var server: ApplicationEngine? = null
    private var phoneConnections: PhoneConnections? = null

    fun start() {
        if (server != null) {
            return
        }

        val connections = PhoneConnections(engine)
        phoneConnections = connections
        server = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            installPhoneSocketRoute(engine, connections, buzzAllowed)
            installPointImageRoute(connections, pointImage)
            installPageRoute()
            installSharedDisplayRoute(displayFrames, displayAudio)
            installBuzzRoute(engine, buzzAllowed)
            installSkipRoute(engine, buzzAllowed)
            installJoinRoute(engine)
        }.start(wait = false)
    }

    fun stop() {
        phoneConnections?.close()
        phoneConnections = null
        server?.stop(gracePeriodMillis = 100, timeoutMillis = 500)
        server = null
    }
}
