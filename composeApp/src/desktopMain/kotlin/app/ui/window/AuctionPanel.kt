package app.ui.window

import app.i18n.language

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Card
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.state.Panel
import app.ui.components.FittedCardText
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette
import com.sick.model.AuctionStage

@Composable
internal fun AuctionPanel(panel: Panel.Auction) {
    val sizes = LocalPanelSizes.current
    val winner = panel.stage == AuctionStage.WINNER
    Card(Modifier.fillMaxSize(), shape = RoundedCornerShape(sizes.corner), backgroundColor = Palette.DarkSurface) {
        Column(
            Modifier.fillMaxSize().padding(sizes.padding),
            verticalArrangement = Arrangement.spacedBy(sizes.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (winner) language.text("ПОБЕДИТЕЛЬ АУКЦИОНА", "AUCTION WINNER")
                    else "${language.text("АУКЦИОН", "AUCTION")} · ${panel.theme}", Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = Palette.AccentGold, fontSize = sizes.title, fontWeight = FontWeight.Bold,
                )
                TimerText(panel.timer)
            }
            val headline = when (panel.stage) {
                AuctionStage.WINNER -> checkNotNull(panel.leader)
                AuctionStage.TIE -> language.text("Счёт равный · Ход определяет ведущий", "Tied scores · Host chooses next")
                else -> "${panel.bidder} ${language.text("делает ставку", "to bid")}"
            }
            FittedCardText(
                headline, sizes.timer * 1.25f, Color.White, FontWeight.Bold,
                Modifier.weight(1f).fillMaxWidth(), textAlign = TextAlign.Center,
            )
            val amount = if (panel.allIn) "${panel.bid} · ${language.allIn}" else panel.bid.toString()
            val standing = when {
                winner -> "${language.winningBid} · $amount"
                panel.bid == null -> "${language.text("Начальная ставка", "Opening bid")} · ${panel.price}"
                else -> "${language.text("Лидирует", "Leading")} · ${panel.leader} · $amount"
            }
            Text(
                standing, fontSize = sizes.title, color = Palette.AccentGold,
                textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
            )
            if (winner || panel.history.isEmpty()) {
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(panel.history) { entry ->
                        Row(
                            Modifier.fillMaxWidth().background(Palette.SelectRowBg, RoundedCornerShape(8.dp))
                                .padding(horizontal = sizes.padding, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(sizes.gap),
                        ) {
                            Text(
                                entry.player, Modifier.weight(1f), fontSize = sizes.body, color = Palette.SubtleText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when {
                                    entry.amount == null -> language.pass
                                    entry.allIn -> "${language.allIn} · ${entry.amount}"
                                    else -> entry.amount.toString()
                                },
                                fontSize = sizes.body, color = Color.White, fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}
