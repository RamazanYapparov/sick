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
                    it.type == Question.Type.Simple || (round.type == RoundType.Simple && it.type == Question.Type.Stake)
                }
                if (questions.isEmpty()) null else theme.copy(questions = questions)
            }
            if (themes.isEmpty()) null else round.copy(themes = themes)
        }

    require(rounds.isNotEmpty()) { "Pack does not contain any playable rounds." }
    return copy(rounds = rounds)
}
