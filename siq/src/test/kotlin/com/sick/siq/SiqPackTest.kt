package com.sick.siq

import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.Content.Media.Source
import com.sick.model.Package
import com.sick.model.Question
import com.sick.model.SecretVariant
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

class SiqPackTest {
    private val opened = mutableListOf<OpenedPack>()

    @AfterTest
    fun closePacks() = opened.forEach(OpenedPack::close)

    @Test
    fun `media refs point at the extracted files in the folder of their type`() {
        val pack = open(
            question(100, image("pic one.png") + item("voice", "a+b.mp3") + item("video", "@clip.mp4")),
            files = mapOf("Images/pic%20one.png" to "image", "Audio/a+b.mp3" to "voice", "Video/clip.mp4" to "video"),
        )

        val media = pack.questions().single().contents.map { assertIs<Content.Media>(it) }

        assertEquals(listOf(Content.Type.Image, Content.Type.Audio, Content.Type.Video), media.map { it.type })
        val paths = media.map { assertIs<Source.Local>(it.source).path }
        assertEquals(listOf("Images", "Audio", "Video"), paths.map { it.parent.fileName.toString() })
        assertEquals(listOf("image", "voice", "video"), paths.map { it.readText() })
    }

    @Test
    fun `a question with a media file missing from the pack is left out`() {
        val pack = open(
            question(100, image("here.png"), answerItems = item("audio", "here.mp3")),
            question(200, image("gone.png")),
            question(300, text("Q"), answerItems = item("audio", "gone.mp3")),
            question(400, image("../content.xml")),
            files = mapOf("Images/here.png" to "i", "Audio/here.mp3" to "a"),
        )

        assertEquals(listOf(100), pack.questions().map { it.price })
    }

    @Test
    fun `remote media stay URLs and a malformed URL leaves its question out`() {
        val pack = open(
            question(100, item("image", "http://media.test/pic.png", isRef = false)),
            question(200, item("image", "not a url", isRef = false)),
        )

        val question = pack.questions().single()
        assertEquals(100, question.price)
        val media = assertIs<Content.Media>(question.contents.single())
        assertEquals(Content.Type.Image, media.type)
        // URL.equals resolves host names, so compare the text.
        assertEquals("http://media.test/pic.png", assertIs<Source.Remote>(media.source).url.toString())
    }

    @Test
    fun `a Point Answer is marked on the first image of the question`() {
        val pack = open(
            question(
                100,
                text("Where?") + image("first.png") + image("second.png"),
                answer = "0.66,0.5,1.79",
                params = point(deviation = "0.11"),
            ),
            files = mapOf("Images/first.png" to "1", "Images/second.png" to "2"),
        )

        val question = pack.questions().single()
        assertEquals(
            Answer.Point(image = question.contents[1] as Content.Media, x = 0.66, y = 0.5, aspectRatio = 1.79, deviation = 0.11),
            question.answer,
        )
    }

    @Test
    fun `a Point Answer without aspect ratio or deviation has default metadata and no radius`() {
        val pack = open(
            question(100, image("map.png"), answer = "0.2, 0.8", params = point(deviation = null)),
            files = mapOf("Images/map.png" to "m"),
        )

        val question = pack.questions().single()
        assertEquals(
            Answer.Point(image = question.contents.single() as Content.Media, x = 0.2, y = 0.8, aspectRatio = 1.0, deviation = 0.0),
            question.answer,
        )
    }

    @Test
    fun `a remote first image stays the Point Answer image and a missing local image is skipped`() {
        val pack = open(
            question(100, remoteImage("map") + image("second.png"), "0,1,2.5", params = point("NaN")),
            question(200, image("missing.png"), "0.1,0.2", params = point(null)),
            files = mapOf("Images/second.png" to "file"),
        )
        val q = pack.questions().single()
        val answer = assertIs<Answer.Point>(q.answer)
        assertEquals(q.contents.first(), answer.image)
        assertEquals("http://media.test/map.png", assertIs<Source.Remote>(answer.image.source).url.toString())
        assertEquals(2.5, answer.aspectRatio)
        assertEquals(0.0, answer.deviation)
    }

    @Test
    fun `a malformed Point Answer falls back to a simple text answer`() {
        listOf("somewhere left", "0.5", "0.1,0.2,1.5,9", "0,5;0,5", "NaN,0", "0,Infinity", "1.1,0").forEach { raw ->
            val pack = open(question(100, remoteImage("map"), answer = raw, params = point(deviation = "0.1")))

            val answer = assertIs<Answer.Simple>(pack.questions().single().answer, raw)
            assertEquals(listOf(raw), answer.right)
        }
    }

