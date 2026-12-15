package com.sick.siq.mapper

import com.sick.model.*
import io.github.oshai.kotlinlogging.KotlinLogging
import com.sick.siq.xml.model.Package as XmlPackage
import com.sick.siq.xml.model.Round as XmlRound
import com.sick.siq.xml.model.Theme as XmlTheme

private val logger = KotlinLogging.logger {}

/** Maps the pack, leaving out (and logging) every question the host cannot play; media are looked up in [files]. */
internal fun XmlPackage.toDomain(files: PackFiles) = Package(
    name = name,
    logo = "",
    tags = tags?.tag ?: emptyList(),
    author = info?.authors?.author.orEmpty().joinToString(", "),
    rounds = rounds?.round?.map { it.toDomain(files) } ?: emptyList()
)

private fun XmlRound.toDomain(files: PackFiles): Round {
    val final = type == "final" || type == "themeList"
    return Round(
        name = name,
        type = if (final) RoundType.Final else RoundType.Simple,
        themes = themes?.theme.orEmpty().mapNotNull { theme ->
            if (final && theme.name.isNullOrBlank()) return@mapNotNull null
            theme.toDomain(name, files, final)
        },
    )
}

private fun XmlTheme.toDomain(round: String, files: PackFiles, final: Boolean) = Theme(
    name = name,
    // Choose before mapping. A broken first question must never promote the second.
    questions = questions?.question.orEmpty().let { if (final) it.take(1) else it }.mapNotNull { question ->
        try {
            question.toDomain(files, final)
        } catch (e: UnplayableQuestion) {
            logger.warn { "Skipped question: round \"$round\", theme \"$name\", price ${question.price}: ${e.message}" }
            null
        }
    },
)
