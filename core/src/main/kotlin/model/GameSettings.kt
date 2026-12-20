package com.sick.model

/** Countdown lengths and optional transitions, in whole seconds. */
enum class GameTimerSetting(val defaultSeconds: Int, val range: IntRange = 1..600) {
    QUESTION(30),
    ANSWER(20),
    AUCTION_BID(30),
    SECRET_RECIPIENT(30),
    SECRET_PRICE(30),
    SOLO_ANSWER(25),
    GROUP_STAKE(30),
    GROUP_ANSWER(45),
    FINAL_THEME(30),
    FINAL_STAKE(30),
    FINAL_ANSWER(45),
    ANNOUNCEMENT(3, 0..60),
    QUESTION_OFFSET(3, 0..60),
    AUCTION_WINNER(3, 0..60),
    WRONG_OPTION(2, 0..60),
    SHOW_ANSWER(4, 0..60),
    INTRODUCTION(1, 0..60),
}

data class GameSettings(
    val timers: Map<GameTimerSetting, Int> = emptyMap(),
    val playAllThemes: Boolean = false,
    val everyonePlays: Boolean = true,
    val everyoneChooses: Boolean = false,
) {
    init {
        require(everyonePlays || !everyoneChooses)
        timers.forEach { (key, seconds) -> require(seconds in key.range) { "$key must be in ${key.range}" } }
    }

    operator fun get(key: GameTimerSetting): Int = timers[key] ?: key.defaultSeconds
}
