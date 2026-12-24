package app.ui.window

import app.i18n.language

import app.session.MediaSlot
import app.state.AudioPlaybackState
import app.state.Panel
import app.state.PointGeometry
import app.state.QuestionDisplayItem
import app.state.ShownItem
import app.state.TimerView
import app.ui.media.AudioPlayer
import app.ui.media.AudioProgress
import app.ui.media.LocalDisplayMedia
import app.ui.media.LocalWebDisplay
import app.ui.media.VideoPlayer
import app.ui.media.loadBitmap
import app.ui.media.normalizeMediaUri
import app.ui.theme.LocalPanelSizes
import app.ui.theme.Palette
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Card
import androidx.compose.material.Divider
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sick.model.Answer

/** Renders [panel] at the window's [LocalPanelSizes]; both windows show their panel through here. */
@Composable
internal fun PanelContent(
    panel: Panel,
    audioPlayback: AudioPlaybackState,
    onMediaEnded: (generation: Int, index: Int) -> Unit,
) {
    when (panel) {
        Panel.NoPack -> NoPackPanel()
        is Panel.Lobby -> LobbyPanel(panel)
        is Panel.Board -> BoardOverview(panel.board)
        is Panel.FinalSetup -> FinalSetupPanel(panel)
        is Panel.FinalReview -> FinalReviewPanel(panel)
        is Panel.FinalStandings -> FinalStandingsPanel(panel)
        is Panel.Revealing -> RevealingPanel(panel)
        is Panel.Auction -> AuctionPanel(panel)
        is Panel.Question -> QuestionPanel(panel, audioPlayback, onMediaEnded)
        is Panel.Answer -> AnswerPanel(panel, audioPlayback, onMediaEnded)
        Panel.Empty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(language.text("Нет активного вопроса", "No active question"), color = Palette.MutedText)
        }
    }
}

/**
 * Shows only the theme and price while the question is revealed, so that
 * video/audio playback on the two windows starts at the same time when the
 * reveal finishes.
 */
@Composable
private fun RevealingPanel(panel: Panel.Revealing) {
    val sizes = LocalPanelSizes.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = Palette.DarkSurface,
        shape = RoundedCornerShape(sizes.corner),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(sizes.padding),
            verticalArrangement = Arrangement.spacedBy(sizes.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(panel.theme, fontSize = sizes.title, fontWeight = FontWeight.Bold, color = Palette.AccentGold)
            Text(language.points(panel.price), fontSize = sizes.body, color = Color.White)
        }
    }
}

@Composable
private fun QuestionPanel(
    panel: Panel.Question,
    audioPlayback: AudioPlaybackState,
    onMediaEnded: (generation: Int, index: Int) -> Unit,
) {
    val sizes = LocalPanelSizes.current
    Card(
        modifier = Modifier.fillMaxSize(),
        backgroundColor = Palette.DarkSurface,
        shape = RoundedCornerShape(sizes.corner),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(sizes.padding),
            verticalArrangement = Arrangement.spacedBy(sizes.gap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(panel.theme, fontSize = sizes.title, fontWeight = FontWeight.Bold, color = Palette.AccentGold)
                    panel.price?.let { price ->
                        val label = panel.winner?.let { "$it · ${panel.priceLabel ?: language.winningBid} $price" } ?: language.points(price)
                        Text(label, fontSize = sizes.body, color = Color.White)
                    }
                }
                panel.timer?.let { TimerText(it) }
            }

            Divider(color = Palette.DividerColor)

            QuestionContent(
                items = panel.items,
                selectOptions = panel.options,
                revealCorrect = panel.revealCorrectOption,
                rejectedOptionId = panel.rejectedOptionId,
                fitsText = panel.fitsText,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { shown, size ->
                RenderShownItem(shown, size, panel.ownsSound, audioPlayback, onMediaEnded)
            }
        }
    }
}