    @Test
    fun `a Point Answer on a question without an image leaves the question out`() {
        val pack = open(
            question(100, text("Q")),
            question(200, text("Where?"), answer = "0.5,0.5", params = point(deviation = "0.1")),
        )

        assertEquals(listOf(100), pack.questions().map { it.price })
    }

    @Test
    fun `a question of an unknown type is left out instead of failing the pack`() {
        val pack = open(question(100, text("Q")), question(1200, item(null, ""), type = "unknown"))

        assertEquals(listOf(100), pack.questions().map { it.price })
    }

    @Test
    fun `a pack with nothing playable fails to open`() {
        assertFailsWith<IllegalArgumentException> { open(question(100, image("gone.png"))) }
    }

    @Test
    fun `closing the pack deletes its extracted files`() {
        val pack = SiqPack.open(zip(listOf(question(100, image("pic.png"))), mapOf("Images/pic.png" to "i")))
        val file = assertIs<Source.Local>(assertIs<Content.Media>(pack.pack.questions().single().contents.single()).source).path

        pack.close()

        assertFalse(file.exists())
        assertFalse(file.parent.parent.exists())
    }

    @Test
    fun `a pack credits all of its authors, and opens without any`() {
        val twoAuthors = open(question(100, text("Q")), info = "<info><authors><author>A</author><author>B</author></authors></info>")
        val noAuthors = open(question(100, text("Q")), info = "")

        assertEquals("A, B", twoAuthors.author)
        assertEquals("", noAuthors.author)
    }

    @Test
    fun `select matches labels and displayed text in order including repeated and alternative answers`() {
        val params = """<param name="answerType">select</param>
            <param name="answerOptions">
              <param name="Б"><item>Кит</item></param>
              <param name="А"><item>Кит</item></param>
              <param name="В"><item>Дельфин</item></param>
              <param name="Г"><item>Акула</item></param>
            </param>"""
        val pack = open(
            question(100, text("Q"), "А", params = params),
            question(200, text("Q"), "Кит</answer><answer>В", params = params),
        )
        val (label, mixed) = pack.questions().map { assertIs<Answer.Select>(it.answer).options }
        assertEquals(listOf("Б", "А", "В", "Г"), label.map { it.name })
        assertEquals(listOf("Кит", "Кит", "Дельфин", "Акула"), label.map { it.answer })
        assertEquals(listOf(false, true, false, false), label.map { it.correct })
        assertEquals(listOf(true, true, true, false), mixed.map { it.correct })
    }

    @Test
    fun `select with missing or multiple items or no matching key is left out as a whole`() {
        fun options(items: String, key: String = "A") = question(200, text("Q"), key, params = """
            <param name="answerType">select</param><param name="answerOptions">
              <param name="A"><item>OK</item></param><param name="B">$items</param>
            </param>""")
        val pack = open(
            question(100, text("Q")), options(""), options(text("1") + text("2")),
            options(text("1"), "C"), options(image("secret.png")), options(remoteImage("secret")),
        )
        assertEquals(listOf(100), pack.questions().map { it.price })
    }

    @Test
    fun `an auction-only pack keeps modern options and points and legacy spoken scenarios`() {
        val options = """<param name="answerType">select</param>
            <param name="answerOptions"><param name="A"><item>One</item></param></param>"""
        val pack = open(
            question(100, item("video", "clip.mp4"), type = "stake", params = options),
            question(200, image("map.png"), "0.2,0.4", type = "stake", params = point(null)),
            legacyAuction("""<atom>Listen</atom><atom type="voice">@song.mp3</atom>
                <atom type="marker"/><atom>Explanation</atom>"""),
            files = mapOf("Audio/song.mp3" to "a", "Images/map.png" to "i", "Video/clip.mp4" to "v"),
        )
        val questions = pack.questions()
        assertEquals(listOf(100, 200, 300), questions.map { it.price })
        questions.forEach { assertIs<Question.Type.Stake>(it.type) }
        assertEquals(Content.Type.Video, assertIs<Content.Media>(questions[0].contents.single()).type)
        assertEquals("One", assertIs<Answer.Select>(questions[0].answer).options.single().answer)
        assertEquals(questions[1].contents.single(), assertIs<Answer.Point>(questions[1].answer).image)
        val (prompt, audio) = questions[2].contents
        assertEquals(Content.Text("Listen"), prompt)
        assertEquals(Content.Type.Audio, assertIs<Content.Media>(audio).type)
        assertEquals(2, questions[2].contents.size)
        assertEquals(Answer.Simple(listOf("A"), emptyList(), listOf(Content.Text("Explanation"))), questions[2].answer)
    }

