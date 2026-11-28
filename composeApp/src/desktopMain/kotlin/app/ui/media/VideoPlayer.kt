package app.ui.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import app.ui.theme.Palette
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallbackAdapter
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

private val logger = KotlinLogging.logger {}

private fun formatMillis(ms: Double): String {
    val total = (ms / 1000).toInt()
    val min = total / 60
    val sec = total % 60
    return "$min:${sec.toString().padStart(2, '0')}"
}

/**
 * One decoded video frame, handed from libVLC's video output thread to the
 * composable's thread.
 *
 * [pixels] is freshly allocated for every frame and is never written again
 * once the frame is published, so the composable thread can install it into
 * the Skia [Bitmap] it draws without racing the video thread.
 *
 * The frame must not be handed to Compose as a [Bitmap] owned by the video
 * thread: Compose copies the bitmap's pixels on every draw, so a video thread
 * that re-installs or frees those pixels at the same time frees memory the
 * renderer is still reading, which crashes the JVM inside Skia.
 */
private class VideoFrame(val width: Int, val height: Int, val pixels: ByteArray)

/**
 * Converts ARGB ints (as delivered by vlcj's RenderCallbackAdapter onDisplay)
 * into [dest], with RGBA byte order for Skia's RGBA_8888 pixel format.
 *
 * Only the first [pixelCount] pixels are converted: the callback buffer is
 * reused while libVLC renegotiates the format, so it can be larger than the
 * frame it currently describes.
 *
 * Input:  pixels[i] = Java int 0xAARRGGBB
 * Output: dest[4*i..4*i+3] = [R, G, B, A]
 */
private fun argbIntsToRgbaBytes(pixels: IntArray, dest: ByteArray, pixelCount: Int) {
    var idx = 0
    for (i in 0 until pixelCount) {
        val pixel = pixels[i]
        dest[idx] = ((pixel shr 16) and 0xFF).toByte()
        dest[idx + 1] = ((pixel shr 8) and 0xFF).toByte()
        dest[idx + 2] = (pixel and 0xFF).toByte()
        dest[idx + 3] = ((pixel shr 24) and 0xFF).toByte()
        idx += 4
    }
}

/**
 * Installs [frame] into [bitmap] and returns it as Compose's [ImageBitmap].
 *
 * Must only run on the composable's thread: this is the only place that writes
 * the bitmap Compose draws.
 */
private fun installFrame(bitmap: Bitmap, frame: VideoFrame): ImageBitmap? {
    val info = ImageInfo(frame.width, frame.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)
    if (!bitmap.installPixels(info, frame.pixels, frame.width * 4)) {
        logger.debug { "VideoPlayer: could not install ${frame.width}x${frame.height} frame" }
        return null
    }
    return bitmap.asComposeImageBitmap()
}

/**
 * Returns a platform-appropriate [VideoSurfaceAdapter] for the callback
 * video surface.  On Windows / macOS vlcj ships concrete adapters that
 * hook into the native video pipeline; on other platforms a no-op adapter
 * is used because the callback surface delivers pixels programmatically.
 */
private fun createVideoSurfaceAdapter(): VideoSurfaceAdapter {
    val os = System.getProperty("os.name", "").lowercase()
    return when {
        os.contains("win") ->
            uk.co.caprica.vlcj.player.embedded.videosurface.WindowsVideoSurfaceAdapter()
        os.contains("mac") || os.contains("darwin") ->
            uk.co.caprica.vlcj.player.embedded.videosurface.OsxVideoSurfaceAdapter()
        else ->
            object : VideoSurfaceAdapter {
                override fun attach(mediaPlayer: MediaPlayer, id: Long) {
                    // no-op: pixel data arrives through the callback
                }
            }
    }
}

