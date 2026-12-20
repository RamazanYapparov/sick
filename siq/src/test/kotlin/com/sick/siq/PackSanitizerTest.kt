package com.sick.siq

import com.sick.model.Answer
import com.sick.model.Package
import com.sick.model.Question
import com.sick.model.Round
import com.sick.model.RoundType
import com.sick.model.SecretVariant
import com.sick.model.Theme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PackSanitizerTest {

    @Test
    fun `keeps simple rounds and simple questions`() {
        val pack = pack(
            round("R1", RoundType.Simple,
                theme("T1", simple(100), simple(200))
            )
        )

        val sanitized = pack.sanitizeForSimpleMode()

        assertEquals(1, sanitized.rounds.size)
        assertEquals(2, sanitized.rounds[0].themes[0].questions.size)
    }

    @Test
    fun `keeps final rounds in order`() {
        val pack = pack(
            round("Regular", RoundType.Simple, theme("T", simple(100))),
            round("Final", RoundType.Final, theme("F", simple(500))),
        )

        val sanitized = pack.sanitizeForSimpleMode()

        assertEquals(listOf("Regular", "Final"), sanitized.rounds.map { it.name })
    }

    @Test
    fun `keeps every playable regular type and special only themes with duplicate names`() {
        val types = listOf(
            Question.Type.Simple, Question.Type.Stake, Question.Type.StakeAll, Question.Type.NoRisk,
            Question.Type.ForAll(), Question.Type.ForAll(true),
        ) + SecretVariant.entries.map { Question.Type.Secret(null, true, null, it) }
        val pack = pack(
            round("R", RoundType.Simple,
                *types.mapIndexed { index, type -> theme("Repeated", question(index, type)) }.toTypedArray(),
                theme("MixedTheme", *types.mapIndexed { index, type -> question(index, type) }.toTypedArray()),
            ),
        )

        val sanitized = pack.sanitizeForSimpleMode()

        assertEquals(types.size + 1, sanitized.rounds.single().themes.size)
        assertEquals(types, sanitized.rounds.single().themes.dropLast(1).map { it.questions.single().type })
        assertEquals(types, sanitized.rounds.single().themes.last().questions.map { it.type })
    }

    @Test
    fun `drops rounds whose themes all become empty`() {
        val pack = pack(
            round("KeepMe", RoundType.Simple, theme("T", stake(100))),
            round("DropMe", RoundType.Simple, theme("T")),
        )

        val sanitized = pack.sanitizeForSimpleMode()

        assertEquals(1, sanitized.rounds.size)
        assertEquals("KeepMe", sanitized.rounds[0].name)
    }

    @Test
    fun `throws when no supported rounds remain`() {
        val pack = pack(
            round("Final", RoundType.Final, theme("T", stake(100), simple(200))),
            round("Empty", RoundType.Simple, theme("T")),
        )

        assertFailsWith<IllegalArgumentException> {
            pack.sanitizeForSimpleMode()
        }
    }

    @Test
    fun `final first question and admission rules do not admit regular special types`() {
        val specialTypes = listOf(
            Question.Type.Stake, Question.Type.StakeAll, Question.Type.NoRisk, Question.Type.ForAll(),
            Question.Type.ForAll(true),
        ) + SecretVariant.entries.map { Question.Type.Secret(null, true, null, it) }
        val final = round("Final", RoundType.Final,
            theme("", simple(100)),
            theme("Valid", simple(200), stake(300)),
            *specialTypes.map { theme("Repeated", question(400, it), simple(500)) }.toTypedArray(),
        )

        val sanitized = pack(final).sanitizeForSimpleMode()

        assertEquals(listOf("Valid"), sanitized.rounds.single().themes.map { it.name })
        assertEquals(listOf(200), sanitized.rounds.single().themes.single().questions.map { it.price })
    }

    @Test
    fun `special only regular rounds survive independently`() {
        val sanitized = pack(
            round("NoRisk", RoundType.Simple, theme("T", noRisk(100))),
            round("StakeAll", RoundType.Simple, theme("T", stakeAll(200))),
            round("ForAll", RoundType.Simple, theme("T", question(300, Question.Type.ForAll()))),
            round("Secret", RoundType.Simple, theme("T", question(400, Question.Type.Secret(null, true, null)))),
        ).sanitizeForSimpleMode()

        assertEquals(listOf("NoRisk", "StakeAll", "ForAll", "Secret"), sanitized.rounds.map { it.name })
    }

    private fun question(price: Int, type: Question.Type) = Question(
        price = price,
        type = type,
        contents = emptyList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
    )

    private fun pack(vararg rounds: Round) = Package(
        name = "p",
        logo = "",
        tags = emptyList(),
        author = "",
        rounds = rounds.toList(),
    )

    private fun round(name: String, type: RoundType, vararg themes: Theme) =
        Round(name = name, type = type, themes = themes.toList())

    private fun theme(name: String, vararg questions: Question<*>) =
        Theme(name = name, questions = questions.toList())

    private fun simple(price: Int): Question<Question.Type.Simple> = Question(
        price = price,
        type = Question.Type.Simple,
        contents = emptyList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
    )

    private fun stake(price: Int): Question<Question.Type.Stake> = Question(
        price = price,
        type = Question.Type.Stake,
        contents = emptyList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
    )

    private fun stakeAll(price: Int) = Question(
        price = price,
        type = Question.Type.StakeAll,
        contents = emptyList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
    )

    private fun noRisk(price: Int): Question<Question.Type.NoRisk> = Question(
        price = price,
        type = Question.Type.NoRisk,
        contents = emptyList(),
        answer = Answer.Simple(right = listOf("a"), wrong = emptyList()),
    )
}
