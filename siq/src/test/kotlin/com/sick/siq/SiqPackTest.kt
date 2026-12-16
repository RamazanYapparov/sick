package com.sick.siq

import com.sick.model.Answer
import com.sick.model.Content
import com.sick.model.Content.Media.Source
import com.sick.model.Package
import com.sick.model.Question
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
        val pack = open(question(100, text("Q")), question(1200, item(null, ""), type = "secretNoQuestion"))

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
    fun `mixed packs skip private stakes and broken auctions without losing playable questions`() {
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
        assertEquals(listOf(100, 300, 900), pack.questions().map { it.price })
        assertIs<Question.Type.Stake>(pack.questions()[1].type)
        assertIs<Answer.Simple>(pack.questions()[2].answer)
    }

    @Test
    fun `final aliases keep only playable original first questions in named themes`() {
        fun theme(name: String, body: String) = """<theme name="$name"><questions>$body</questions></theme>"""
        val fallback = question(999, text("never promote"))
        val valid = listOf(null, "", "simple", "stakeAll", "forAll").mapIndexed { index, type ->
            theme("Repeated", question(index, text("Q"), type = type) + fallback)
        }.joinToString("")
        val invalid = theme("", fallback) + theme("Empty", "") +
            theme("Missing", question(10, image("gone.png")) + fallback) +
            theme("Auction", question(11, text("Q"), type = "stake") + fallback) +
            theme("Legacy auction", legacyAuction("<atom>Q</atom>") + fallback) +
            theme("Unknown", question(12, text("Q"), type = "unknown") + fallback) +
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
        assertIs<Answer.Point>(pack.questions()[5].answer)
        assertEquals("One", assertIs<Answer.Select>(pack.questions()[6].answer).options.single().answer)
        val mixed = read(first + round("simple", theme("Regular", fallback)) + last)
        assertEquals(listOf("Final", "Simple", "Final"), mixed.rounds.map { it.type.name })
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
