package app.ui.window

import app.i18n.language

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Card
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.state.Panel
import app.ui.components.FittedCardText
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette

@Composable
private fun FinalCard(content: @Composable ColumnScope.() -> Unit) {
    val sizes = LocalPanelSizes.current
    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(sizes.corner), backgroundColor = Palette.DarkSurface) {
        Column(
            Modifier.fillMaxSize().padding(sizes.padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(sizes.gap, Alignment.CenterVertically),
            content = content,
        )
    }
}

@Composable
internal fun FinalSetupPanel(panel: Panel.FinalSetup) = FinalCard {
    val sizes = LocalPanelSizes.current
    Text(panel.heading, fontSize = sizes.title, fontWeight = FontWeight.Bold, color = Palette.AccentGold,
        textAlign = TextAlign.Center)
    panel.timer?.let { TimerText(it) }
    if (panel.themes.size == 1) {
        Text(panel.themes.single(), fontSize = sizes.timer, fontWeight = FontWeight.Bold, color = Color.White,
            textAlign = TextAlign.Center)
    } else if (panel.themes.isNotEmpty()) {
        val columns = if (panel.themes.size > 5) 2 else 1
        panel.themes.chunked(columns).forEach { themes ->
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(sizes.gap)) {
                themes.forEach { theme ->
                    FittedCardText(
                        theme, sizes.title * 1.2f, Color.White, FontWeight.Bold,
                        Modifier.weight(1f).fillMaxHeight()
                            .background(Palette.SelectRowBg, RoundedCornerShape(sizes.corner))
                            .padding(horizontal = sizes.padding),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
internal fun FinalReviewPanel(panel: Panel.FinalReview) = FinalCard {
    val sizes = LocalPanelSizes.current
    Text(panel.player, fontSize = sizes.timer, fontWeight = FontWeight.Bold, color = Palette.AccentGold,
        textAlign = TextAlign.Center)
    panel.image?.let {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            ShownImage(it, sizes.body)
        }
    }
    panel.answer?.let {
        Text(
            it, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            fontSize = sizes.title, color = Color.White, textAlign = TextAlign.Center,
        )
    }
    panel.stake?.let { Text("${panel.baseLabel}  $it", color = Palette.InfoText, fontSize = sizes.title) }
    panel.scoreChange?.let { delta ->
        val correct = delta > 0
        val label = panel.outcomeLabel ?: if (correct) language.correct else language.wrong
        val signedDelta = if (delta >= 0) "+$delta" else delta.toString()
        Text(
            "$label  $signedDelta",
            fontSize = sizes.timer, fontWeight = FontWeight.Bold,
            color = if (correct) Palette.PlayerAnsweringText else Palette.TimerColor,
        )
    }
}