    @Test
    fun `mixed packs keep private stakes and skip broken auctions without losing playable questions`() {
        val pack = open(
            question(100, text("Q")),
            question(200, text("Q"), type = "stakeAll"),
            legacyAuction("<atom>Q</atom>"),
            question(400, text(" "), type = "stake"),
            question(500, image("gone.png"), type = "stake"),
            question(600, text("Where?"), "0.2,0.4", type = "stake", params = point(null)),
            question(700, text("Q"), type = "stake", params = """<param name="answerType">select</param>"""),
            """<question price="800" type="stake"><scenario><atom>Q</atom></scenario></question>""",
            question(900, text("Q"), type = "stake"),
        )
        assertEquals(listOf(100, 200, 300, 900), pack.questions().map { it.price })
        assertIs<Question.Type.StakeAll>(pack.questions()[1].type)
        assertIs<Question.Type.Stake>(pack.questions()[2].type)
        assertIs<Answer.Simple>(pack.questions()[3].answer)
    }

    @Test
    fun `final aliases keep only playable original first questions in named themes`() {
        fun theme(name: String, body: String) = """<theme name="$name"><questions>$body</questions></theme>"""
        val fallback = question(999, text("never promote"))
        val valid = listOf(null, "", "simple", "stakeAll", "forAll").mapIndexed { index, type ->
            theme("Repeated", question(index, text("Q"), type = type,
                params = """<param name="completionMode">firstCorrect</param>""") + fallback)
        }.joinToString("")
        val invalid = theme("", fallback) + theme("Empty", "") +
            theme("Missing", question(10, image("gone.png")) + fallback) +
            theme("Auction", question(11, text("Q"), type = "stake") + fallback) +
            theme("Legacy auction", legacyAuction("<atom>Q</atom>") + fallback) +
            theme("Unknown", question(12, text("Q"), type = "unknown") + fallback) +
            listOf("noRisk", "forYourself", "sponsored", "secret", "secretPublicPrice", "secretNoQuestion", "cat", "bagcat")
                .joinToString("") { theme("Special", question(12, text("Q"), type = it) + fallback) } +
            theme("No right answer", """<question><scenario><atom>Q</atom></scenario></question>""" + fallback) +
            theme("No prompt", question(13, "") + fallback)
        val spot = question(5, remoteImage("map"), "0.2,0.4", params = point(null))
        val options = question(6, text("Q"), answer = "One", params = """<param name="answerType">select</param>
            <param name="answerOptions"><param name="A"><item>One</item></param></param>""")
        fun round(type: String, themes: String) = """<round name="R" type="$type"><themes>$themes</themes></round>"""
        val first = round("final", valid + invalid)
        val last = round("themeList", theme("Map", spot) + theme("Options", options))
        fun read(rounds: String) = SiqPack.open(zip(emptyList(), emptyMap(), xml =
            """<package name="p"><rounds>$rounds</rounds></package>""")).also(opened::add).pack
        val pack = read(first + round("final", invalid) + last)
        assertEquals(listOf("Final", "Final"), pack.rounds.map { it.type.name })
        assertEquals((0..6).toList(), pack.questions().map { it.price })
        pack.questions().forEach { assertEquals(Question.Type.Simple, it.type) }
        assertIs<Answer.Point>(pack.questions()[5].answer)
        assertEquals("One", assertIs<Answer.Select>(pack.questions()[6].answer).options.single().answer)
        val mixed = read(first + round("simple", theme("Regular", fallback)) + last)
        assertEquals(listOf("Final", "Simple", "Final"), mixed.rounds.map { it.type.name })
    }

