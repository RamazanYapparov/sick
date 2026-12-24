package app.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import app.state.QuestionDisplayItem

/** The local Shared Display owns the decoders. Its web mirror only reads what is on screen. */
internal class SharedDisplayMedia {
    val webAudio = WebDisplayAudio()
    val images = mutableStateMapOf<QuestionDisplayItem.Image, ImageBitmap?>()
    var video by mutableStateOf<VideoPresentation?>(null)
}

internal val LocalDisplayMedia = staticCompositionLocalOf<SharedDisplayMedia?> { null }
internal val LocalWebDisplay = staticCompositionLocalOf { false }
