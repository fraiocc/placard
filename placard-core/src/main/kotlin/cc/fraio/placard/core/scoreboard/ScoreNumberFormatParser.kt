package cc.fraio.placard.core.scoreboard

import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.text.TemplateCompiler
import cc.fraio.placard.core.packet.ScoreNumberFormat

data class ParsedNumberFormat(
    val staticFormat: ScoreNumberFormat?,
    val fixedTemplate: Template?,
) {
    val isStatic: Boolean
        get() = fixedTemplate == null || fixedTemplate.isStatic
}

object ScoreNumberFormatParser {
    fun parse(
        raw: String,
        compiler: TemplateCompiler,
        fallback: ScoreNumberFormat = ScoreNumberFormat.Default,
    ): ParsedNumberFormat {
        val trimmed = raw.trim()
        if (trimmed.startsWith("fixed:", ignoreCase = true)) {
            return ParsedNumberFormat(
                staticFormat = null,
                fixedTemplate = compiler.compile(trimmed.substringAfter(':')),
            )
        }
        val staticFormat = when {
            trimmed.equals("blank", ignoreCase = true) -> ScoreNumberFormat.Blank
            trimmed.equals("default", ignoreCase = true) -> ScoreNumberFormat.Default
            else -> fallback
        }
        return ParsedNumberFormat(staticFormat = staticFormat, fixedTemplate = null)
    }
}