    @Test
    fun `no risk aliases and all legacy scenarios split at the first marker without leaking answer media`() {
        val types = listOf(
            "simple", "auction", "sponsored", "noRisk", "forYourself", "cat", "bagcat",
            "secret", "secretPublicPrice", "forAll", "stakeAll",
        )
        val pack = open(*types.mapIndexed { index, type ->
            legacy(
                type = type, price = index + 1,
                atoms = """<atom>Prompt</atom><atom type="marker"/>
                    <atom type="image">@answer.png</atom><atom type="marker"/><atom>Explanation</atom>""",
            )
        }.toTypedArray(), files = mapOf("Images/answer.png" to "answer"))
        val questions = pack.questions()
        assertEquals(types.size, questions.size)
        assertEquals(Question.Type.Simple, questions[0].type)
        assertEquals(Question.Type.Stake, questions[1].type)
        questions.subList(2, 5).forEach { assertEquals(Question.Type.NoRisk, it.type) }
        questions.forEach { q ->
            assertEquals(listOf(Content.Text("Prompt")), q.contents)
            val answer = assertIs<Answer.Simple>(q.answer)
            assertEquals(listOf("A"), answer.right)
            assertEquals(Content.Type.Image, assertIs<Content.Media>(answer.contents.first()).type)
            assertEquals(Content.Text("Explanation"), answer.contents.last())
            assertEquals(2, answer.contents.size)
        }
        listOf("noRisk", "forYourself", "sponsored").forEach { type ->
            assertEquals(Question.Type.NoRisk, open(question(100, text("Q"), type = type)).questions().single().type)
        }
    }

    @Test
    fun `secret variants read parameters by name and award only needs neither question nor answer`() {
        val pack = open(
            question(100, text("Q"), type = "secret", params = """
                <param name="unrelated" type="numberSet"><numberSet minimum="1" maximum="2" step="1"/></param>
                <param name="theme">Override</param>
                <param name="price" type="numberSet"><numberSet minimum="150" maximum="450" step="100"/></param>
                <param name="selectionMode">any</param>"""),
            question(200, text("Q"), type = "secretPublicPrice", params = """<param name="theme"> </param>"""),
            """<question price="300" type="secretNoQuestion"><params>
                <param name="price" type="numberSet"><numberSet minimum="600" maximum="600"/></param>
                </params></question>""",
        )
        val types = pack.questions().map { assertIs<Question.Type.Secret>(it.type) }
        assertEquals(listOf(SecretVariant.Ordinary, SecretVariant.PublicPrice, SecretVariant.NoQuestion), types.map { it.variant })
        assertEquals("Override", types[0].themeOverride)
        assertEquals(false, types[0].exceptCurrent)
        assertEquals(Question.Type.Secret.PricingRule(150, 450, 100), types[0].pricingRule)
        assertEquals(null, types[1].themeOverride)
        assertEquals(true, types[1].exceptCurrent)
        assertEquals(null, types[1].pricingRule)
        assertEquals(Question.Type.Secret.PricingRule(600, 600, 0), types[2].pricingRule)
        assertEquals(emptyList(), pack.questions()[2].contents)
        assertEquals(Answer.Simple(emptyList(), emptyList()), pack.questions()[2].answer)
    }

    @Test
    fun `legacy cat and bagcat preserve nested theme self knows and cost parameters`() {
        val pack = open(
            legacy("cat", 100, params = """<param name="theme">Legacy</param><param name="cost">250</param>"""),
            legacy("bagcat", 200, params = """<param name="knows">before</param><param name="self">true</param>
                <param name="cost">[150;450]/100</param>"""),
            legacy("bagcat", 300, params = """<param name="knows">after</param><param name="self">false</param>
                <param name="cost">[200;800]</param>"""),
            legacy("bagcat", 400, params = """<param name="knows">never</param><param name="cost">0</param>""",
                atoms = "", right = ""),
        )
        val types = pack.questions().map { assertIs<Question.Type.Secret>(it.type) }
        assertEquals(listOf(SecretVariant.Ordinary, SecretVariant.PublicPrice, SecretVariant.Ordinary, SecretVariant.NoQuestion), types.map { it.variant })
        assertEquals(listOf(true, false, true, true), types.map { it.exceptCurrent })
        assertEquals("Legacy", types[0].themeOverride)
        assertEquals(listOf(
            Question.Type.Secret.PricingRule(250, 250, 0),
            Question.Type.Secret.PricingRule(150, 450, 100),
            Question.Type.Secret.PricingRule(200, 800, 0),
            Question.Type.Secret.PricingRule(0, 0, 0),
        ), types.map { it.pricingRule })
        assertEquals(Answer.Simple(emptyList(), emptyList()), pack.questions().last().answer)
    }

