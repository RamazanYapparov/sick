package com.sick.siq.mapper

import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.SecretVariant
import com.sick.model.Question as DomainQuestion
import com.sick.siq.xml.model.Authors
import com.sick.siq.xml.model.Info
import com.sick.siq.xml.model.Item
import com.sick.siq.xml.model.NumberSet
import com.sick.siq.xml.model.Package as XmlPackage
import com.sick.siq.xml.model.Param
import com.sick.siq.xml.model.Params
import com.sick.siq.xml.model.Question
import com.sick.siq.xml.model.Questions
import com.sick.siq.xml.model.Right
import com.sick.siq.xml.model.Round
import com.sick.siq.xml.model.Rounds
import com.sick.siq.xml.model.Scenario
import com.sick.siq.xml.model.Theme
import com.sick.siq.xml.model.Themes
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFailsWith

class PackageMapperTest {

    @Test
    fun `maps no risk aliases for all modes and stakes for all distinctly`() {
        val files = PackFiles(createTempDirectory("pack-"))
        listOf("noRisk", "forYourself", "sponsored").forEach { type ->
            assertEquals(DomainQuestion.Type.NoRisk, mappedQuestion(type).toDomain(files, false).type)
        }
        assertEquals(DomainQuestion.Type.ForAll(), mappedQuestion("forAll").toDomain(files, false).type)
        val race = mappedQuestion("forAll").apply {
            params = Params().apply { param = listOf(valueParam("completionMode", "firstCorrect")) }
        }
        assertEquals(DomainQuestion.Type.ForAll(true), race.toDomain(files, false).type)
        assertEquals(DomainQuestion.Type.StakeAll, mappedQuestion("stakeAll").toDomain(files, false).type)
        assertEquals(DomainQuestion.Type.Simple, race.toDomain(files, true).type)
    }

    @Test
    fun `maps secret metadata only from named parameters without borrowing a decoy price`() {
        val files = PackFiles(createTempDirectory("pack-"))
        val q = mappedQuestion("secretPublicPrice").apply {
            params = Params().apply {
                param = listOf(
                    Param().apply {
                        name = "decoy"
                        type = "numberSet"
                        numberSet = NumberSet().apply { minimum = 1; maximum = 2; step = 1 }
                    },
                    valueParam("selectionMode", "any"),
                    valueParam("theme", " "),
                )
            }
        }
        assertEquals(DomainQuestion.Type.Secret(null, false, null, SecretVariant.PublicPrice),
            q.toDomain(files, false).type)
        q.params.param = q.params.param + Param().apply {
            name = "price"
            numberSet = NumberSet().apply { minimum = 150; maximum = 450; step = 100 }
        }
        assertEquals(DomainQuestion.Type.Secret.PricingRule(150, 450, 100),
            assertIs<DomainQuestion.Type.Secret>(q.toDomain(files, false).type).pricingRule)
    }

    @Test
    fun `only explicit award only secrets can omit prompt and right answer`() {
        val files = PackFiles(createTempDirectory("pack-"))
        val award = Question().apply { price = 300; type = "secretNoQuestion" }.toDomain(files, false)
        assertEquals(emptyList(), award.contents)
        assertEquals(Answer.Simple(emptyList(), emptyList()), award.answer)
        listOf("simple", "noRisk", "secret", "secretPublicPrice", "forAll", "stakeAll").forEach { type ->
            assertFailsWith<UnplayableQuestion>(type) {
                Question().apply { this.type = type }.toDomain(files, false)
            }
            assertFailsWith<UnplayableQuestion>(type) {
                mappedQuestion(type).apply { right = null }.toDomain(files, false)
            }
        }
    }

    @Test
    fun `legacy first marker isolates answer media for every regular type`() {
        val files = PackFiles(createTempDirectory("pack-"))
        listOf("simple", "auction", "sponsored", "cat", "bagcat", "forAll", "stakeAll").forEach { type ->
            val q = mappedQuestion(type).apply {
                scenario.atom = scenario.atom + listOf(
                    Item().apply { this.type = "marker" },
                    Item().apply { this.type = "image"; value = "https://media.test/answer.png" },
                    Item().apply { this.type = "marker" },
                    Item().apply { value = "Explanation" },
                )
            }.toDomain(files, false)
            assertEquals(listOf(Content.Text("Q")), q.contents, type)
            val answer = assertIs<Answer.Simple>(q.answer)
            assertIs<Content.Media>(answer.contents.first())
            assertEquals(Content.Text("Explanation"), answer.contents.last())
        }
    }

    private fun mappedQuestion(questionType: String) = Question().apply {
        price = 100
        type = questionType
        scenario = Scenario().apply { atom = listOf(Item().apply { value = "Q" }) }
        right = Right().apply { answer = listOf("A") }
    }

    private fun valueParam(paramName: String, text: String) = Param().apply {
        name = paramName
        value = text
    }

    @Test
    fun `maps package without tags to empty tags list`() {
        val xml = XmlPackage().apply {
            name = "pack-without-tags"
            tags = null
            info = Info().apply {
                authors = Authors().apply { author = listOf("author") }
            }
            rounds = Rounds().apply {
                round = listOf(
                    Round().apply {
                        name = "Round 1"
                        type = null
                        themes = Themes().apply {
                            theme = listOf(
                                Theme().apply {
                                    name = "Theme 1"
                                    questions = Questions().apply {
                                        question = listOf(
                                            Question().apply {
                                                price = 100
                                                params = Params().apply {
                                                    param = listOf(
                                                        Param().apply {
                                                            name = "question"
                                                            item = listOf(
                                                                Item().apply {
                                                                    value = "Question text"
                                                                }
                                                            )
                                                        }
                                                    )
                                                }
                                                right = Right().apply {
                                                    answer = listOf("Answer")
                                                }
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    }
                )
            }
        }

        val domain = xml.toDomain(PackFiles(createTempDirectory("pack-")))

        assertEquals(emptyList(), domain.tags)
    }

    @Test
    fun `maps scenario atoms when question params are missing`() {
        val xml = XmlPackage().apply {
            name = "pack-with-scenario"
            tags = null
            info = Info().apply {
                authors = Authors().apply { author = listOf("author") }
            }
            rounds = Rounds().apply {
                round = listOf(
                    Round().apply {
                        name = "Round 1"
                        themes = Themes().apply {
                            theme = listOf(
                                Theme().apply {
                                    name = "Theme 1"
                                    questions = Questions().apply {
                                        question = listOf(
                                            Question().apply {
                                                price = 100
                                                params = null
                                                scenario = Scenario().apply {
                                                    atom = listOf(
                                                        Item().apply { value = "Question text" },
                                                        Item().apply {
                                                            type = "image"
                                                            value = "@pic.jpg"
                                                        },
                                                        Item().apply { type = "marker" }
                                                    )
                                                }
                                                right = Right().apply {
                                                    answer = listOf("Answer")
                                                }
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    }
                )
            }
        }

        val folder = createTempDirectory("pack-")
        val picture = Files.createDirectories(folder.resolve("Images")).resolve("pic.jpg").also { Files.writeString(it, "i") }

        val domain = xml.toDomain(PackFiles(folder))
        val contents = domain.rounds.single().themes.single().questions.single().contents

        assertEquals(2, contents.size)
        assertIs<Content.Text>(contents[0])
        assertEquals(Content.Media.Source.Local(picture.toAbsolutePath().normalize()), assertIs<Content.Media>(contents[1]).source)
    }
}
