package com.sick.server

import com.sick.server.routes.installPageRoute
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageRouteTest {

    @Test
    fun `GET slash returns 200 with HTML content type`() = testApplication {
        application { installPageRoute() }

        val response = client.get("/")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.contentType()?.match(ContentType.Text.Html) == true)
    }

    @Test
    fun `GET slash HTML contains join endpoint reference`() = testApplication {
        application { installPageRoute() }

        val body = client.get("/").bodyAsText()

        assertTrue(body.contains("/join"))
    }

    @Test
    fun `phone assets are served locally with WebSocket commands`() = testApplication {
        application { installPageRoute() }

        val html = client.get("/").bodyAsText()
        assertTrue(html.contains("/phone.js"))
        assertTrue(html.contains("""id="keep-awake" type="checkbox" checked"""))
        assertTrue(html.contains("""<video id="screen-stream" muted playsinline"""))
        val script = client.get("/phone.js")
        assertEquals(HttpStatusCode.OK, script.status)
        assertTrue(script.bodyAsText().contains("/ws"))
        assertTrue(script.bodyAsText().contains("sendCommand('buzz')"))
        assertEquals(HttpStatusCode.OK, client.get("/phone.css").status)
    }
}
