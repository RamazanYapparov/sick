@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.ui.window

import app.i18n.language

import app.i18n.phaseLabel
import app.ui.components.AnswerFeedbackOverlay
import app.ui.components.QuestionBoard
import app.ui.components.SectionCard
import app.ui.components.PlayerEditorRow
import app.ui.components.PhaseControls
import app.ui.components.HostAnswerCard
import app.ui.theme.LocalPanelSizes
import app.ui.theme.PanelSizes
import app.ui.theme.Palette
import app.session.DesktopSessionController
import app.state.HostControls
import app.state.HostSession
import app.state.HostView
import app.state.Panel
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun SessionLink(label: String, url: String) {
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label: $url", Modifier.weight(1f, fill = false))
        IconButton(onClick = { clipboard.setText(AnnotatedString(url)) }) {
            Icon(Icons.Default.ContentCopy, contentDescription = language.text("Скопировать ссылку", "Copy URL") + ": $label",
                modifier = Modifier.padding(4.dp))
        }
    }
}

@Composable
internal fun HostWindowContent(controller: DesktopSessionController, view: HostView, session: HostSession) {
    val scoreDrafts = remember { mutableStateMapOf<String, String>() }
    val inLobby = view.controls is HostControls.Lobby

    Surface(color = MaterialTheme.colors.background) {
        Row(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Question board at the top so it's immediately visible
                view.board?.let { board ->
                    SectionCard(language.text("Табло вопросов", "Question Board")) {
                        QuestionBoard(
                            board = board,
                            onQuestionClick = controller::selectQuestion,
                            onShowCompletedToggle = controller::toggleShowCompleted,
                        )
                    }
                }

                // Host answer right below the question board
                if (view.panel !is Panel.Auction) HostAnswerCard(view.answerSummary, view.answerImages)

                PhaseControls(controls = view.controls, controller = controller)

                SectionCard(language.text("Игроки", "Players")) {
                    if (view.players.isEmpty()) {
                        Text(language.text("Пока нет игроков. Для подключения откройте ссылку на телефоне.",
                            "No players yet. Players join via the buzzer URL."))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            view.players.forEach { player -> key(player.id) {
                                val scoreKey = player.id.toString()
                                val scoreValue = scoreDrafts.getOrPut(scoreKey) { "100" }
                                PlayerEditorRow(
                                    player = player,
                                    scoreDelta = scoreValue,
                                    onScoreChange = { scoreDrafts[scoreKey] = it },
                                    onAdjustScore = { controller.adjustScore(player.id, it) },
                                    canRemove = view.canRemovePlayers,
                                    onRemove = { controller.removePlayer(player.id) },
                                )
                            } }
                        }
                    }
                }

                SectionCard(language.text("Игра", "Session")) {
                    Text("${language.text("Пакет", "Pack")}: ${view.packName}", fontWeight = FontWeight.Bold)
                    if (session.loadedPackPath != null) {
                        Text(session.loadedPackPath, fontSize = 12.sp, color = Palette.SecondaryText)
                    }
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = controller::showPackBrowser) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                            Text(language.text("Пакеты", "Browse Packs"))
                        }
                        Button(onClick = controller::loadPackFromDialog) {
                            Text(language.text("Открыть файл…", "Open File..."))
                        }
                        Button(onClick = controller::resetGame) {
                            Text(language.text("Создать игру", "Create Game"))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("${language.text("Этап", "Phase")}: ${language.phaseLabel(view.phase, session.settings.playAllThemes)}")
                    SessionLink(language.text("Для игроков", "Buzzer page"), session.serverUrl)
                    SessionLink(language.text("Общий экран", "Shared Display"), "${session.serverUrl}/display")
                    session.infoMessage?.let { Text(it.text, color = Palette.Success) }
                    session.errorMessage?.let { Text(it.text, color = Palette.Error) }
                }
            }

            Box(Modifier.weight(1f).fillMaxHeight()) {
                CompositionLocalProvider(LocalPanelSizes provides PanelSizes.Host) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(view.panelTitle, Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            if (inLobby) {
                                Button(onClick = controller::showGameSettings) { Text(language.gameSettings) }
                            }
                        }
                        Box(
                            modifier = Modifier.fillMaxSize()
                                .border(1.dp, Palette.BorderColor, RoundedCornerShape(20.dp))
                                .background(Palette.PanelBackground, RoundedCornerShape(20.dp))
                                .padding(12.dp),
                        ) {
                            PanelContent(view.panel, controller.audioPlayback, controller::mediaEnded)
                        }
                    }
                    view.feedback?.let { AnswerFeedbackOverlay(it) }
                }
            }
        }
    }

    if (session.showGameSettings) {
        GameSettingsDialog(
            settings = session.settings,
            editable = inLobby,
            onDismiss = controller::hideGameSettings,
            onApply = controller::applyGameSettings,
        )
    }

    // Pack browser dialog
    if (session.showPackBrowser) {
        PackBrowserDialog(
            scannedPacks = session.scannedPacks,
            packHistory = session.packHistory,
            canMoveToTrash = controller.canMoveToTrash,
            isScanning = session.isScanningPacks,
            onDismiss = controller::hidePackBrowser,
            onRefresh = controller::refreshLocalPacks,
            onBrowseFiles = {
                controller.hidePackBrowser()
                controller.loadPackFromDialog()
            },
            onChoosePack = controller::chooseLocalPack,
            onDeletePack = controller::deletePack,
        )
    }
}
