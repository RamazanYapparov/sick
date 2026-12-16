package com.sick.server.routes

import io.ktor.http.ContentType
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

fun Application.installPageRoute() {
    val resources = mapOf(
        "/" to ("index.html" to ContentType.Text.Html),
        "/point.js" to ("point.js" to ContentType.Application.JavaScript),
        "/phone.js" to ("phone.js" to ContentType.Application.JavaScript),
        "/phone.css" to ("phone.css" to ContentType.Text.CSS),
    )
    routing {
        resources.forEach { (path, resource) ->
            val text = checkNotNull(object {}.javaClass.getResource("/phone/${resource.first}")).readText()
            get(path) { call.respondText(text, resource.second) }
        }
    }
}