    @Test
    fun `invalid secret ranges leave modern and legacy playable neighbors intact`() {
        val legacyCosts = listOf("-1", "[450;150]", "[150;450]/-1", "[a;450]", "[0;999999999999999]", "[1;2]/999999999999", "150;450", "")
        val modernRanges = listOf(
            """minimum="-1" maximum="100" step="0" """,
            """minimum="500" maximum="100" step="0" """,
            """minimum="0" maximum="100" step="-1" """,
            """minimum="bad" maximum="100" step="1" """,
            """minimum="0" maximum="99999999999999" step="1" """,
            """minimum="0" maximum="100" step="NaN" """,
        )
        val pack = open(
            question(100, text("Q"), type = "secret"),
            *legacyCosts.map { legacy("bagcat", 200, params = """<param name="cost">$it</param>""") }.toTypedArray(),
            *modernRanges.map { question(300, text("Q"), type = "secretPublicPrice",
                params = """<param name="price" type="numberSet"><numberSet $it/></param>""") }.toTypedArray(),
            question(400, text("Q"), type = "secret", params = """<param name="price">bad</param>"""),
            legacy("bagcat", 500, params = """<param name="knows">unknown</param>"""),
            question(600, text("Q"), type = "secretNoQuestion", params = """
                <param name="price" type="numberSet"><numberSet minimum="10" maximum="20"/></param>"""),
        )
        assertEquals(listOf(100, 600), pack.questions().map { it.price })
    }

    @Test
    fun `award only packs open without any answer or prompt and ignore unused missing media`() {
        val modern = """<question price="100" type="secretNoQuestion"/>"""
        val legacy = legacy("bagcat", 200, params = """<param name="knows">never</param>""", atoms = "", right = "")
        val unusedMedia = """<question price="300" type="secretNoQuestion"><params>
            <param name="question"><item type="image" isRef="True">missing.png</item></param>
            <param name="answer"><item type="audio" isRef="True">missing.mp3</item></param>
            </params></question>"""
        listOf(modern, legacy, unusedMedia).forEach { xml ->
            val q = open(xml).questions().single()
            assertEquals(SecretVariant.NoQuestion, assertIs<Question.Type.Secret>(q.type).variant)
            assertEquals(emptyList(), q.contents)
            assertEquals(Answer.Simple(emptyList(), emptyList()), q.answer)
        }
    }

    @Test
    fun `for all reads completion mode while stakes for all stays distinct`() {
        val pack = open(
            question(100, text("Q"), type = "forAll"),
            question(200, text("Q"), type = "forAll", params = """<param name="completionMode">firstCorrect</param>"""),
            question(300, text("Q"), type = "forAll", params = """<param name="completionMode">unknown</param>"""),
            question(400, text("Q"), type = "stakeAll"),
        )
        assertEquals(listOf(Question.Type.ForAll(), Question.Type.ForAll(true), Question.Type.ForAll(), Question.Type.StakeAll),
            pack.questions().map { it.type })
    }

    @Test
    fun `each special type can be the only playable question in a pack`() {
        listOf("noRisk", "forYourself", "sponsored", "secret", "secretPublicPrice", "secretNoQuestion", "cat", "bagcat", "forAll", "stakeAll").forEach { type ->
            val xml = if (type == "cat" || type == "bagcat") legacy(type, 100) else question(100, text("Q"), type = type)
            val pack = open(xml)
            assertEquals(1, pack.rounds.size, type)
            assertEquals(1, pack.rounds.single().themes.size, type)
            assertEquals(100, pack.questions().single().price, type)
        }
    }

    @Test
    fun `special answer validation stays strict for spoken options and points`() {
        val types = listOf("noRisk", "secret", "secretPublicPrice", "forAll", "stakeAll")
        val options = """<param name="answerType">select</param>
            <param name="answerOptions"><param name="A"><item>One</item></param></param>"""
        types.forEach { type ->
            val pack = open(
                question(100, text("Q"), type = type),
                question(200, text("Q"), type = type, params = options),
                question(300, remoteImage("map"), "0.2,0.4", type = type, params = point(null)),
                question(400, text("Q"), type = type, answer = ""),
                """<question price="500" type="$type"><scenario><atom>Q</atom></scenario></question>""",
                question(600, text(" "), type = type),
                question(700, text("Q"), type = type, params = """<param name="answerType">select</param>"""),
                question(800, text("Q"), "0.2,0.4", type = type, params = point(null)),
                question(900, text("Q"), type = type, params = """<param name="answerType">select</param>
                    <param name="answerOptions"><param name="A"><item>One</item></param><param name="A"><item>Two</item></param></param>"""),
            )
            assertEquals(listOf(100, 200, 300), pack.questions().map { it.price }, type)
            assertIs<Answer.Simple>(pack.questions()[0].answer)
            assertIs<Answer.Select>(pack.questions()[1].answer)
            assertIs<Answer.Point>(pack.questions()[2].answer)
        }
    }

