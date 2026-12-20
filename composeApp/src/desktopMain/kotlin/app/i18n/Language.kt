package app.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Both desktop windows and the native file picker share one UI language. */
internal var language by mutableStateOf(Language.Russian)

/** A notification can outlive a language change. Resolve it only when rendering. */
data class UiMessage(val ru: String, val en: String) {
    val text get() = language.text(ru, en)
}

internal enum class Language(val code: String, val displayName: String) {
    Russian("ru", "Русский"), English("en", "English");

    fun text(ru: String, en: String) = if (this == Russian) ru else en

    val gameSettings get() = text("Настройки игры", "Game Settings")
    val correct get() = text("Верно", "Correct")
    val wrong get() = text("Неверно", "Wrong")
    val correctAnswer get() = text("Правильный ответ", "Correct answer")
    val noAnswer get() = text("Нет ответа", "No answer")
    val ready get() = text("Готов", "Ready")
    val getReady get() = text("Приготовьтесь", "Get ready")
    val placeStakes get() = text("Сделайте ставки", "Place your stakes")
    val closeBetting get() = text("Завершить приём ставок", "Close betting")
    val closeAnswers get() = text("Завершить приём ответов", "Close answers")
    val stake get() = text("Ставка", "Stake")
    val price get() = text("Цена", "Price")
    val winningBid get() = text("Выигравшая ставка", "Winning bid")
    val potentialAward get() = text("Возможный выигрыш", "Potential award")
    val allIn get() = text("Ва-банк", "All in")
    val pass get() = text("Пас", "Pass")
    val secret get() = text("Кот в мешке", "Secret")
    val noRisk get() = text("Без риска", "No risk")
    val pause get() = text("Пауза", "Pause")
    val paused get() = text("Пауза", "Paused")
    val resume get() = text("Возобновить", "Resume")
    val mediaHold get() = text("Идёт воспроизведение", "Media Hold")
    val skipQuestion get() = text("Пропустить вопрос", "Skip Question")
    val skipMedia get() = text("Пропустить медиа", "Skip Media")
    val replayMedia get() = text("Повторить медиа", "Replay Media")
    val proceed get() = text("Продолжить", "Continue")
    val loadingImage get() = text("Загрузка изображения…", "Loading image…")
    val standings get() = text("Итоги игры", "Final Standings")
    val lobby get() = text("Лобби", "Lobby")

    fun points(value: Int) = if (this == Russian) "Очки: $value" else "$value points"
    fun seconds(value: Int) = if (this == Russian) "$value с" else "${value}s"
    fun readiness(count: Int, total: Int) = if (this == Russian) "Готовы: $count / $total" else "$count / $total ready"
    fun reviewTimer(paused: Boolean, remaining: Int) = if (paused) this.paused else
        "${text("Ответ через", "Answer in")} ${seconds(remaining)}"
    fun advanceReview(last: Boolean) = if (last) text("Показать правильный ответ", "Show correct answer")
        else text("Следующий игрок", "Next player")
}
