package app.ui.components

import app.i18n.language

import app.state.PlayerView
import app.state.QuestionRole
import app.state.formatReactionTime
import app.ui.theme.Palette
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Card
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The Shared Display's score row: the card shows the player's role in the question, the name marks the Chooser. */
@Composable
internal fun PlayerCards(players: List<PlayerView>) {
    val nameHeight = with(LocalDensity.current) { 44.sp.toDp() }
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        players.forEach { player ->
            val cardBg = Palette.roleBackground(player.role)
            val nameColor = Palette.roleText(player.role)
                ?: if (player.isChooser) Palette.AccentGold else Color.White
            val nameFontWeight = if (player.isChooser) FontWeight.Bold else FontWeight.Normal
            val scoreColor = if (player.role == QuestionRole.Answering) Palette.PlayerAnsweringText else Palette.AccentGold

            Card(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                backgroundColor = cardBg,
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FittedCardText(
                        text = player.name,
                        maxFontSize = 24.sp,
                        color = nameColor,
                        fontWeight = nameFontWeight,
                        modifier = Modifier.fillMaxWidth().height(nameHeight),
                        textAlign = TextAlign.Center,
                    )
                    Text("${player.score}", fontSize = 16.sp, color = scoreColor, fontWeight = FontWeight.Bold)
                    if (player.role == QuestionRole.Ready) Text(language.ready, color = Palette.PlayerAnsweringText, fontWeight = FontWeight.Bold)
                    player.reactionMillis?.let { millis ->
                        Text(formatReactionTime(millis), fontSize = 13.sp, color = nameColor)
                    }
                }
            }
        }
    }
}