@Composable
internal fun TimerText(timer: TimerView) {
    val sizes = LocalPanelSizes.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${timer.seconds}", fontSize = sizes.timer, fontWeight = FontWeight.Bold, color = Palette.TimerColor)
        if (timer.paused || timer.mediaHold) {
            Text(
                if (timer.paused) language.paused else language.mediaHold,
                fontSize = sizes.body, fontWeight = FontWeight.Bold, color = Palette.TimerColor,
            )
        }
    }
}

@Composable
private fun AnswerPanel(
    panel: Panel.Answer,
    audioPlayback: AudioPlaybackState,
    onMediaEnded: (generation: Int, index: Int) -> Unit,
) {
    val sizes = LocalPanelSizes.current
    val bodySize = sizes.body
    Card(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = Palette.DarkSurface,
        shape = RoundedCornerShape(sizes.corner),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(sizes.padding),
            verticalArrangement = Arrangement.spacedBy(sizes.gap),
        ) {
            Text(language.text("Ответ", "Answer"), fontSize = sizes.title, fontWeight = FontWeight.Bold, color = Palette.AccentGold)
            panel.result?.let { result ->
                Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(sizes.gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${result.winner} · ${result.baseLabel} ${result.bid}", Modifier.weight(1f),
                        fontSize = sizes.body, color = Color.White,
                    )
                    if (result.paused) Text(language.paused, fontSize = sizes.body, color = Palette.TimerColor)
                    Text(
                        if (result.delta >= 0) "+${result.delta}" else result.delta.toString(),
                        fontSize = sizes.title, fontWeight = FontWeight.Bold,
                        color = if (result.delta >= 0) Palette.PlayerAnsweringText else Palette.TimerColor,
                    )
                }
            }
            Divider(color = Palette.DividerColor)
            when (val answer = panel.answer) {
                is Answer.Simple -> {
                    answer.right.forEach { right ->
                        Text(right, fontSize = bodySize, color = Palette.PlayerAnsweringText, fontWeight = FontWeight.Bold)
                    }
                    if (panel.wrongAnswers.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("${language.wrong}:", fontSize = bodySize, color = Color.White)
                        panel.wrongAnswers.forEach { wrong ->
                            Text(wrong, fontSize = bodySize, color = Palette.PlayerFailedText)
                        }
                    }
                    if (panel.items.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Divider(color = Palette.DividerColor)
                        panel.items.forEach { shown ->
                            RenderShownItem(shown, bodySize, panel.ownsSound, audioPlayback, onMediaEnded)
                        }
                    }
                }
                is Answer.Select -> SelectOptionsList(answer.options, bodySize, revealCorrect = true)
                is Answer.Point -> panel.items.forEach { shown ->
                    RenderShownItem(shown, bodySize, panel.ownsSound, audioPlayback, onMediaEnded)
                }
            }
        }
    }
}

@Composable
private fun SelectOptionsList(
    options: List<Answer.Select.Option>,
    bodySize: TextUnit,
    revealCorrect: Boolean,
    rejectedOptionId: Int? = null,
) {
    val sizes = LocalPanelSizes.current
    val effectiveBodySize = if (options.size >= 6) bodySize * 0.9f else bodySize
    val letterSize = bodySize * 1.1f
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEachIndexed { index, option ->
            val rejected = index == rejectedOptionId
            val highlight = revealCorrect && option.correct
            val confirmed = revealCorrect && !option.correct
            val rowBg = when {
                rejected -> Palette.PlayerFailed
                highlight -> Palette.PlayerAnswering
                else -> Palette.SelectRowBg
            }
            val textColor = when {
                rejected -> Color.White
                highlight -> Palette.PlayerAnsweringText
                confirmed -> Palette.ConfirmedText
                else -> Color.White
            }
            val letterBg = when {
                rejected -> Palette.Error
                highlight -> Palette.PlayerAnswering
                else -> Palette.SelectLetterBg
            }
            val letterColor = when {
                rejected -> Color.White
                highlight -> Palette.PlayerAnsweringText
                confirmed -> Palette.ConfirmedText
                else -> Palette.AccentGold
            }
            val textFontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rowBg, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(sizes.optionGap),
                ) {
                    Box(
                        modifier = Modifier
                            .background(letterBg, RoundedCornerShape(sizes.optionLetterCorner))
                            .padding(horizontal = sizes.optionLetterPaddingH, vertical = sizes.optionLetterPaddingV),
                    ) {
                        Text(option.name, fontSize = letterSize, color = letterColor, fontWeight = FontWeight.Bold)
                    }
                    Text(option.answer, fontSize = effectiveBodySize, color = textColor, fontWeight = textFontWeight)
                }
            }
        }
    }
}

