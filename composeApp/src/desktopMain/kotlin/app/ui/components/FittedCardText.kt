package app.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.LocalTextStyle
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Composable
internal fun FittedCardText(
    text: String,
    maxFontSize: TextUnit,
    color: Color,
    fontWeight: FontWeight,
    modifier: Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(
        fontWeight = fontWeight,
        color = color,
        textAlign = textAlign,
        lineHeight = 1.15.em,
        letterSpacing = 0.sp,
    )
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val fontSize = remember(text, maxFontSize, style, measurer, constraints) {
            // Measure the full wrapped text before applying the card's height limit.
            val widthLimit = Constraints(maxWidth = constraints.maxWidth)
            val largest = maxFontSize.value.toInt().coerceAtLeast(8)
            val size = (largest downTo 8).firstOrNull { size ->
                val layout = measurer.measure(text, style.copy(fontSize = size.sp), constraints = widthLimit)
                layout.size.height <= constraints.maxHeight && !layout.didOverflowWidth
            }
            (size ?: 8).sp
        }
        Text(text, modifier = Modifier.fillMaxWidth(), style = style, fontSize = fontSize, overflow = TextOverflow.Ellipsis)
    }
}
