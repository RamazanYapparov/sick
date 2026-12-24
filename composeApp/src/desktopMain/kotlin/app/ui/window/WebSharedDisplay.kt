package app.ui.window

import SharedDisplayApp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import app.state.AudioPlaybackState
import app.state.SharedDisplayView
import app.ui.media.LocalDisplayMedia
import app.ui.media.LocalWebDisplay
import app.ui.media.SharedDisplayMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import java.awt.EventQueue
import java.util.concurrent.Executor

private val edt = Executor(EventQueue::invokeLater).asCoroutineDispatcher()

/** Draw only the room's view, independent of the desktop window's size, visibility and overlap. */
internal fun sharedDisplayFrames(
    media: SharedDisplayMedia,
    audio: AudioPlaybackState,
    view: () -> SharedDisplayView,
): Flow<ByteArray> = flow {
    ImageComposeScene(1280, 720, coroutineContext = edt) {
        CompositionLocalProvider(LocalDisplayMedia provides media, LocalWebDisplay provides true) {
            SharedDisplayApp(view(), audio) { _, _ -> error("Only the local Shared Display drives playback") }
        }
    }.use { scene ->
        var first = true
        while (true) {
            if (first || scene.hasInvalidations()) {
                first = false
                val jpeg = scene.render(System.nanoTime()).use { image ->
                    withContext(Dispatchers.Default) {
                        checkNotNull(image.encodeToData(EncodedImageFormat.JPEG, 90)).use { it.bytes }
                    }
                }
                emit(jpeg)
            }
            // Cap animations and video; a static board needs no rendering or network traffic.
            delay(50)
        }
    }
}.flowOn(edt)