private const val MIN_QUESTION_FONT_SP = 18
private const val MAX_QUESTION_FONT_SP = 72

/** Share of the content height all images together may take when text is also shown. */
private const val IMAGE_SHARE_WITH_TEXT = 0.5f

/**
 * Stacks question [items] in pack order, followed by [selectOptions].
 *
 * With [fitsText] the text size is the largest one in
 * [MIN_QUESTION_FONT_SP]..[MAX_QUESTION_FONT_SP] at which every text item and
 * the options, measured with their real composables, fit beside the media.
 * Otherwise the text keeps the window's body size. Media items are composed
 * once and never probed, so players are not duplicated.
 */
@Composable
private fun QuestionContent(
    items: List<ShownItem>,
    selectOptions: List<Answer.Select.Option>?,
    revealCorrect: Boolean,
    rejectedOptionId: Int?,
    fitsText: Boolean,
    modifier: Modifier,
    renderItem: @Composable (ShownItem, TextUnit) -> Unit,
) {
    val sizes = LocalPanelSizes.current
    val fixedBodySize = sizes.body
    val gap = sizes.gap
    val hasTextBlock = selectOptions != null || items.any { it.item is QuestionDisplayItem.Text }
    val imageCount = items.count { it.item is QuestionDisplayItem.Image }

    @Composable
    fun TextBlock(size: TextUnit) {
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.forEach { if (it.item is QuestionDisplayItem.Text) renderItem(it, size) }
            if (selectOptions != null) {
                SelectOptionsList(selectOptions, size, revealCorrect, rejectedOptionId)
            }
        }
    }

    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gapPx = gap.roundToPx()
        val imageCap = if (imageCount == 0) height
        else (if (hasTextBlock) (height * IMAGE_SHARE_WITH_TEXT).toInt() else height) / imageCount

        val media = items.withIndex()
            .filter { it.value.item !is QuestionDisplayItem.Text }
            .associate { (index, shown) ->
                val maxHeight = if (shown.item is QuestionDisplayItem.Image) imageCap else height
                index to subcompose("media" to index) { renderItem(shown, fixedBodySize) }
                    .map { it.measure(Constraints(maxWidth = width, maxHeight = maxHeight)) }
            }
        val mediaHeight = media.values.sumOf { slot -> slot.sumOf { it.height } } + gapPx * media.values.count { it.isNotEmpty() }

        val probes = mutableMapOf<Int, Int>()
        fun fits(sp: Int): Boolean = probes.getOrPut(sp) {
            subcompose("probe" to sp) { TextBlock(sp.sp) }
                .sumOf { it.measure(Constraints(maxWidth = width)).height }
        } <= height - mediaHeight

        val fontSize = if (!fitsText || !hasTextBlock) {
            fixedBodySize
        } else {
            var lo = MIN_QUESTION_FONT_SP
            var hi = MAX_QUESTION_FONT_SP
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (fits(mid)) lo = mid else hi = mid - 1
            }
            lo.sp
        }

        val slots = items.indices.map { index ->
            media[index] ?: subcompose("text" to index) { renderItem(items[index], fontSize) }
                .map { it.measure(Constraints(maxWidth = width)) }
        } + listOfNotNull(selectOptions?.let { options ->
            subcompose("options") { SelectOptionsList(options, fontSize, revealCorrect, rejectedOptionId) }
                .map { it.measure(Constraints(maxWidth = width)) }
        })

        layout(width, height) {
            var y = 0
            slots.filter { it.isNotEmpty() }.forEachIndexed { i, slot ->
                if (i > 0) y += gapPx
                slot.forEach { placeable ->
                    placeable.place(0, y)
                    y += placeable.height
                }
            }
        }
    }
}

