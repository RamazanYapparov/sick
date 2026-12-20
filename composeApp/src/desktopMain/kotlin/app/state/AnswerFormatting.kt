package app.state

import app.i18n.language
import com.sick.model.Answer
import com.sick.model.GameState
import java.util.Locale

/** The answer in words for the host. */
fun Answer.hostSummary(): List<String> = when (this) {
    is Answer.Simple -> buildList {
        if (right.isNotEmpty()) add("${language.text("Верно", "Right")}: ${right.joinToString(", ")}")
        if (wrong.isNotEmpty()) add("${language.wrong}: ${wrong.joinToString(", ")}")
        if (contents.isNotEmpty()) add("${language.text("Медиа в ответе", "Answer media")}: ${contents.size}")
    }
    is Answer.Select -> options.map { option ->
        "${if (option.correct) "[x]" else "[ ]"} ${option.name}: ${option.answer}"
    }
    is Answer.Point -> listOf(
        "${language.text("Точка на изображении вопроса", "Point on the question image")}: ${coordinatesLabel()}",
        language.text("Цель отмечена красным, точка игрока — синим кольцом.",
            "Red marks the target. The blue ring marks the player’s point."),
    )
}

private fun Answer.Point.coordinatesLabel(): String =
    language.text("x=%.2f, y=%.2f, радиус %.2f", "x=%.2f, y=%.2f, radius %.2f").format(Locale.ROOT, x, y, deviation)

internal fun GameState.optionText(id: Int): String {
    val option = (checkNotNull(currentQuestion).answer as Answer.Select).options[id]
    return "${option.name} · ${option.answer}"
}
