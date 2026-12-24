package app.ui.window

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import app.state.AudioPlaybackState
import app.state.Panel
import app.state.QuestionDisplayItem
import app.state.SharedDisplayView
import app.state.ShownItem
import app.ui.media.SharedDisplayMedia
import com.sick.model.Answer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull

class WebSharedDisplayTest {
    @Test fun `viewers cannot distinguish option keys until the live reveal`() = runBlocking {
        fun question(firstCorrect: Boolean) = Panel.Question(
            theme = "Animals", price = 100,
            items = listOf(ShownItem(QuestionDisplayItem.Text("Which one?"))),
            options = listOf(Answer.Select.Option("A", "Cat", firstCorrect), Answer.Select.Option("B", "Dog", !firstCorrect)),
            revealCorrectOption = false, rejectedOptionId = null, timer = null,
            ownsSound = true, fitsText = true, winner = null,
        )
        val panel = mutableStateOf(question(true))
        val frames = sharedDisplayFrames(SharedDisplayMedia(), AudioPlaybackState()) {
            SharedDisplayView("Round", panel.value, emptyList(), null, null)
        }
        withTimeout(10_000) {
            val firstKey = frames.first()
            panel.value = question(false)
            val live = frames.produceIn(this)
            try {
                assertContentEquals(firstKey, live.receive())
                panel.value = panel.value.copy(revealCorrectOption = true)
                Snapshot.sendApplyNotifications()
                var revealed = live.receive()
                while (revealed.contentEquals(firstKey)) revealed = live.receive()
                assertNotNull(ImageIO.read(revealed.inputStream()))
            } finally {
                live.cancel()
            }
        }
        Unit
    }
}
