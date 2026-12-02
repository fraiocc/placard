package cc.fraio.placard.core.condition

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.condition.ConditionRegistry
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import java.util.concurrent.ConcurrentHashMap

class ConditionRegistryImpl(
    private val placeholders: PlaceholderRegistryImpl,
    private val permissionChecker: (ViewerSession, String) -> Boolean,
    private val worldResolver: (ViewerSession) -> String?,
) : ConditionRegistry {
    private val factories = ConcurrentHashMap<String, (String) -> Condition>()

    init {
        register("true") { Condition { true } }
        register("false") { Condition { false } }
        register("permission") { node -> Condition { viewer -> permissionChecker(viewer, node) } }
        register("world") { world -> Condition { viewer -> worldResolver(viewer).equals(world, ignoreCase = true) } }
        register("placeholder") { expr -> parsePlaceholderCondition(expr) }
    }

    override fun register(id: String, factory: (args: String) -> Condition) {
        factories[id.lowercase()] = factory
    }

    override fun create(id: String, args: String): Condition? =
        factories[id.lowercase()]?.invoke(args)

    fun parse(expression: String): Condition {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) return Condition { true }
        return ConditionExpressionParser(trimmed, this).parse()
    }

    private fun parsePlaceholderCondition(expr: String): Condition {
        val ops = listOf("==", "!=", ">=", "<=", ">", "<")
        for (op in ops) {
            val idx = expr.indexOf(op)
            if (idx > 0) {
                val key = expr.substring(0, idx).trim()
                val expected = expr.substring(idx + op.length).trim()
                return Condition { viewer ->
                    val actual = placeholders.resolve(viewer, key)?.text ?: ""
                    compareValues(actual, expected, op)
                }
            }
        }
        return Condition { viewer ->
            val actual = placeholders.resolve(viewer, expr)?.text
            !actual.isNullOrEmpty() && !actual.equals("false", ignoreCase = true)
        }
    }

    private fun compareValues(actual: String, expected: String, op: String): Boolean {
        val actualNum = actual.toDoubleOrNull()
        val expectedNum = expected.toDoubleOrNull()
        if (actualNum != null && expectedNum != null && actualNum.isFinite() && expectedNum.isFinite()) {
            return when (op) {
                "==" -> actualNum == expectedNum
                "!=" -> actualNum != expectedNum
                ">" -> actualNum > expectedNum
                "<" -> actualNum < expectedNum
                ">=" -> actualNum >= expectedNum
                "<=" -> actualNum <= expectedNum
                else -> false
            }
        }
        return when (op) {
            "==" -> actual.equals(expected, ignoreCase = true)
            "!=" -> !actual.equals(expected, ignoreCase = true)
            else -> false
        }
    }
}

private class ConditionExpressionParser(
    private val input: String,
    private val registry: ConditionRegistryImpl,
) {
    private var pos = 0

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
            return !parseNot()
        }
        return parsePrimary()
    }

    private fun parsePrimary(): Condition {
        skipWhitespace()
        if (pos < input.length && input[pos] == '(') {
            pos++
            val inner = parseOr()
            skipWhitespace()
            if (pos < input.length && input[pos] == ')') pos++
            return inner
        }

        val start = pos
        while (pos < input.length && input[pos] != ')' && !isLogicalOperatorAhead()) {
            pos++
        }
        val atom = input.substring(start, pos).trim()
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
        if (pos > 0 && !input[pos - 1].isWhitespace() && input[pos - 1] != '(') return false
        if (!input.regionMatches(pos, kw, 0, kw.length, ignoreCase = true)) return false
        val end = pos + kw.length
        return end >= input.length || input[end].isWhitespace() || input[end] == '('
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
}
