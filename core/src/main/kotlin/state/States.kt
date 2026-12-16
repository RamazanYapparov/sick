package com.sick.state

sealed class GamePhase(val name: String) {
    data object Lobby : GamePhase("Lobby")
    data object ChoosingPlayer : GamePhase("ChoosingPlayer")
    data object ChoosingQuestion : GamePhase("ChoosingQuestion")
    data object Auction : GamePhase("Auction")
    data object RevealingQuestion : GamePhase("RevealingQuestion")
    data object ShowingQuestion : GamePhase("ShowingQuestion")
    data object PlayerAnswering : GamePhase("PlayerAnswering")
    data object ShowingRejectedOption : GamePhase("ShowingRejectedOption")
    data object ShowingAnswer : GamePhase("ShowingAnswer")
    sealed class Final(name: String) : GamePhase(name)
    data object FinalThemeElimination : Final("FinalThemeElimination")
    data object FinalBetting : Final("FinalBetting")
    data object RevealingFinalQuestion : Final("RevealingFinalQuestion")
    data object FinalAnswering : Final("FinalAnswering")
    data object FinalReview : Final("FinalReview")
    data object ShowingFinalAnswer : Final("ShowingFinalAnswer")
    data object RoundEnd : GamePhase("RoundEnd")
    data object GameOver : GamePhase("GameOver")
}
