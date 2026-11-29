package app.ui.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import java.io.InputStream
import javax.imageio.ImageIO

/**
 * Decodes the encoded image [input] carries.
 *
 * Skia reads JPEG, PNG, GIF and WebP; AVIF is not among them, so a failed Skia
 * decode falls back to ImageIO, where the AVIF reader the app ships handles it.
 */
internal fun decodeImage(input: InputStream): ImageBitmap? {
    val bytes = input.use { it.readBytes() }
    return runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }
        .recoverCatching { ImageIO.read(bytes.inputStream())?.toComposeImageBitmap() }
        .getOrNull()
}
