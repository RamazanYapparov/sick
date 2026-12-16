package app.ui.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import app.state.PointPicture
import com.sick.model.Content
import org.jetbrains.skia.*
import java.io.InputStream
import java.nio.file.Files
import kotlin.math.roundToInt

private const val MAX_INPUT = 24 * 1024 * 1024
private const val MAX_PIXELS = 32_000_000L
private const val PHONE_EDGE = 1600

/** One unmarked bitmap for both windows and every finalist, even for a changing remote URL.
 * Load only on IO workers. Closing waits for local reads, never for a network request or decode. */
internal class PointImages(
    private val isCurrent: (Content.Media) -> Boolean,
    private val changed: () -> Unit,
) : AutoCloseable {
    private val files = Any()
    @Volatile private var closed = false
    private class Entry(val image: Content.Media, val picture: PointPicture) {
        val png by lazy { picture.bitmap?.phonePng() }
    }
    @Volatile private var current: Entry? = null

    fun picture(image: Content.Media): PointPicture =
        current?.takeIf { it.image === image }?.picture ?: PointPicture(loading = true)

    fun preload(image: Content.Media) { load(image) }

    fun png(image: Content.Media): ByteArray? = load(image)?.png

    // Concurrent requests share a failed fetch too. Only a later retry starts a new fetch.
    @Synchronized private fun load(image: Content.Media, seen: Entry? = current): Entry? {
        if (closed || !isCurrent(image)) return null
        current?.takeIf { it.image === image && (it !== seen || it.picture.bitmap != null) }?.let { return it }
        val bitmap = runCatching {
            val bytes = when (val source = image.source) {
                is Content.Media.Source.Local -> synchronized(files) {
                    if (closed) return null
                    Files.newInputStream(source.path).use { it.readBounded() }
                }
                is Content.Media.Source.Remote -> {
                    require(source.url.protocol in setOf("http", "https"))
                    source.url.openConnection().apply {
                        connectTimeout = 3_000
                        readTimeout = 4_000
                        useCaches = false
                    }.getInputStream().use { it.readBounded() }
                }
            }
            decodeImage(bytes, MAX_PIXELS)
        }.getOrNull()
        if (closed || !isCurrent(image)) return null
        return Entry(image, PointPicture(bitmap)).also {
            current = it
            changed()
        }
    }

    override fun close() = synchronized(files) {
        closed = true
        current = null
    }
}

private fun InputStream.readBounded(): ByteArray = readNBytes(MAX_INPUT + 1).also { require(it.size <= MAX_INPUT) }

/** Re-encode pixels only. Never forward original file metadata, animation or desktop overlays. */
private fun ImageBitmap.phonePng(): ByteArray? {
    val scale = minOf(1.0, PHONE_EDGE.toDouble() / maxOf(width, height))
    val w = (width * scale).roundToInt().coerceAtLeast(1)
    val h = (height * scale).roundToInt().coerceAtLeast(1)
    return Surface.makeRasterN32Premul(w, h).use { surface ->
        Image.makeFromBitmap(asSkiaBitmap()).use { image ->
            surface.canvas.drawImageRect(image, Rect.makeWH(width.toFloat(), height.toFloat()),
                Rect.makeWH(w.toFloat(), h.toFloat()), SamplingMode.LINEAR, null, true)
        }
        surface.makeImageSnapshot().use { it.encodeToData(EncodedImageFormat.PNG)?.use { data -> data.bytes } }
    }
}