    @Test
    fun `duplicate theme names preserve special only themes and rounds independently`() {
        fun theme(body: String) = """<theme name="Repeated"><questions>$body</questions></theme>"""
        fun round(body: String) = """<round name="Repeated"><themes>$body</themes></round>"""
        val xml = """<package name="p"><rounds>${
            round(theme(question(100, text("Q"), type = "secret")) + theme(question(200, text("Q"), type = "forAll"))) +
                round(theme(question(300, text("Q"), type = "stakeAll")))
        }</rounds></package>"""
        val pack = SiqPack.open(zip(emptyList(), emptyMap(), xml = xml)).also(opened::add).pack
        assertEquals(listOf(2, 1), pack.rounds.map { it.themes.size })
        assertEquals(listOf(100, 200, 300), pack.questions().map { it.price })
    }

    private fun open(vararg questions: String, files: Map<String, String> = emptyMap(), info: String = AUTHOR_A) =
        SiqPack.open(zip(questions.toList(), files, info)).also(opened::add).pack

    private fun Package.questions() = rounds.flatMap { it.themes }.flatMap { it.questions }

    private fun zip(questions: List<String>, files: Map<String, String>, info: String = AUTHOR_A, xml: String = content(questions, info)): Path =
        Files.createTempFile(createTempDirectory("siq-source-"), "pack-", ".siq").also { zip ->
            ZipOutputStream(Files.newOutputStream(zip)).use { output ->
                (files + ("content.xml" to xml)).forEach { (name, contents) ->
                    output.putNextEntry(ZipEntry(name))
                    output.write(contents.toByteArray())
                    output.closeEntry()
                }
            }
        }

    private companion object {
        const val AUTHOR_A = "<info><authors><author>a</author></authors></info>"

        fun content(questions: List<String>, info: String) = """
            <?xml version="1.0" encoding="utf-8"?>
            <package name="p" version="5" xmlns="https://github.com/VladimirKhil/SI/blob/master/assets/siq_5.xsd">
              $info
              <rounds><round name="R"><themes><theme name="T"><questions>
                ${questions.joinToString("\n")}
              </questions></theme></themes></round></rounds>
            </package>
        """.trim()

        fun question(
            price: Int,
            items: String,
            answer: String = "A",
            type: String? = null,
            params: String = "",
            answerItems: String? = null,
        ) = """
            <question price="$price"${type?.let { " type=\"$it\"" }.orEmpty()}>
              <params>
                <param name="question" type="content">$items</param>
                ${answerItems?.let { "<param name=\"answer\" type=\"content\">$it</param>" }.orEmpty()}
                $params
              </params>
              <right><answer>$answer</answer></right>
            </question>
        """

        fun legacy(
            type: String,
            price: Int,
            params: String = "",
            atoms: String = "<atom>Q</atom>",
            right: String = "<right><answer>A</answer></right>",
        ) = """<question price="$price"><type name="$type">$params</type><scenario>$atoms</scenario>$right</question>"""

        fun legacyAuction(atoms: String) = """
            <question price="300">
              <type name="auction" />
              <scenario>$atoms</scenario>
              <right><answer>A</answer></right>
            </question>
        """

        fun point(deviation: String?) = "<param name=\"answerType\">point</param>" +
            deviation?.let { "<param name=\"answerDeviation\">$it</param>" }.orEmpty()

        fun item(type: String?, value: String, isRef: Boolean = true) =
            "<item${type?.let { " type=\"$it\"" }.orEmpty()}${if (isRef) " isRef=\"True\"" else ""}>$value</item>"

        fun text(value: String) = item(null, value, isRef = false)
        fun image(ref: String) = item("image", ref)
        fun remoteImage(name: String) = item("image", "http://media.test/$name.png", isRef = false)
    }
}
