package app.i18n

import com.sick.engine.GameError
import com.sick.service.PlayerError
import com.sick.state.GamePhase

internal fun Language.phaseLabel(phase: GamePhase, playAllThemes: Boolean): String = when (phase) {
    GamePhase.Lobby -> lobby
    GamePhase.ChoosingPlayer -> text("Выбор игрока", "Choosing player")
    GamePhase.ChoosingQuestion -> text("Выбор вопроса", "Choosing question")
    GamePhase.Auction -> text("Аукцион", "Auction")
    GamePhase.SecretAssignment -> text("Передача кота в мешке", "Assigning the Secret")
    GamePhase.SecretPrice -> text("Выбор цены кота в мешке", "Choosing the Secret price")
    GamePhase.ShowingSecretAward -> text("Приз за кота в мешке", "Secret award")
    GamePhase.RevealingDirectQuestion -> text("Объявление индивидуального вопроса", "Revealing individual question")
    GamePhase.DirectAnswering -> text("Индивидуальный ответ", "Individual answer")
    GamePhase.ShowingDirectResult -> text("Результат игрока", "Individual result")
    GamePhase.GroupBetting -> text("Ставки всех игроков", "Group stakes")
    GamePhase.RevealingGroupQuestion -> text("Объявление вопроса для всех", "Revealing group question")
    GamePhase.GroupAnswering -> text("Отвечают все", "Group answers")
    GamePhase.GroupReview -> text("Проверка ответов", "Reviewing group answers")
    GamePhase.ShowingGroupAnswer -> text("Ответ на вопрос для всех", "Group question answer")
    GamePhase.RevealingQuestion -> text("Объявление вопроса", "Revealing question")
    GamePhase.ShowingQuestion -> text("Показ вопроса", "Showing question")
    GamePhase.PlayerAnswering -> text("Ответ игрока", "Player answering")
    GamePhase.ShowingRejectedOption -> text("Неверный вариант", "Wrong option")
    GamePhase.ShowingAnswer -> text("Показ ответа", "Showing answer")
    GamePhase.FinalThemeElimination -> if (playAllThemes) text("Выбор темы финала", "Final theme selection")
        else text("Исключение тем финала", "Final theme elimination")
    GamePhase.FinalBetting -> text("Ставки в финале", "Final betting")
    GamePhase.RevealingFinalQuestion -> text("Объявление вопроса финала", "Revealing final question")
    GamePhase.FinalAnswering -> text("Ответы в финале", "Final answers")
    GamePhase.FinalReview -> text("Проверка ответов в финале", "Final review")
    GamePhase.ShowingFinalAnswer -> text("Ответ на вопрос финала", "Final question answer")
    GamePhase.RoundEnd -> text("Конец раунда", "Round ended")
    GamePhase.GameOver -> text("Конец игры", "Game over")
}

internal fun GameError.uiMessage() = when (this) {
    is GameError.InvalidEvent -> UiMessage("На этом этапе действие недоступно.", "This action is unavailable at this stage.")
    is GameError.PlayerError -> when (inner) {
        is PlayerError.AlreadyExists -> UiMessage("Это имя уже занято.", "This name is already taken.")
        is PlayerError.InvalidName -> UiMessage("Недопустимое имя игрока.", "Invalid player name.")
        is PlayerError.NotFound -> UiMessage("Игрок не найден.", "Player not found.")
    }
    is GameError.QuestionNotFound -> UiMessage("Вопрос не найден.", "Question not found.")
    is GameError.ForbiddenSelection -> UiMessage("Вопрос выбирает только тот, чей сейчас ход.", message)
    is GameError.StaleSelection -> UiMessage("Ход уже завершён.", message)
    is GameError.QuestionUnavailable -> UiMessage("Вопрос уже сыгран или относится к другому раунду.", message)
}
