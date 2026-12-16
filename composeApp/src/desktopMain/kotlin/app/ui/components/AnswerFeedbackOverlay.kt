package app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.TimerOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.session.AnswerFeedback
import app.session.Verdict
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette
import kotlinx.coroutines.delay

/** Covers the header only. The question, timer and player cards stay in place during the pulse. */
@Composable
internal fun AnswerFeedbackOverlay(feedback: AnswerFeedback) {
    val opacity = remember(feedback.revision) { Animatable(1f) }
    val pulse = remember(feedback.revision) { Animatable(1f) }
    LaunchedEffect(feedback.revision) {
        pulse.animateTo(0.25f, tween(280))
        pulse.animateTo(1f, tween(200))
        pulse.animateTo(0.45f, tween(380))
        delay(550)
        opacity.animateTo(0f, tween(300))
    }
    if (opacity.value == 0f) return

    val sizes = LocalPanelSizes.current
    val accent = if (feedback.verdict == Verdict.Correct) Palette.PlayerAnsweringText else Palette.TimerColor
    val ink = Palette.ThemeBackground
    val (icon, label) = when (feedback.verdict) {
        Verdict.Correct -> Icons.Default.CheckCircle to "Correct"
        Verdict.Wrong -> Icons.Default.Cancel to "Wrong"
        Verdict.TimedOut -> Icons.Default.TimerOff to "Time’s up"
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value }.drawBehind {
            drawRect(accent, alpha = 0.1f * pulse.value)
            drawRect(accent, alpha = pulse.value, style = Stroke(width = sizes.gap.toPx() * 1.5f))
        },
    ) {
        Row(
            Modifier.fillMaxWidth().height(sizes.title.value.dp * 2.25f)
                .background(accent).padding(horizontal = sizes.gap),
            horizontalArrangement = Arrangement.spacedBy(sizes.gap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(sizes.title.value.dp * 1.3f))
            Text(label, color = ink, fontWeight = FontWeight.ExtraBold, fontSize = sizes.title, maxLines = 1)
            Spacer(Modifier.width(1.dp).height(sizes.title.value.dp).background(ink.copy(alpha = 0.4f)))
            Text(
                feedback.choice?.let { "${feedback.playerName} · $it" } ?: feedback.playerName,
                color = ink, fontWeight = FontWeight.Medium, fontSize = sizes.title,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
