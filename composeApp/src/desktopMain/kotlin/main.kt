import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.application
import app.session.DesktopSessionController
import app.ui.media.VlcSupport
import java.nio.file.Path
import kotlin.io.path.isDirectory

fun main(args: Array<String>) {
    val macOS = System.getProperty("os.name").startsWith("Mac")
    if (macOS && System.getProperty("jpackage.app-path") != null) {
        // Finder can start the app with a read-only working directory.
        val logs = Path.of(System.getProperty("user.home"), "Library", "Logs", "sick")
        System.setProperty("sick.log.dir", logs.toString())
    }

    // vlcj searches for plugins in ../plugins on macOS and ./plugins on Windows.
    val bundledVlc = System.getProperty("compose.application.resources.dir")
        ?.let { Path.of(it, "vlc") }
        ?.let { if (macOS) it.resolve("lib") else it }
        ?.takeIf { it.isDirectory() }
    VlcSupport.initialize(bundledVlc)

    application {
        val scope = rememberCoroutineScope()
        val controller = remember { DesktopSessionController(scope, startupArgs = args) }

        DisposableEffect(controller) {
            onDispose {
                controller.dispose()
                VlcSupport.shutdown()
            }
        }

        val uiState = controller.uiState

        // The Shared Display stays open for the whole session: only its Audio Player
        // reports the end of audio, so closing it would stall every Media Hold.
        val displayState = rememberWindowState()
        Window(
            onCloseRequest = { displayState.isMinimized = true },
            state = displayState,
            title = "sick - display",
        ) {
            SharedDisplayApp(
                uiState.sharedDisplay,
                controller.audioPlayback,
                onMediaEnded = controller::mediaEnded,
            )
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = "sick - host",
        ) {
            MenuBar {
                Menu("Game") {
                    Item("Game Settings...", onClick = controller::showGameSettings)
                }
            }
            HostApp(controller)
        }
    }
}
