package com.sick.server

import com.sick.engine.GameEngine
import com.sick.event.*
import com.sick.model.*
import java.util.UUID

internal val phoneQuestionIds = List(3) { UUID.nameUUIDFromBytes("phone-question-$it".toByteArray()) }
internal fun phoneEngine(
    answer: Answer = Answer.Simple(right = listOf("SECRET ANSWER"), wrong = emptyList()),
    type: RoundType = RoundType.Simple,
    questionType: Question.Type = Question.Type.Simple,
    themeCount: Int = 1,
): GameEngine {
    val questions = phoneQuestionIds.map { id -> Question(
        id = id, price = 100, type = questionType,
        contents = listOf(Content.Text("SECRET QUESTION")),
        answer = answer,
    ) }
    val name = "Theme <img src=x>"
    val themes = if (themeCount == 1) listOf(Theme(name, questions))
        else List(themeCount) { Theme(name, listOf(questions[it])) }
    return GameEngine(Package(name = "SECRET PACK", logo = "SECRET PATH", tags = emptyList(), author = "", rounds = listOf(
        Round("Round 1", type, themes),
    ))).also {
        it.process(PlayerJoined("Alice"))
        it.process(PlayerJoined("Bob"))
    }
}

internal fun GameEngine.choose() {
    process(StartGame)
    process(SelectActivePlayer(state.players.first().id))
}

internal fun GameEngine.openPhoneDirect() {
    (3 downTo 1).forEach { process(DirectTick(checkNotNull(state.directQuestion).step, it)) }
}

internal fun GameEngine.openPhoneGroup() {
    (3 downTo 1).forEach { process(FinalTick(checkNotNull(state.groupQuestion).step, it)) }
}
