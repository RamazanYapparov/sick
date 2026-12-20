package app.ui.window

import com.sick.model.GameSettings
import com.sick.model.GameTimerSetting.ANNOUNCEMENT
import com.sick.model.GameTimerSetting.QUESTION
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class GameSettingsDraftTest {
    @Test fun `blank and invalid timer edits block apply but zero is valid for a delay`() {
        val initial = GameSettings(timers = mapOf(QUESTION to 75))
        val draft = GameSettingsDraft(initial)
        for (value in listOf("", "0", "601", "9999999999999")) {
            draft.edit(QUESTION, value)
            assertEquals(QUESTION, draft.invalidTimer)
        }
        draft.edit(QUESTION, "600")
        draft.edit(ANNOUNCEMENT, "61")
        assertEquals(ANNOUNCEMENT, draft.invalidTimer)
        draft.edit(ANNOUNCEMENT, "0")
        assertNull(draft.invalidTimer)
        val applied = draft.settings()
        assertEquals(600, applied[QUESTION])
        assertEquals(0, applied[ANNOUNCEMENT])
        assertEquals(75, initial[QUESTION])
    }

    @Test fun `restricting participation clears everyone's turn even when participation is restored`() {
        val draft = GameSettingsDraft(GameSettings(everyoneChooses = true))
        draft.everyonePlays(false)
        assertFalse(draft.settings().everyoneChooses)
        draft.playAllThemes(true)
        draft.everyonePlays(true)
        assertFalse(draft.settings().everyoneChooses)
        draft.edit(QUESTION, "")
        draft.defaults()
        assertNull(draft.invalidTimer)
        assertEquals(GameSettings(), draft.settings())
    }
}