/**
 * Renders one item. An image marks the item's Point Answer if it has one. A
 * video or audio item shows only while it is the current media; its player is
 * keyed on the slot, so a new generation (a replay) starts a fresh one.
 */
@Composable
private fun RenderShownItem(
    shown: ShownItem,
    bodySize: TextUnit,
    ownsSound: Boolean,
    audioPlayback: AudioPlaybackState,
    onMediaEnded: (generation: Int, index: Int) -> Unit,
) {
    when (val item = shown.item) {
        is QuestionDisplayItem.Text ->
            Text(
                item.text,
                fontSize = bodySize,
                lineHeight = bodySize * 1.4f,
                color = Color.White,
            )
        is QuestionDisplayItem.Image -> {
            ShownImage(shown, bodySize)
        }
        is QuestionDisplayItem.LocalVideo -> MediaItem(shown.media, onMediaEnded) { paused, onFinished ->
            val uri = remember(item.absolutePath) { normalizeMediaUri(item.absolutePath) }
            QuestionVideo(uri, ownsSound, paused, onFinished)
        }
        is QuestionDisplayItem.RemoteVideo -> MediaItem(shown.media, onMediaEnded) { paused, onFinished ->
            QuestionVideo(item.url.toString(), ownsSound, paused, onFinished)
        }
        is QuestionDisplayItem.LocalAudio -> MediaItem(shown.media, onMediaEnded) { paused, onFinished ->
            AudioItem(item.absolutePath, ownsSound, audioPlayback, paused, onFinished)
        }
        is QuestionDisplayItem.RemoteAudio -> MediaItem(shown.media, onMediaEnded) { paused, onFinished ->
            AudioItem(item.url.toString(), ownsSound, audioPlayback, paused, onFinished)
        }
    }
}

/** Composes [player] only while [media] is set, keyed on its generation and index. */
@Composable
private fun MediaItem(
    media: MediaSlot?,
    onMediaEnded: (generation: Int, index: Int) -> Unit,
    player: @Composable (paused: Boolean, onFinished: () -> Unit) -> Unit,
) {
    if (media == null) return
    key(media.generation, media.index) {
        player(media.paused) { onMediaEnded(media.generation, media.index) }
    }
}

/** Without [ownsSound] the video plays muted, so its sound comes only from the shared display. */
@Composable
private fun QuestionVideo(uri: String, ownsSound: Boolean, paused: Boolean, onFinished: () -> Unit) {
    VideoPlayer(
        uri = uri,
        modifier = Modifier.fillMaxWidth().height(LocalPanelSizes.current.videoHeight),
        paused = paused,
        muted = !ownsSound,
        onFinished = onFinished,
    )
}

/**
 * With [ownsSound] this window runs the single audio player; otherwise it only
 * mirrors that player's progress, so the clip is never heard twice.
 */
@Composable
private fun AudioItem(
    uri: String,
    ownsSound: Boolean,
    audioPlayback: AudioPlaybackState,
    paused: Boolean,
    onFinished: () -> Unit,
) {
    if (ownsSound && !LocalWebDisplay.current) {
        AudioPlayer(uri = uri, playback = audioPlayback, paused = paused, onFinished = onFinished)
    } else {
        AudioProgress(uri = uri, playback = audioPlayback)
    }
}

