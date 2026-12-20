package app.session

import app.i18n.Language
import com.sick.state.GamePhase
import kotlinx.coroutines.test.runTest
import java.awt.EventQueue
import java.net.ServerSocket
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class StartupPackTest {
    @Test fun `startup opens a Pack in the lobby and a bad path still allows manual loading`() = runTest {
        val directory = Files.createTempDirectory("sick-startup")
        val pack = directory.resolve("Пятничная игра.siq")
        try {
            ZipOutputStream(Files.newOutputStream(pack)).use { zip ->
                zip.putNextEntry(ZipEntry("content.xml"))
                zip.write("""<package name="Friday" version="5"><rounds><round name="R"><themes>
                    <theme name="T"><questions><question price="100">
                    <params><param name="question" type="content"><item>Q</item></param></params>
                    <right><answer>A</answer></right></question></questions></theme>
                    </themes></round></rounds></package>""".toByteArray())
            }
            val history = PackHistory(directory.resolve("history.json"))
            fun launch(vararg args: String, check: DesktopSessionController.() -> Unit) {
                val port = ServerSocket(0).use { it.localPort }
                EventQueue.invokeAndWait {
                    val controller = DesktopSessionController(backgroundScope, port, history, arrayOf(*args))
                    try {
                        controller.check()
                        assertEquals(GamePhase.Lobby, controller.uiState.host.phase)
                        assertTrue(controller.uiState.session.packHistory.isEmpty())
                    } finally {
                        controller.dispose()
                    }
                }
            }
            launch {
                assertNull(uiState.session.loadedPackPath)
                assertNull(uiState.session.errorMessage)
            }
            launch(pack.toString()) {
                assertEquals(pack.toString(), uiState.session.loadedPackPath)
                assertEquals("Текущий вопрос", uiState.host.panelTitle)
                assertEquals("Раунд 1 / 1", uiState.sharedDisplay.header)
                assertEquals("Загружен пакет: Friday", uiState.session.infoMessage?.text)
                try {
                    changeLanguage(Language.English)
                    assertEquals("Current Question", uiState.host.panelTitle)
                    assertEquals("Round 1 / 1", uiState.sharedDisplay.header)
                    assertEquals("Loaded pack: Friday", uiState.session.infoMessage?.text)
                    assertEquals("Friday", uiState.host.packName)
                } finally {
                    changeLanguage(Language.Russian)
                }
                assertEquals("Раунд 1 / 1", uiState.sharedDisplay.header)
                assertEquals("Friday", uiState.host.packName)
                assertNull(uiState.session.errorMessage)
            }
            launch(directory.resolve("missing.siq").toString()) {
                assertNull(uiState.session.loadedPackPath)
                assertNotNull(uiState.session.errorMessage)
                chooseLocalPack(pack)
                assertEquals("Friday", uiState.host.packName)
                assertNull(uiState.session.errorMessage)
            }
            launch("two", "paths") {
                assertNotNull(uiState.session.errorMessage)
                assertNull(uiState.session.loadedPackPath)
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
