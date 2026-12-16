package app.ui.media

import com.sick.model.Content
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

class PointImagesTest {
    @Test fun `all phones share the remote image loaded for the desktop`() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = AtomicInteger()
        val bytes = checkNotNull(javaClass.getResourceAsStream("/blue-64x96.avif")).use { it.readBytes() }
        http.createContext("/map") { request ->
            requests.incrementAndGet()
            request.sendResponseHeaders(200, bytes.size.toLong())
            request.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            val url = URI("http://127.0.0.1:${http.address.port}/map").toURL()
            val media = Content.Media(Content.Type.Image, Content.Media.Source.Remote(url))
            var active = true
            PointImages({ active }) {}.use { images ->
                images.preload(media)
                val first = assertNotNull(images.png(media))
                assertSame(first, images.png(media))
                assertEquals(1, requests.get())
                active = false
                assertNull(images.png(media))
            }
        } finally {
            http.stop(0)
        }
    }

    @Test fun `AVIF pixels survive retry and conversion and no Pack read outlives the session`() {
        val file = Files.createTempFile("point", ".avif")
        val media = Content.Media(Content.Type.Image, Content.Media.Source.Local(file))
        val images = PointImages({ true }) {}
        try {
            assertNull(images.png(media))
            val bytes = checkNotNull(javaClass.getResourceAsStream("/blue-64x96.avif")).use { it.readBytes() }
            assertNull(decodeImage(bytes, maxPixels = 100))
            Files.write(file, bytes)
            images.preload(media)
            val bitmap = assertNotNull(images.picture(media).bitmap)
            Files.delete(file)
            val png = ImageIO.read(assertNotNull(images.png(media)).inputStream())
            assertEquals(64, png.width)
            assertEquals(96, png.height)
            assertEquals(bitmap.width, png.width)
            assertEquals(bitmap.height, png.height)
            assertTrue(java.awt.Color(png.getRGB(32, 48)).blue > 240)
            images.close()
            assertNull(images.png(media))
        } finally {
            images.close()
            Files.deleteIfExists(file)
        }
    }
}
