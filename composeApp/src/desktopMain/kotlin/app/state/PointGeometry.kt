package app.state

import app.i18n.language

import androidx.compose.ui.graphics.ImageBitmap
import com.sick.model.Answer
import com.sick.model.ImagePoint
import kotlin.math.hypot

/** A snapshot of the unmarked first image. No access to Pack files from audienceViews. */
data class PointPicture(val bitmap: ImageBitmap? = null, val loading: Boolean = false)

/** Use actual bitmap dimensions for both the fitted overlay and the host suggestion. */
internal class PointGeometry(val width: Double, val height: Double) {
    fun radius(target: Answer.Point) = target.deviation * minOf(width, height)

    fun hit(target: Answer.Point, point: ImagePoint): Boolean? {
        val radius = radius(target)
        if (radius <= 0 || !radius.isFinite()) return null
        val distance = hypot((point.x - target.x) * width, (point.y - target.y) * height)
        // Include points on the circle even when subtraction rounded the distance up slightly.
        return distance <= radius + Math.ulp(maxOf(width, height))
    }
}

internal fun ShownItem.suggestion(): String? {
    val target = point ?: return null
    val submitted = submittedPoint ?: return null
    val bitmap = picture?.bitmap ?: return null
    return when (PointGeometry(bitmap.width.toDouble(), bitmap.height.toDouble()).hit(target, submitted)) {
        true -> language.text("Рекомендация · Верно", "Suggested verdict · Correct")
        false -> language.text("Рекомендация · Неверно", "Suggested verdict · Wrong")
        null -> null
    }
}
