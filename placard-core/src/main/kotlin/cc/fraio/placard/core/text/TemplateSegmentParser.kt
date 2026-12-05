package cc.fraio.placard.core.text

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.condition.ConditionRegistryImpl

internal sealed interface TemplateSegment {
    data class Literal(val text: String) : TemplateSegment
    data class Fallback(val segments: List<TemplateSegment>) : TemplateSegment
    data class Conditional(val condition: Condition, val segments: List<TemplateSegment>) : TemplateSegment
}

internal class TemplateSegmentParser(
    private val conditions: ConditionRegistryImpl,
) {
    fun parse(input: String, start: Int = 0, end: Int = input.length, depth: Int = 0): List<TemplateSegment> {
        if (depth >= MAX_SEGMENT_DEPTH) {
            return if (start < end) listOf(TemplateSegment.Literal(input.substring(start, end))) else emptyList()
        }
        val segments = mutableListOf<TemplateSegment>()
        var pos = start
        while (pos < end) {
            val nextCond = input.indexOf(COND_OPEN, pos).takeIf { it in pos until end } ?: -1
            val nextFallback = input.indexOf(FALLBACK_OPEN, pos).takeIf { it in pos until end } ?: -1
            val nextTag = when {
                nextCond < 0 -> nextFallback
                nextFallback < 0 -> nextCond
                else -> minOf(nextCond, nextFallback)
            }
            if (nextTag < 0) {
                segments += TemplateSegment.Literal(input.substring(pos, end))
                break
            }
            if (nextTag > pos) {
                segments += TemplateSegment.Literal(input.substring(pos, nextTag))
            }
            if (nextTag == nextFallback) {
                val bodyStart = nextTag + FALLBACK_OPEN.length
                val closeIdx = input.indexOf(FALLBACK_CLOSE, bodyStart).takeIf { it in bodyStart until end }
                if (closeIdx == null) {
                    segments += TemplateSegment.Literal(FALLBACK_OPEN)
                    pos = bodyStart
                } else {
                    segments += TemplateSegment.Fallback(parse(input, bodyStart, closeIdx, depth + 1))
                    pos = closeIdx + FALLBACK_CLOSE.length
                }
            } else {
                val exprStart = nextTag + COND_OPEN.length
                val tagEnd = findCondTagEnd(input, exprStart, end)
                val closeIdx = tagEnd?.let { findMatchingCloseCond(input, it.second + 1, end) } ?: -1
                if (tagEnd == null || closeIdx < 0) {
                    segments += TemplateSegment.Literal(COND_OPEN)
                    pos = exprStart
                } else {
                    val (expr, gtIdx) = tagEnd
                    segments += TemplateSegment.Conditional(
                        condition = conditions.parse(expr),
                        segments = parse(input, gtIdx + 1, closeIdx, depth + 1),
                    )
                    pos = closeIdx + COND_CLOSE.length
                }
            }
        }
        return segments
    }

    fun appendSegments(
        segments: List<TemplateSegment>,
        context: RenderContext,
        subject: ViewerSession,
        out: StringBuilder,
    ) {
        for (segment in segments) {
            when (segment) {
                is TemplateSegment.Literal -> out.append(segment.text)
                is TemplateSegment.Fallback -> {
                    if (!context.viewer.capabilities.supportsObjectComponents) {
                        appendSegments(segment.segments, context, subject, out)
                    }
                }
                is TemplateSegment.Conditional -> {
                    if (segment.condition.evaluate(subject)) {
                        appendSegments(segment.segments, context, subject, out)
                    }
                }
            }
        }
    }

    private fun findCondTagEnd(input: String, exprStart: Int, limit: Int): Pair<String, Int>? {
        if (exprStart >= limit) return null
        val first = input[exprStart]
        if (first == '\'' || first == '"') {
            val endQuote = input.indexOf(first, exprStart + 1)
            if (endQuote < 0 || endQuote >= limit) return null
            var closeIdx = endQuote + 1
            while (closeIdx < limit && input[closeIdx].isWhitespace()) closeIdx++
            if (closeIdx >= limit || input[closeIdx] != '>') return null
            return input.substring(exprStart + 1, endQuote) to closeIdx
        }

        var i = exprStart
        var atomHasOp = false
        while (i < limit) {
            val c = input[i]
            when {
                c == '(' || c == '!' -> {
                    atomHasOp = false
                    i++
                }
                input.startsWith("&&", i) || input.startsWith("||", i) -> {
                    atomHasOp = false
                    i += 2
                }
                matchesKeyword(input, i, "and") -> {
                    atomHasOp = false
                    i += 3
                }
                matchesKeyword(input, i, "or") -> {
                    atomHasOp = false
                    i += 2
                }
                matchesKeyword(input, i, "not") -> {
                    atomHasOp = false
                    i += 3
                }
                input.startsWith(">=", i) || input.startsWith("<=", i) ||
                    input.startsWith("==", i) || input.startsWith("!=", i) -> {
                    atomHasOp = true
                    i += 2
                }
                c == '<' -> {
                    atomHasOp = true
                    i++
                }
                c == '>' -> {
                    if (!atomHasOp && isComparisonGreaterThan(input, i, limit)) {
                        atomHasOp = true
                        i++
                    } else {
                        return input.substring(exprStart, i) to i
                    }
                }
                else -> i++
            }
        }
        return null
    }

    private fun isComparisonGreaterThan(input: String, gtIndex: Int, limit: Int): Boolean {
        var j = gtIndex + 1
        while (j < limit && input[j].isWhitespace()) j++
        val valStart = j
        while (j < limit && !input[j].isWhitespace() && input[j] != '>' && input[j] != '<' && input[j] != ')') {
            j++
        }
        if (j == valStart || j >= limit) return false
        if (input[j] == '>' || input[j] == ')') return true
        val value = input.substring(valStart, j)
        if (value.toDoubleOrNull() == null) return false
        while (j < limit && input[j].isWhitespace()) j++
        if (j >= limit) return false
        return input[j] == '>' ||
            input[j] == ')' ||
            input.startsWith("&&", j) ||
            input.startsWith("||", j) ||
            matchesKeyword(input, j, "and") ||
            matchesKeyword(input, j, "or")
    }

    private fun matchesKeyword(input: String, pos: Int, kw: String): Boolean {
        if (pos > 0 && !input[pos - 1].isWhitespace() && input[pos - 1] != '(') return false
        if (!input.regionMatches(pos, kw, 0, kw.length, ignoreCase = true)) return false
        val end = pos + kw.length
        return end >= input.length || input[end].isWhitespace() || input[end] == '('
    }

    private fun findMatchingCloseCond(input: String, bodyStart: Int, end: Int): Int {
        var depth = 1
        var i = bodyStart
        while (i < end) {
            val nextOpen = input.indexOf(COND_OPEN, i).takeIf { it in i until end } ?: -1
            val nextClose = input.indexOf(COND_CLOSE, i).takeIf { it in i until end } ?: -1
            if (nextClose < 0) return -1
            if (nextOpen >= 0 && nextOpen < nextClose) {
                depth++
                i = nextOpen + COND_OPEN.length
            } else {
                depth--
                if (depth == 0) return nextClose
                i = nextClose + COND_CLOSE.length
            }
        }
        return -1
    }

    private companion object {
        const val MAX_SEGMENT_DEPTH = 16
        const val COND_OPEN = "<cond:"
        const val COND_CLOSE = "</cond>"
        const val FALLBACK_OPEN = "<fallback>"
        const val FALLBACK_CLOSE = "</fallback>"
    }
}
