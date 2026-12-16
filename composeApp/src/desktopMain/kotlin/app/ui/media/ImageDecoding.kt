package app.ui.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.state.QuestionDisplayItem
import org.jetbrains.skia.Image
import java.io.File
import java.io.InputStream
import javax.imageio.ImageIO

internal fun QuestionDisplayItem.Image.loadBitmap(): Result<ImageBitmap> = runCatching {
    val input = when (this) {
        is QuestionDisplayItem.LocalImage -> File(absolutePath).inputStream()
        is QuestionDisplayItem.RemoteImage -> url.openStream()
    }
    checkNotNull(input.buffered().use(::decodeImage))
}

/**
 * Decodes the encoded image [input] carries.
 *
 * Skia reads JPEG, PNG, GIF and WebP; AVIF is not among them, so a failed Skia
 * decode falls back to ImageIO, where the AVIF reader the app ships handles it.
 */
internal fun decodeImage(input: InputStream): ImageBitmap? = decodeImage(input.use { it.readBytes() })

internal fun decodeImage(bytes: ByteArray, maxPixels: Long = Long.MAX_VALUE): ImageBitmap? {
    return runCatching {
        Image.makeFromEncoded(bytes).use {
            if (it.width.toLong() * it.height > maxPixels) return null
            it.toComposeImageBitmap()
        }
    }.recoverCatching {
        ImageIO.createImageInputStream(bytes.inputStream()).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                if (reader.getWidth(0).toLong() * reader.getHeight(0) > maxPixels) return null
                reader.read(0).toComposeImageBitmap()
            } finally {
                reader.dispose()
            }
        }
    }.getOrNull()
}
