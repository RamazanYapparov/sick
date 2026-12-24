import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.application
import app.i18n.Language
import app.i18n.language
import app.session.DesktopSessionController
import app.ui.media.LocalDisplayMedia
import app.ui.media.VlcSupport
import java.nio.file.Path
import java.util.prefs.Preferences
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

    val preferences = Preferences.userNodeForPackage(Language::class.java)
    val savedLanguage = preferences.get("language", null)
    language = Language.entries.firstOrNull { it.code == savedLanguage } ?: Language.Russian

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
            title = language.text("sick — общий экран", "sick - display"),
        ) {
            CompositionLocalProvider(LocalDisplayMedia provides controller.displayMedia) {
                SharedDisplayApp(
                    uiState.sharedDisplay,
                    controller.audioPlayback,
                    onMediaEnded = controller::mediaEnded,
                )
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = language.text("sick — ведущий", "sick - host"),
        ) {
            MenuBar {
                Menu(language.text("Игра", "Game")) {
                    Item("${language.gameSettings}…", onClick = controller::showGameSettings)
                }
                Menu("Язык / Language") {
                    Language.entries.forEach { option ->
                        RadioButtonItem(option.displayName, selected = language == option, onClick = {
                            controller.changeLanguage(option)
                            preferences.put("language", option.code)
                        })
                    }
                }
            }
            HostApp(controller)
        }
    }
}
