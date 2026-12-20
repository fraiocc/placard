package cc.fraio.placard.core.condition

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.condition.ConditionRegistry
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import java.util.UUID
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
        register("any_permission") { raw ->
            val nodes = splitCsv(raw)
            if (nodes.isEmpty()) Condition { false }
            else Condition { viewer -> nodes.any { permissionChecker(viewer, it) } }
        }
        register("all_permissions") { raw ->
            val nodes = splitCsv(raw)
            if (nodes.isEmpty()) Condition { true }
            else Condition { viewer -> nodes.all { permissionChecker(viewer, it) } }
        }
        register("world") { raw -> parseWorldCondition(raw) }
        register("player") { raw ->
            val names = splitCsv(raw).mapTo(HashSet()) { it.lowercase() }
            if (names.isEmpty()) Condition { false }
            else Condition { viewer -> viewer.name.lowercase() in names }
        }
        register("uuid") { raw ->
            val uuids = splitCsv(raw).mapNotNullTo(HashSet()) { runCatching { UUID.fromString(it) }.getOrNull() }
            if (uuids.isEmpty()) Condition { false }
            else Condition { viewer -> viewer.uuid in uuids }
        }
        register("profile") { raw ->
            val ids = splitCsv(raw).mapTo(HashSet()) { it.lowercase() }
            if (ids.isEmpty()) Condition { false }
            else Condition { viewer -> viewer.activeProfile?.id?.lowercase() in ids }
        }
        register("surface") { raw ->
            val surfaceId = raw.trim().lowercase()
            if (surfaceId.isEmpty()) Condition { false }
            else Condition { viewer -> viewer.isSurfaceEnabled(surfaceId) }
        }
        register("protocol") { raw -> parseProtocolCondition(raw) }
        register("client") { raw -> parseClientCondition(raw) }
        register("placeholder") { expr -> parsePlaceholderCondition(expr) }
    }

    override fun register(id: String, factory: (args: String) -> Condition) {
        factories[id.lowercase()] = factory
    }

    override fun unregister(id: String): Boolean = factories.remove(id.lowercase()) != null

    override fun create(id: String, args: String): Condition? =
        factories[id.lowercase()]?.invoke(args)

    override fun parse(expression: String): Condition {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) return Condition { true }
        return ConditionExpressionParser(trimmed, this).parse()
    }

    private fun parseWorldCondition(raw: String): Condition {
        val entries = splitCsv(raw)
        if (entries.isEmpty()) return Condition { false }
        val exact = HashSet<String>()
        val patterns = ArrayList<Regex>()
        for (entry in entries) {
            if (entry.contains('*')) {
                var stars = 0
                var prevStar = false
                val regexStr = buildString {
                    append('^')
                    for (ch in entry) {
                        if (ch == '*') {
                            if (!prevStar) {
                                stars++
                                if (stars > MAX_WORLD_WILDCARDS) break
                                append(".*")
                                prevStar = true
                            }
                        } else {
                            prevStar = false
                            append(Regex.escape(ch.toString()))
                        }
                    }
                    append('$')
                }
                if (stars <= MAX_WORLD_WILDCARDS) {
                    patterns += Regex(regexStr, RegexOption.IGNORE_CASE)
                }
            } else {
                exact += entry.lowercase()
            }
        }
        if (patterns.isEmpty()) {
            return if (exact.size == 1) {
                val single = exact.first()
                Condition { viewer -> worldResolver(viewer).equals(single, ignoreCase = true) }
            } else {
                Condition { viewer -> worldResolver(viewer)?.lowercase() in exact }
            }
        }
        return Condition { viewer ->
            val w = worldResolver(viewer) ?: return@Condition false
            w.lowercase() in exact || patterns.any { it.matches(w) }
        }
    }

    private fun parseProtocolCondition(raw: String): Condition {
        val trimmed = raw.trim()
        val rangeIdx = trimmed.indexOf("..")
        if (rangeIdx > 0) {
            val a = trimmed.substring(0, rangeIdx).trim().toIntOrNull() ?: return Condition { false }
            val b = trimmed.substring(rangeIdx + 2).trim().toIntOrNull() ?: return Condition { false }
            val lo = minOf(a, b)
            val hi = maxOf(a, b)
            return Condition { viewer -> viewer.capabilities.protocolVersion in lo..hi }
        }
        val ops = listOf(">=", "<=", "!=", "==", ">", "<")
        for (op in ops) {
            if (trimmed.startsWith(op)) {
                val target = trimmed.substring(op.length).trim().toIntOrNull() ?: return Condition { false }
                return Condition { viewer ->
                    val v = viewer.capabilities.protocolVersion
                    when (op) {
                        ">=" -> v >= target
                        "<=" -> v <= target
                        "!=" -> v != target
                        "==" -> v == target
                        ">" -> v > target
                        "<" -> v < target
                        else -> false
                    }
                }
            }
        }
        val exact = trimmed.toIntOrNull() ?: return Condition { false }
        return Condition { viewer -> viewer.capabilities.protocolVersion == exact }
    }

    private fun parseClientCondition(raw: String): Condition = when (raw.trim().lowercase()) {
        "objects", "object_components" -> Condition { it.capabilities.supportsObjectComponents }
        "display", "display_entities" -> Condition { it.capabilities.supportsDisplayEntities }
        "number_format" -> Condition { it.capabilities.supportsNumberFormat }
        "list_order" -> Condition { it.capabilities.supportsListOrder }
        "nametag_distance", "name_tag_distance" -> Condition { it.capabilities.supportsNameTagDistanceAttribute }
        else -> Condition { false }
    }

    private fun parsePlaceholderCondition(expr: String): Condition {
        val opMatch = findOperator(expr)
        if (opMatch != null) {
            val rawKey = stripPercent(expr.substring(0, opMatch.start).trim())
            val op = opMatch.op
            val rawExpected = unquote(expr.substring(opMatch.end).trim())
            val dynamicExpectedKey = extractPercentKey(rawExpected)

            if (op == "matches" || op == "regex") {
                if (rawExpected.length > MAX_REGEX_LENGTH) return Condition { false }
                val regex = runCatching { Regex(rawExpected) }.getOrNull() ?: return Condition { false }
                return Condition { viewer ->
                    val actual = placeholders.resolve(viewer, rawKey)?.text ?: ""
                    val boundedInput = if (actual.length > MAX_REGEX_INPUT) actual.substring(0, MAX_REGEX_INPUT) else actual
                    try {
                        regex.containsMatchIn(BoundedCharSequence(boundedInput, MAX_REGEX_STEPS))
                    } catch (_: RegexStepLimitExceeded) {
                        false
                    }
                }
            }
            if (op == "in") {
                val set = splitCsv(rawExpected).mapTo(HashSet()) { it.lowercase() }
                return Condition { viewer ->
                    val actual = placeholders.resolve(viewer, rawKey)?.text ?: ""
                    actual.lowercase() in set
                }
            }
            if (op == "between") {
                val range = parseRange(rawExpected) ?: return Condition { false }
                val (min, max) = range
                return Condition { viewer ->
                    val actual = placeholders.resolve(viewer, rawKey)?.text?.toDoubleOrNull() ?: return@Condition false
                    actual.isFinite() && actual in min..max
                }
            }
            if (dynamicExpectedKey != null) {
                return Condition { viewer ->
                    val actual = placeholders.resolve(viewer, rawKey)?.text ?: ""
                    val expected = placeholders.resolve(viewer, dynamicExpectedKey)?.text ?: ""
                    compareValues(actual, expected, op)
                }
            }
            val expectedNum = rawExpected.toDoubleOrNull()?.takeIf { it.isFinite() }
            return Condition { viewer ->
                val actual = placeholders.resolve(viewer, rawKey)?.text ?: ""
                compareValues(actual, rawExpected, op, expectedNum, preParsed = true)
            }
        }
        val key = stripPercent(expr.trim())
        return Condition { viewer ->
            val actual = placeholders.resolve(viewer, key)?.text
            !actual.isNullOrEmpty() && !actual.equals("false", ignoreCase = true)
        }
    }

    private fun compareValues(
        actual: String,
        expected: String,
        op: String,
        preParsedExpected: Double? = null,
        preParsed: Boolean = false,
    ): Boolean {
        when (op) {
            "contains", "~=" -> return actual.contains(expected, ignoreCase = true)
            "startswith", "^=" -> return actual.startsWith(expected, ignoreCase = true)
            "endswith", "$=" -> return actual.endsWith(expected, ignoreCase = true)
        }
        val expectedNum = if (preParsed) preParsedExpected else expected.toDoubleOrNull()
        val actualNum = if (expectedNum != null) actual.toDoubleOrNull() else null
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

    private fun findOperator(expr: String): OpMatch? {
        var inQuote = '\u0000'
        var i = 0
        while (i < expr.length) {
            val ch = expr[i]
            if (inQuote != '\u0000') {
                if (ch == '\\' && i + 1 < expr.length) {
                    i += 2
                    continue
                }
                if (ch == inQuote) inQuote = '\u0000'
                i++
                continue
            }
            if (ch == '"' || ch == '\'') {
                inQuote = ch
                i++
                continue
            }
            for (sym in SYMBOL_OPS) {
                if (i > 0 && expr.startsWith(sym, i)) {
                    return OpMatch(i, i + sym.length, sym)
                }
            }
            if (i > 0 && expr[i - 1].isWhitespace()) {
                for (kw in KEYWORD_OPS) {
                    val end = i + kw.length
                    if (end < expr.length &&
                        expr.regionMatches(i, kw, 0, kw.length, ignoreCase = true) &&
                        expr[end].isWhitespace()
                    ) {
                        return OpMatch(i, end, kw)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun stripPercent(raw: String): String =
        if (raw.length >= 3 && raw.startsWith('%') && raw.endsWith('%')) raw.substring(1, raw.length - 1) else raw

    private fun extractPercentKey(raw: String): String? =
        if (raw.length >= 3 && raw.startsWith('%') && raw.endsWith('%')) raw.substring(1, raw.length - 1) else null

    private fun unquote(raw: String): String {
        if (raw.length >= 2 && ((raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith('\'') && raw.endsWith('\'')))) {
            return raw.substring(1, raw.length - 1).replace("\\\"", "\"").replace("\\'", "'")
        }
        return raw
    }

    private fun splitCsv(raw: String): List<String> =
        raw.split(',').map { unquote(it.trim()) }.filter { it.isNotEmpty() }

    private fun parseRange(raw: String): Pair<Double, Double>? {
        val parts = if (raw.contains("..")) raw.split("..", limit = 2) else raw.split(',', limit = 2)
        if (parts.size != 2) return null
        val a = parts[0].trim().toDoubleOrNull() ?: return null
        val b = parts[1].trim().toDoubleOrNull() ?: return null
        if (!a.isFinite() || !b.isFinite()) return null
        return if (a <= b) a to b else b to a
    }

    private class OpMatch(val start: Int, val end: Int, val op: String)

    private class RegexStepLimitExceeded : RuntimeException(null, null, false, false)

    private class BoundedCharSequence(
        private val delegate: CharSequence,
        private val maxOps: Int,
        private val ops: IntArray = IntArray(1),
    ) : CharSequence {
        override val length: Int get() = delegate.length

        override fun get(index: Int): Char {
            if (++ops[0] > maxOps) throw RegexStepLimitExceeded()
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BoundedCharSequence(delegate.subSequence(startIndex, endIndex), maxOps, ops)

        override fun toString(): String = delegate.toString()
    }

    private companion object {
        const val MAX_WORLD_WILDCARDS = 8
        const val MAX_REGEX_LENGTH = 128
        const val MAX_REGEX_INPUT = 256
        const val MAX_REGEX_STEPS = 4096
        val SYMBOL_OPS = arrayOf("==", "!=", ">=", "<=", "~=", "^=", "$=", ">", "<")
        val KEYWORD_OPS = arrayOf("contains", "startswith", "endswith", "matches", "regex", "between", "in")
    }
}
