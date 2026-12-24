package app.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import com.sun.jna.Pointer
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import uk.co.caprica.vlcj.binding.lib.LibVlc.libvlc_clock
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.callback.AudioCallbackAdapter
import java.util.concurrent.atomic.AtomicReference

/** Live stereo S16LE at 48 kHz. An empty packet discards scheduled sound on pause or clip change. */
internal class WebDisplayAudio {
    val packets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // VLC callbacks replace the normal speaker output. Use one audio-only decoder for all listeners
    // so browsers can join mid-clip without restarting the room's player or driving Media Hold.
    @Composable
    fun Relay(uri: String, paused: Boolean, localPlayer: AtomicReference<out MediaPlayer?>) {
        val listeners by packets.subscriptionCount.collectAsState()
        if (paused || listeners == 0) return
        val scope = rememberCoroutineScope()
        DisposableEffect(uri, localPlayer) {
            val source = checkNotNull(localPlayer.get())
            // The caller tracks completion. VLC can still report STOPPED just after play().
            val position = source.status().time().coerceAtLeast(0)
            val decoder = VlcSupport.get().mediaPlayers().newMediaPlayer()
            val blocks = Channel<Block>(64, BufferOverflow.DROP_OLDEST)
            decoder.audio().callback("S16L", 48_000, 2, object : AudioCallbackAdapter() {
                override fun play(mediaPlayer: MediaPlayer, samples: Pointer, sampleCount: Int, pts: Long) {
                    // The pointer belongs to libVLC only for the duration of this callback.
                    blocks.trySend(Block(pts, samples.getByteArray(0, sampleCount * 4)))
                }
            })
            val sender = scope.launch {
                for (block in blocks) {
                    // VLC decodes ahead. Do not send future audio to spectators before its presentation time.
                    delay((block.pts - libvlc_clock()) / 1_000)
                    packets.tryEmit(block.bytes)
                }
            }
            decoder.media().play(uri, ":no-video", ":start-time=${position / 1000.0}")
            onDispose {
                sender.cancel()
                blocks.cancel()
                packets.tryEmit(ByteArray(0))
                decoder.controls().stop()
                decoder.release()
            }
        }
    }

    private class Block(val pts: Long, val bytes: ByteArray)
}