@Composable
internal fun ShownImage(shown: ShownItem, bodySize: TextUnit) {
    val item = shown.item as QuestionDisplayItem.Image
    val media = LocalDisplayMedia.current
    val web = LocalWebDisplay.current
    val bitmap = when {
        shown.picture != null -> shown.picture.bitmap
        web -> checkNotNull(media).images[item]
        else -> {
            val image = remember(item) { item.loadBitmap().getOrNull() }
            if (media != null) DisposableEffect(media, item) {
                media.images[item] = image
                onDispose { media.images.remove(item) }
            }
            image
        }
    }
    if (bitmap == null) {
        if (shown.picture?.loading == true || (web && shown.picture == null && item !in checkNotNull(media).images)) {
            Text(language.loadingImage, color = Color.White, fontSize = bodySize)
        } else if (web) {
            Text(language.text("Изображение недоступно", "Image unavailable"), color = Color.Red, fontSize = bodySize)
        } else {
            val message = when (item) {
                is QuestionDisplayItem.LocalImage -> "${language.text("Изображение не найдено", "Image not found")}: ${item.absolutePath}"
                is QuestionDisplayItem.RemoteImage -> "${language.text("Изображение недоступно", "Image unavailable")}: ${item.url}"
            }
            Text(message, color = Color.Red, fontSize = bodySize)
        }
        return
    }
    Image(
        bitmap = bitmap,
        contentDescription = null,
        // Always render the full image (no crop, no stretch).
        // `Fit` scales the bitmap to fit within the available
        // bounds while maintaining aspect ratio, so the entire
        // image is always visible (letterboxed if needed).
        modifier = Modifier.fillMaxWidth().then(
            if (shown.point != null || shown.submittedPoint != null) Modifier.drawWithContent {
                drawContent()
                drawAnswerPoints(shown, bitmap.width.toFloat(), bitmap.height.toFloat())
            } else Modifier
        ),
        contentScale = ContentScale.Fit,
    )
}

/** The marker stroke is this fraction of the image's shorter side, but at least [MIN_POINT_STROKE_PX]. */
private const val POINT_STROKE_SHARE = 1f / 150f
private const val MIN_POINT_STROKE_PX = 2f
private const val POINT_DOT_RADIUS_IN_STROKES = 2.5f
private const val POINT_AREA_ALPHA = 0.2f

/** Centre the same fitted rectangle as ContentScale.Fit. */
private fun DrawScope.drawAnswerPoints(shown: ShownItem, bitmapWidth: Float, bitmapHeight: Float) {
    val scale = minOf(size.width / bitmapWidth, size.height / bitmapHeight)
    val width = bitmapWidth * scale
    val height = bitmapHeight * scale
    fun center(x: Double, y: Double) = Offset(
        (size.width - width) / 2 + x.toFloat() * width,
        (size.height - height) / 2 + y.toFloat() * height,
    )
    val stroke = maxOf(MIN_POINT_STROKE_PX, minOf(width, height) * POINT_STROKE_SHARE)
    shown.point?.let { target ->
        val spot = center(target.x, target.y)
        val radius = PointGeometry(width.toDouble(), height.toDouble()).radius(target).toFloat()
        if (radius > 0 && radius.isFinite()) {
            drawCircle(Palette.AnswerPoint.copy(alpha = POINT_AREA_ALPHA), radius, spot)
            drawCircle(Palette.AnswerPoint, radius, spot, style = Stroke(width = stroke))
        }
        drawCircle(Palette.AnswerPoint, stroke * POINT_DOT_RADIUS_IN_STROKES, spot)
    }
    shown.submittedPoint?.let { point ->
        val spot = center(point.x, point.y)
        drawCircle(Color.White, stroke * 5, spot, style = Stroke(width = stroke * 3))
        drawCircle(Color(0xFF0074FF), stroke * 5, spot, style = Stroke(width = stroke * 1.8f))
    }
}
