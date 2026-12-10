package cc.fraio.placard.core.condition

import cc.fraio.placard.api.condition.Condition

internal class ConditionExpressionParser(
    private val input: String,
    private val registry: ConditionRegistryImpl,
) {
    private var pos = 0
    private var depth = 0

    fun parse(): Condition = parseOr()

    private fun parseOr(): Condition {
        var left = parseAnd()
        while (consumeKeyword("or") || consumeSymbol("||")) {
            left = left or parseAnd()
        }
        return left
    }

    private fun parseAnd(): Condition {
        var left = parseNot()
        while (consumeKeyword("and") || consumeSymbol("&&")) {
            left = left and parseNot()
        }
        return left
    }

    private fun parseNot(): Condition {
        skipWhitespace()
        if (consumeSymbol("!") || consumeKeyword("not")) {
            if (depth >= MAX_DEPTH) return Condition { false }
            depth++
            val inner = parseNot()
            depth--
            return !inner
        }
        return parsePrimary()
    }

    private fun parsePrimary(): Condition {
        skipWhitespace()
        if (pos < input.length && input[pos] == '(') {
            if (depth >= MAX_DEPTH) return Condition { false }
            pos++
            depth++
            val inner = parseOr()
            depth--
            skipWhitespace()
            if (pos < input.length && input[pos] == ')') pos++
            return inner
        }

        val start = pos
        var inQuote = '\u0000'
        while (pos < input.length) {
            val ch = input[pos]
            if (inQuote != '\u0000') {
                if (ch == '\\' && pos + 1 < input.length) {
                    pos += 2
                    continue
                }
                if (ch == inQuote) inQuote = '\u0000'
                pos++
                continue
            }
            if (ch == '"' || ch == '\'') {
                inQuote = ch
                pos++
                continue
            }
            if (ch == ')' || isLogicalOperatorAhead()) break
            pos++
        }
        val atom = input.substring(start, pos).trim()
        if (atom.isEmpty()) return Condition { false }
        if (atom.startsWith('%')) {
            return registry.create("placeholder", atom) ?: Condition { false }
        }
        val colonIdx = atom.indexOf(':')
        if (colonIdx > 0) {
            val id = atom.substring(0, colonIdx).trim()
            val args = atom.substring(colonIdx + 1).trim()
            return registry.create(id, args) ?: Condition { false }
        }
        return registry.create(atom, "") ?: Condition { false }
    }

    private fun isLogicalOperatorAhead(): Boolean {
        if (input.startsWith("&&", pos) || input.startsWith("||", pos)) return true
        return peekKeyword("and") || peekKeyword("or")
    }

    private fun peekKeyword(kw: String): Boolean {
        if (pos > 0) {
            val prev = input[pos - 1]
            if (!prev.isWhitespace() && prev != '(' && prev != ')') return false
        }
        if (!input.regionMatches(pos, kw, 0, kw.length, ignoreCase = true)) return false
        val end = pos + kw.length
        if (end >= input.length) return true
        val next = input[end]
        return next.isWhitespace() || next == '(' || next == '!'
    }

    private fun consumeKeyword(kw: String): Boolean {
        skipWhitespace()
        if (!peekKeyword(kw)) return false
        pos += kw.length
        return true
    }

    private fun consumeSymbol(sym: String): Boolean {
        skipWhitespace()
        if (!input.startsWith(sym, pos)) return false
        pos += sym.length
        return true
    }

    private fun skipWhitespace() {
        while (pos < input.length && input[pos].isWhitespace()) pos++
    }

    private companion object {
        const val MAX_DEPTH = 32
    }
}
