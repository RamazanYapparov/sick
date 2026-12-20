package app.state

import app.i18n.UiMessage
import app.i18n.language
import app.session.PackRecord
import app.session.ScannedPackInfo
import com.sick.model.GameSettings

/**
 * The snapshot the windows render. The host window reads [host] and [session],
 * the Shared Display only [sharedDisplay].
 */
data class DesktopUiState(
    val host: HostView,
    val sharedDisplay: SharedDisplayView,
    val session: HostSession,
)

/** Settings and session details visible only to the host. */
data class HostSession(
    val serverUrl: String,
    val settings: GameSettings,
    val showGameSettings: Boolean = false,
    val loadedPackPath: String? = null,
    val errorMessage: UiMessage? = null,
    val infoMessage: UiMessage? = null,
    val showPackBrowser: Boolean = false,
    val scannedPacks: List<ScannedPackInfo> = emptyList(),
    val isScanningPacks: Boolean = false,
    /** Played and Finished per [ScannedPackInfo.key]. */
    val packHistory: Map<String, PackRecord> = emptyMap(),
)

/** Reaction Time as seconds with millisecond precision, e.g. `2.340 s`. */
fun formatReactionTime(millis: Long): String =
    "${millis / 1000}${language.text(",", ".")}${(millis % 1000).toString().padStart(3, '0')} ${language.text("с", "s")}"