@Composable
fun VideoPlayer(
    uri: String,
    modifier: Modifier = Modifier,
    paused: Boolean = false,
    muted: Boolean = false,
    onFinished: () -> Unit = {},
) {
    val playerRef = remember { AtomicReference<EmbeddedMediaPlayer?>(null) }
    // The newest frame published by libVLC's video output thread.
    var latestFrame by remember { mutableStateOf<VideoFrame?>(null) }
    // The one bitmap Compose draws; written only on this thread (see installFrame).
    val frameBitmap = remember { Bitmap() }
    var totalMs by remember { mutableStateOf(0.0) }
    var currentMs by remember { mutableStateOf(0.0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val normalizedUri = remember(uri) { normalizeMediaUri(uri) }

    // Installing here (not in the video callback) keeps the drawn bitmap owned by
    // the composition: a new ImageBitmap per frame also makes Compose redraw it.
    val frameImage: ImageBitmap? = remember(latestFrame) {
        latestFrame?.let { installFrame(frameBitmap, it) }
    }

    DisposableEffect(normalizedUri) {
        errorMessage = null
        latestFrame = null
        totalMs = 0.0
        currentMs = 0.0

        val factory = VlcSupport.get()

        // Size of the frame the callback is currently producing. Set on the video
        // thread and read from it, so it is swapped atomically with the format.
        val frameInfo = AtomicReference<ImageInfo?>(null)

        // Pre-allocate the render callback buffer — vlcj 4.x RenderCallbackAdapter
        // does NOT auto-initialise it, and display() will NPE if buffer is null.
        val initialBuffer = IntArray(1920 * 1080) // resized once format is known

        // --- render callback (receives pixel data for each frame) ---
        // Runs on libVLC's video output thread: it only copies the decoded pixels
        // into a fresh array and publishes that. It never touches a Skia object,
        // which is what the composable's thread draws from.
        val renderCb = object : RenderCallbackAdapter(initialBuffer) {
            override fun onDisplay(mediaPlayer: MediaPlayer, pixels: IntArray) {
                try {
                    val info = frameInfo.get() ?: return
                    val w = info.width
                    val h = info.height
                    if (w <= 0 || h <= 0 || pixels.size < w * h) return

                    val rgba = ByteArray(w * h * 4)
                    argbIntsToRgbaBytes(pixels, rgba, w * h)
                    latestFrame = VideoFrame(w, h, rgba)
                } catch (t: Throwable) {
                    logger.debug(t) { "VideoPlayer.onDisplay: frame dropped" }
                }
            }
        }

        // --- buffer-format callback (tells VLC what pixel format we want) ---
        val bufferFormatCb = object : BufferFormatCallback {
            override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                val pitch = sourceWidth * 4
                frameInfo.set(
                    ImageInfo(sourceWidth, sourceHeight, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)
                )
                // Resize the render callback buffer to match actual video dimensions
                renderCb.setBuffer(IntArray(sourceWidth * sourceHeight))
                return BufferFormat("RV32", sourceWidth, sourceHeight, intArrayOf(pitch), intArrayOf(sourceHeight))
            }

            override fun newFormatSize(width: Int, height: Int, pitches: Int, lines: Int) = Unit
            override fun allocatedBuffers(buffers: Array<ByteBuffer>) = Unit
        }

        // --- video surface (couples the callbacks to the media player) ---
        val videoSurface = CallbackVideoSurface(
            bufferFormatCb,
            renderCb,
            true,                  // attachOnStartOnly
            createVideoSurfaceAdapter(),
        )

        val mediaPlayer = factory.mediaPlayers().newEmbeddedMediaPlayer()
        mediaPlayer.videoSurface().set(videoSurface)
        playerRef.set(mediaPlayer)

        // --- event listener ---
        val listener = createMediaListener(
            tag = "VideoPlayer",
            normalizedUri = normalizedUri,
            onTotalMs = { totalMs = it },
            onCurrentMs = { currentMs = it },
            onErrorMsg = { errorMessage = it },
            onFinished = onFinished,
            onErrorExtra = { onFinished() },
        )
        mediaPlayer.events().addMediaPlayerEventListener(listener)

        try {
            // Using the `:no-audio` VLC option is more reliable than
            // `audio().setMute(true)` because libVLC never initialises the
            // audio pipeline at all — no risk of an audio leak from a
            // startup race when the player is muted.
            if (muted) {
                mediaPlayer.media().play(normalizedUri, ":no-audio")
            } else {
                mediaPlayer.media().play(normalizedUri)
            }
        } catch (t: Throwable) {
            logger.error(t) { "VideoPlayer: media().play($uri) failed" }
            errorMessage = "Could not start playback: ${t.message}"
            onFinished()
        }

        onDispose {
            try {
                mediaPlayer.events().removeMediaPlayerEventListener(listener)
                mediaPlayer.controls().stop()
                mediaPlayer.release()
            } catch (t: Throwable) {
                logger.debug(t) { "VideoPlayer.dispose: cleanup threw" }
            } finally {
                playerRef.set(null)
            }
        }
    }

    PauseEffect(
        paused = paused,
        playerRef = { playerRef.get() },
        tag = "VideoPlayer",
    )

    Box(modifier = modifier.background(Color.Black)) {
        val frame = frameImage
        val err = errorMessage
        when {
            err != null -> Text(
                text = err,
                color = Color.Red,
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
            frame != null -> Image(
                bitmap = frame,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
            else -> Text(
                text = "Loading\u2026",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (totalMs > 0) {
            val progress = (currentMs / totalMs).toFloat().coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Palette.VideoOverlay)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Palette.ProgressTrack),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress)
                            .fillMaxHeight()
                            .background(Palette.AccentGold),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(text = formatMillis(currentMs), color = Color.White, fontSize = 11.sp)
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatMillis(totalMs),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}
