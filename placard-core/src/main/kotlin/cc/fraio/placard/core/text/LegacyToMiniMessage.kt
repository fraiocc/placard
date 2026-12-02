package cc.fraio.placard.core.text

object LegacyToMiniMessage {
    private val HEX_AMPERSAND = Regex("&#([0-9a-fA-F]{6})")
    private val HEX_SPIGOT = Regex("[&§][xX](?:[&§]([0-9a-fA-F])){6}")
    private val LEGACY_CODE = Regex("[&§]([0-9a-fA-Fk-oK-OrR])")

    private val CODE_MAP = mapOf(
        '0' to "<black>",
        '1' to "<dark_blue>",
        '2' to "<dark_green>",
        '3' to "<dark_aqua>",
        '4' to "<dark_red>",
        '5' to "<dark_purple>",
        '6' to "<gold>",
        '7' to "<gray>",
        '8' to "<dark_gray>",
        '9' to "<blue>",
        'a' to "<green>",
        'b' to "<aqua>",
        'c' to "<red>",
        'd' to "<light_purple>",
        'e' to "<yellow>",
        'f' to "<white>",
        'k' to "<obfuscated>",
        'l' to "<bold>",
        'm' to "<strikethrough>",
        'n' to "<underlined>",
        'o' to "<italic>",
        'r' to "<reset>",
    )

    fun convert(input: String): String {
        if (input.indexOf('&') < 0 && input.indexOf('§') < 0) return input

        var result = if (input.contains("&#")) {
            HEX_AMPERSAND.replace(input) { "<#${it.groupValues[1]}>" }
        } else {
            input
        }
        if (result.contains("&x", ignoreCase = true) || result.contains("§x", ignoreCase = true)) {
            result = HEX_SPIGOT.replace(result) { match ->
                val raw = match.value
                val hex = buildString(6) {
                    for (i in 3 until raw.length step 2) {
                        append(raw[i])
                    }
                }
                "<#$hex>"
            }
        }
        return LEGACY_CODE.replace(result) { match ->
            val code = match.groupValues[1][0].lowercaseChar()
            CODE_MAP[code] ?: match.value
        }
    }
}
