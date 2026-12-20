package app.ui.components

import app.i18n.language

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.ui.theme.Palette
import kotlinx.coroutines.delay

@Composable
internal fun ChooserOverlay(name: String) {
    val progress = remember { Animatable(0f) }
    var finished by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(400, easing = LinearOutSlowInEasing))
        delay(2_000)
        progress.animateTo(0f, tween(300, easing = FastOutLinearInEasing))
        finished = true
    }
    if (finished) return

    val edge = Color.Black.copy(alpha = 0.2f)
    val center = Palette.ThemeBackground.copy(alpha = 0.9f)
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
            .graphicsLayer { alpha = progress.value }
            .background(Brush.verticalGradient(0f to edge, 0.4f to center, 0.6f to center, 1f to edge)),
        contentAlignment = Alignment.Center,
    ) {
        val nameSize = minOf(maxWidth * 0.16f, maxHeight * 0.2f)
        Column(
            modifier = Modifier.fillMaxWidth(0.9f).graphicsLayer {
                scaleX = 0.87f + 0.13f * progress.value
                scaleY = scaleX
                translationY = size.height * 0.12f * (1f - progress.value)
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(0.5f),
                horizontalArrangement = Arrangement.spacedBy(nameSize * 0.12f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val line = Modifier.weight(1f).height(1.dp)
                Spacer(line.background(Brush.horizontalGradient(listOf(Color.Transparent, Palette.AccentGold))))
                Text(
                    language.text("ВЫБИРАЕТ ВОПРОС", "CHOOSER"),
                    color = Palette.ThemeOnBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = (nameSize.value * 0.16f).sp,
                    letterSpacing = 0.2.em,
                )
                Spacer(line.background(Brush.horizontalGradient(listOf(Palette.AccentGold, Color.Transparent))))
            }
            FittedCardText(
                text = name,
                maxFontSize = nameSize.value.sp,
                color = Palette.AccentGold,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.fillMaxWidth().height(nameSize * 1.25f),
                textAlign = TextAlign.Center,
            )
        }
    }
}
