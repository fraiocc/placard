package cc.fraio.placard.core.text

object LegacyToMiniMessage {
    fun convert(input: String): String {
        val len = input.length
        if (len < 2) return input
        var firstMarker = -1
        for (i in 0 until len - 1) {
            val c = input[i]
            if (c == '&' || c == '§') {
                firstMarker = i
                break
            }
        }
        if (firstMarker < 0) return input

        var sb: StringBuilder? = null
        var i = firstMarker
        while (i < len) {
            val c = input[i]
            if ((c == '&' || c == '§') && i + 1 < len) {
                val next = input[i + 1]
                if (c == '&' && next == '#' && i + 7 < len && isHex6(input, i + 2)) {
                    val out = sb ?: StringBuilder(len + 16).also {
                        it.append(input, 0, i)
                        sb = it
                    }
                    out.append("<#")
                    out.append(input, i + 2, i + 8)
                    out.append('>')
                    i += 8
                    continue
                }
                if ((next == 'x' || next == 'X') && i + 13 < len && isSpigotHex(input, i + 2)) {
                    val out = sb ?: StringBuilder(len + 16).also {
                        it.append(input, 0, i)
                        sb = it
                    }
                    out.append("<#")
                    var k = i + 3
                    while (k <= i + 13) {
                        out.append(input[k])
                        k += 2
                    }
                    out.append('>')
                    i += 14
                    continue
                }
                val tag = legacyTag(next)
                if (tag != null) {
                    val out = sb ?: StringBuilder(len + 16).also {
                        it.append(input, 0, i)
                        sb = it
                    }
                    out.append(tag)
                    i += 2
                    continue
                }
            }
            sb?.append(c)
            i++
        }
        return sb?.toString() ?: input
    }

    private fun isHex(c: Char): Boolean =
        (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')

    private fun isHex6(s: String, start: Int): Boolean {
        for (j in 0 until 6) {
            if (!isHex(s[start + j])) return false
        }
        return true
    }

    private fun isSpigotHex(s: String, start: Int): Boolean {
        for (j in 0 until 6) {
            val m = s[start + j * 2]
            if (m != '&' && m != '§') return false
            if (!isHex(s[start + j * 2 + 1])) return false
        }
        return true
    }

    private fun legacyTag(code: Char): String? = when (code) {
        '0' -> "<black>"
        '1' -> "<dark_blue>"
        '2' -> "<dark_green>"
        '3' -> "<dark_aqua>"
        '4' -> "<dark_red>"
        '5' -> "<dark_purple>"
        '6' -> "<gold>"
        '7' -> "<gray>"
        '8' -> "<dark_gray>"
        '9' -> "<blue>"
        'a', 'A' -> "<green>"
        'b', 'B' -> "<aqua>"
        'c', 'C' -> "<red>"
        'd', 'D' -> "<light_purple>"
        'e', 'E' -> "<yellow>"
        'f', 'F' -> "<white>"
        'k', 'K' -> "<obfuscated>"
        'l', 'L' -> "<bold>"
        'm', 'M' -> "<strikethrough>"
        'n', 'N' -> "<underlined>"
        'o', 'O' -> "<italic>"
        'r', 'R' -> "<reset>"
        else -> null
    }
}
