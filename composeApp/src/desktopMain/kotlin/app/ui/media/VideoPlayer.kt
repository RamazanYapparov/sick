package app.ui.media

import app.i18n.language

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import app.ui.theme.Palette
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import kotlin.math.min
import kotlin.math.roundToInt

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
 * [pixels] is owned by the frame until the draw phase has copied it out, and is
 * never written while it is published, so the composable thread can install it
 * into the Skia [Bitmap] it draws without racing the video thread.
 *
 * The frame must not be handed to Compose as a [Bitmap] owned by the video
 * thread: Compose copies the bitmap's pixels on every draw, so a video thread
 * that re-installs or frees those pixels at the same time frees memory the
 * renderer is still reading, which crashes the JVM inside Skia.
 */
private class VideoFrame(val width: Int, val height: Int, val pixels: ByteArray)

/**
 * Recycles the pixel arrays that carry frames from libVLC's video output thread
 * to the composable's thread, so playing a clip does not allocate a
 * frame-sized array per frame.
 *
 * A buffer belongs to the pool only while nobody owns it: the video thread
 * borrows one, and the draw phase returns it once Skia has copied its pixels.
 * Frames the draw phase never sees are not returned and are collected by the
 * GC, which is what happens when the display cannot keep up anyway.
 */
private class FrameBuffers {

    private val idle = ArrayDeque<ByteArray>()

    /** A buffer of at least [size] bytes, from the pool when one is free. */
    @Synchronized
    fun borrow(size: Int): ByteArray {
        val pooled = idle.removeLastOrNull()
        return if (pooled != null && pooled.size >= size) pooled else ByteArray(size)
    }

    /**
     * Returns [buffer] to the pool. The caller must have copied its pixels out:
     * the video thread overwrites it as soon as it is borrowed again.
     */
    @Synchronized
    fun recycle(buffer: ByteArray) {
        if (idle.size < MAX_IDLE) idle.addLast(buffer)
    }

    private companion object {
        /** One frame in flight plus one being installed outlives a single buffer. */
        const val MAX_IDLE = 2
    }
}

/**
 * Both Shared Display scenes draw on the EDT. The first draw installs the new pixels
 * and returns the buffer; the second draw reuses the same bitmap, never the buffer.
 */
internal class VideoPresentation(val uri: String) {
    private val buffers = FrameBuffers()
    private var latest by mutableStateOf<VideoFrame?>(null)
    private var installed: VideoFrame? = null
    private val bitmap = Bitmap()
    private val image = bitmap.asComposeImageBitmap()
    var hasFrame by mutableStateOf(false)
        private set
    var totalMs by mutableStateOf(0.0)
    var currentMs by mutableStateOf(0.0)
    var errorMessage by mutableStateOf<app.i18n.UiMessage?>(null)

    fun publish(pixels: IntArray, width: Int, height: Int) {
        val rgba = buffers.borrow(width * height * 4)
        argbIntsToRgbaBytes(pixels, rgba, width * height)
        latest = VideoFrame(width, height, rgba)
        if (!hasFrame) hasFrame = true
    }

    fun currentImage(): androidx.compose.ui.graphics.ImageBitmap? {
        val frame = latest ?: return null
        if (installed !== frame) {
            installed = frame
            installFrame(bitmap, frame, buffers)
        }
        return image
    }
}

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
 * Copies [frame]'s pixels into [bitmap] and hands its buffer back to [buffers].
 *
 * Must only run on the composable's thread: this is the only place that writes
 * the bitmap Compose draws.
 */
private fun installFrame(bitmap: Bitmap, frame: VideoFrame, buffers: FrameBuffers) {
    try {
        val info = ImageInfo(frame.width, frame.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE)
        if (!bitmap.installPixels(info, frame.pixels, frame.width * 4)) {
            logger.debug { "VideoPlayer: could not install ${frame.width}x${frame.height} frame" }
        }
    } finally {
        buffers.recycle(frame.pixels)
    }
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
    val normalizedUri = remember(uri) { normalizeMediaUri(uri) }
    val media = LocalDisplayMedia.current
    if (LocalWebDisplay.current) {
        val video = checkNotNull(media).video
        if (video?.uri == normalizedUri) video.Surface(modifier)
        return
    }
    val playerRef = remember { AtomicReference<EmbeddedMediaPlayer?>(null) }
    val video = remember(normalizedUri) { VideoPresentation(normalizedUri) }
    // A finished slot stays on screen. A new listener must not restart its soundtrack.
    var finished by remember(normalizedUri) { mutableStateOf(false) }

    DisposableEffect(normalizedUri) {
        media?.video = video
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

                    video.publish(pixels, w, h)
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

        fun finish() {
            finished = true
            onFinished()
        }
        val listener = createMediaListener(
            tag = "VideoPlayer",
            normalizedUri = normalizedUri,
            onTotalMs = { video.totalMs = it },
            onCurrentMs = { video.currentMs = it },
            onErrorMsg = { video.errorMessage = it },
            onFinished = ::finish,
            onErrorExtra = { finish() },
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
            video.errorMessage = app.i18n.UiMessage("Не удалось запустить видео", "Could not start video playback")
            finish()
        }

        onDispose {
            if (media?.video === video) media.video = null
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

    if (!finished) media?.webAudio?.Relay(normalizedUri, paused, playerRef)
    video.Surface(modifier)
}

@Composable
private fun VideoPresentation.Surface(modifier: Modifier) {
    Box(
        modifier = modifier
            .background(Color.Black)
            // The frame is read and installed in the draw phase: a new frame
            // repaints this node and leaves composition alone.
            .drawBehind {
                if (errorMessage != null) return@drawBehind
                val frameImage = currentImage() ?: return@drawBehind
                val width = frameImage.width
                val height = frameImage.height
                if (width <= 0 || height <= 0 || size.width <= 0f || size.height <= 0f) {
                    return@drawBehind
                }
                // ContentScale.Fit: the whole frame, centred in the panel.
                val scale = min(size.width / width, size.height / height)
                val dstWidth = (width * scale).roundToInt()
                val dstHeight = (height * scale).roundToInt()
                if (dstWidth <= 0 || dstHeight <= 0) return@drawBehind
                drawImage(
                    image = frameImage,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(width, height),
                    dstOffset = IntOffset(
                        ((size.width - dstWidth) / 2f).roundToInt(),
                        ((size.height - dstHeight) / 2f).roundToInt(),
                    ),
                    dstSize = IntSize(dstWidth, dstHeight),
                    filterQuality = FilterQuality.Low,
                )
            },
    ) {
        val err = errorMessage
        when {
            err != null -> Text(
                text = err.text,
                color = Color.Red,
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
            !hasFrame -> Text(
                text = language.text("Загрузка…", "Loading…"),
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
