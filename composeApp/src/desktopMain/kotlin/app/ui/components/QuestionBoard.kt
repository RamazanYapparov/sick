package app.ui.components

import app.i18n.language

import app.ui.theme.Palette
import app.state.BoardView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Card
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.UUID

/** The host’s interactive question board. */
@Composable
internal fun QuestionBoard(
    board: BoardView,
    onQuestionClick: (UUID) -> Unit,
    onShowCompletedToggle: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (board.hasCompletedThemes) {
            Button(
                onClick = onShowCompletedToggle,
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = Palette.QuestionButtonColor,
                    contentColor = Color.White,
                ),
            ) {
                Text(if (board.showCompleted) language.text("Скрыть сыгранные темы", "Hide completed")
                    else language.text("Показать сыгранные темы", "Show completed"))
            }
        }
        board.themes.forEach { theme ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = Palette.ThemeCardBg,
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(
                        theme.name,
                        fontWeight = FontWeight.Bold,
                        color = Palette.ThemeNameColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        theme.questions.forEach { question ->
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = { onQuestionClick(question.id) },
                                enabled = !question.played,
                                colors = ButtonDefaults.buttonColors(
                                    backgroundColor = Palette.AccentBlue,
                                    contentColor = Color.White,
                                    disabledBackgroundColor = Palette.QuestionButtonDisabled,
                                ),
                            ) {
                                Text(question.price.toString())
                            }
                        }
                    }
                }
            }
        }
    }
}
