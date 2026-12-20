package app.ui.window

import app.i18n.language

import app.state.Panel
import app.state.Standing
import app.state.formatReactionTime
import app.ui.components.FittedCardText
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FinalStandingsPanel(panel: Panel.FinalStandings) {
    val sizes = LocalPanelSizes.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 560.dp
        val font = minOf(sizes.body.value, maxWidth.value / (if (compact) 24 else 44)).sp
        val gap = minOf(sizes.gap, maxHeight / (panel.rows.size.coerceAtLeast(1) * 6))
        // Compact cards use a second line for the labels and values of the statistics.
        val available = if (compact) {
            maxHeight / panel.rows.size.coerceAtLeast(1) / 2 - gap
        } else {
            maxHeight / (panel.rows.size + 0.5f) - gap
        }
        val height = available.coerceIn(font.value.dp * 2, font.value.dp * 4)
        Column {
            if (!compact) StandingsLine(null, height / 2, font, compact = false)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(gap)) {
                items(panel.rows) { row ->
                    val background = if (row.isWinner) Palette.AccentGold else Palette.DarkSurface
                    Column(Modifier.fillMaxWidth().background(background, RoundedCornerShape(sizes.corner / 2))) {
                        StandingsLine(row, height, font, compact)
                        if (compact) {
                            Row(Modifier.padding(horizontal = gap)) { Statistics(null, font, height / 2, row.isWinner) }
                            Row(Modifier.padding(horizontal = gap).padding(bottom = gap)) {
                                Statistics(row, font, height / 2, row.isWinner)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A null row supplies the column headings with the same widths as the results. */
@Composable
private fun StandingsLine(row: Standing?, height: Dp, font: TextUnit, compact: Boolean) {
    val winner = row?.isWinner == true
    val color = when {
        winner -> Palette.ThemeBackground
        row == null -> Palette.InfoText
        else -> Palette.ThemeOnSurface
    }
    val size = (font.value * if (row == null) 0.8f else 1.25f).sp
    val gap = LocalPanelSizes.current.gap
    Row(
        Modifier.fillMaxWidth().padding(horizontal = gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FittedCardText(
            row?.rank?.toString() ?: "#", size, color, FontWeight.Bold,
            Modifier.weight(0.65f).height(height), TextAlign.Center,
        )
        Row(Modifier.weight(3f).padding(horizontal = gap), verticalAlignment = Alignment.CenterVertically) {
            if (winner) {
                Icon(
                    Icons.Default.EmojiEvents, language.text("Победитель", "Winner"), tint = color,
                    modifier = Modifier.padding(end = gap / 2).size(size.value.dp * 1.25f),
                )
            }
            FittedCardText(row?.name ?: language.text("Игрок", "Player"), size, color, FontWeight.Bold, Modifier.weight(1f).height(height))
        }
        FittedCardText(
            row?.score?.toString() ?: language.text("Счёт", "Score"), size,
            if (row != null && !winner) Palette.AccentGold else color, FontWeight.Bold,
            Modifier.weight(1.5f).height(height).padding(end = gap), TextAlign.End,
        )
        if (!compact) Statistics(row, font, height, winner)
    }
}

@Composable
private fun RowScope.Statistics(row: Standing?, font: TextUnit, height: Dp, winner: Boolean) {
    val color = when {
        winner -> Palette.ThemeBackground
        row == null -> Palette.InfoText
        else -> Palette.SubtleText
    }
    @Composable
    fun cell(label: String, value: String?, weight: Float = 1f) {
        FittedCardText(
            text = if (row == null) label else value ?: "—",
            maxFontSize = if (row == null) (font.value * 0.8f).sp else font,
            color = color,
            fontWeight = if (row == null) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(weight).height(height),
            textAlign = TextAlign.Center,
        )
    }

    val stats = row?.stats
    cell(language.correct, stats?.correct?.toString())
    cell(language.wrong, stats?.wrong?.toString())
    cell(language.text("Пропуски", "Skips"), stats?.skipVotes?.toString())
    cell(language.text("Точность", "Accuracy"), stats?.accuracyPercent?.let { "$it%" }, 1.3f)
    cell(language.text("Ср. реакция", "Avg. reaction"), stats?.averageReactionMillis?.let(::formatReactionTime), 1.8f)
}
