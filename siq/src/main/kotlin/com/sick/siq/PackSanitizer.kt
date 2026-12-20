package com.sick.siq

import com.sick.model.Package
import com.sick.model.Question
import com.sick.model.RoundType

internal fun Package.sanitizeForSimpleMode(): Package {
    val rounds = rounds
        .mapNotNull { round ->
            val themes = round.themes.mapNotNull { theme ->
                val candidates = when (round.type) {
                    RoundType.Simple -> theme.questions
                    RoundType.Final -> if (theme.name.isBlank()) emptyList() else theme.questions.take(1)
                }
                val questions = candidates.filter {
                    when (round.type) {
                        RoundType.Simple -> when (it.type) {
                            Question.Type.Simple, Question.Type.Stake, Question.Type.StakeAll,
                            Question.Type.NoRisk, is Question.Type.Secret, is Question.Type.ForAll -> true
                        }
                        RoundType.Final -> it.type == Question.Type.Simple
                    }
                }
                if (questions.isEmpty()) null else theme.copy(questions = questions)
            }
            if (themes.isEmpty()) null else round.copy(themes = themes)
        }

    require(rounds.isNotEmpty()) { "Pack does not contain any playable rounds." }
    return copy(rounds = rounds)
}
