package app.ui.media

import app.i18n.language

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import app.state.AudioPlaybackState
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette
import androidx.compose.ui.unit.dp
import io.github.oshai.kotlinlogging.KotlinLogging
import uk.co.caprica.vlcj.player.base.MediaPlayer
import java.util.concurrent.atomic.AtomicReference

private val logger = KotlinLogging.logger {}

private fun formatMillis(ms: Double): String {
    val total = (ms / 1000).toInt()
    val min = total / 60
    val sec = total % 60
    return "$min:${sec.toString().padStart(2, '0')}"
}

/**
 * Plays [uri] and publishes its progress into [playback].
 *
 * Must only be used on the shared display window: this is the single real
 * audio player. The host window shows [AudioProgress] instead.
 */
@Composable
fun AudioPlayer(
    uri: String,
    playback: AudioPlaybackState,
    modifier: Modifier = Modifier,
    paused: Boolean = false,
    onFinished: () -> Unit = {},
) {
    val normalizedUri = remember(uri) { normalizeMediaUri(uri) }

    val playerRef = remember { AtomicReference<MediaPlayer?>(null) }

    DisposableEffect(normalizedUri) {
        playback.start(normalizedUri)
        val factory = VlcSupport.get()
        // Use non-embedded MediaPlayer for audio-only playback
        val mediaPlayer = factory.mediaPlayers().newMediaPlayer()
        playerRef.set(mediaPlayer)

        // --- event listener ---
        val listener = createMediaListener(
            tag = "AudioPlayer",
            normalizedUri = normalizedUri,
            onTotalMs = playback::updateTotal,
            onCurrentMs = playback::updateCurrent,
            onErrorMsg = playback::fail,
            onFinished = { playback.finish(); onFinished() },
            onErrorExtra = { onFinished() },
        )
        mediaPlayer.events().addMediaPlayerEventListener(listener)

        try {
            mediaPlayer.media().play(normalizedUri)
        } catch (t: Throwable) {
            logger.error(t) { "AudioPlayer: media().play($uri) failed" }
            playback.fail(app.i18n.UiMessage("Не удалось запустить аудио", "Could not start audio playback"))
            onFinished()
        }

        onDispose {
            try {
                mediaPlayer.events().removeMediaPlayerEventListener(listener)
                mediaPlayer.controls().stop()
                mediaPlayer.release()
            } catch (t: Throwable) {
                logger.debug(t) { "AudioPlayer.dispose: cleanup threw" }
            } finally {
                playerRef.set(null)
                playback.release(normalizedUri)
            }
        }
    }

    PauseEffect(
        paused = paused,
        playerRef = { playerRef.get() },
        tag = "AudioPlayer",
    )

    if (playback.playing) LocalDisplayMedia.current?.webAudio?.Relay(normalizedUri, paused, playerRef)

    // Before the effect above publishes `start`, the clip is about to play.
    AudioProgressBar(normalizedUri, playback, idleLabel = playingLabel, modifier)
}

/**
 * Read-only progress bar for [uri]. Plays nothing: it mirrors [playback],
 * which is driven by the [AudioPlayer] on the shared display window.
 */
@Composable
fun AudioProgress(
    uri: String,
    playback: AudioPlaybackState,
    modifier: Modifier = Modifier,
) {
    val normalizedUri = remember(uri) { normalizeMediaUri(uri) }
    AudioProgressBar(normalizedUri, playback, idleLabel = language.text("\u266B  Ожидание общего экрана…", "\u266B  Waiting for the Shared Display..."), modifier)
}

private val playingLabel get() = language.text("\u266B  Идёт воспроизведение…", "\u266B  Playing audio...")

/** [idleLabel] is shown while [playback] does not (yet) belong to [normalizedUri]. */
@Composable
private fun AudioProgressBar(
    normalizedUri: String,
    playback: AudioPlaybackState,
    idleLabel: String,
    modifier: Modifier,
) {
    val active = playback.uri == normalizedUri
    val errorMessage = if (active) playback.errorMessage else null
    val currentMs = if (active) playback.currentMs else 0.0
    val totalMs = if (active) playback.totalMs else 0.0

    val sizes = LocalPanelSizes.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(sizes.audioBarHeight)
            .background(Palette.MediaBg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = sizes.audioPaddingH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val label = when {
                errorMessage != null -> errorMessage.text
                !active -> idleLabel
                playback.playing -> playingLabel
                else -> language.text("\u266B  Завершено", "\u266B  Done")
            }
            Text(
                text = label,
                fontSize = sizes.audioLabel,
                fontWeight = FontWeight.Medium,
                color = if (errorMessage != null) Color.Red else Palette.AccentGold,
            )
            if (totalMs > 0) {
                Text(
                    text = "${formatMillis(currentMs)} / ${formatMillis(totalMs)}",
                    fontSize = sizes.audioTime,
                    color = Palette.AccentGold.copy(alpha = 0.7f),
                )
            }
        }
        val progressValue = if (totalMs > 0) {
            (currentMs / totalMs).toFloat().coerceIn(0f, 1f)
        } else 0f
        Box(
            modifier = Modifier.fillMaxWidth().height(4.dp).background(Palette.MediaTrack),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(progressValue).fillMaxHeight()
                    .background(Palette.AccentGold),
            )
        }
    }
}
