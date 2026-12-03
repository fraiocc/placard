package cc.fraio.placard.core.text

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import net.kyori.adventure.key.Key
import net.kyori.adventure.pointer.Pointered
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.`object`.ObjectContents
import net.kyori.adventure.text.`object`.PlayerHeadObjectContents
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TemplateEngine(
    private val icons: IconRegistryImpl,
    private val animations: AnimationRegistryImpl,
    private val placeholders: PlaceholderRegistryImpl,
    private val conditions: ConditionRegistryImpl,
    private val skinResolver: SkinResolver,
    private val viewerLookup: (UUID) -> ViewerSession? = { null },
    private val allViewers: () -> Collection<ViewerSession> = { emptyList() },
    @Volatile var legacyAmpersandSupport: Boolean = true,
    @Volatile var headLoadingFallback: String = "<gray>[?]</gray>",
    @Volatile var audienceProvider: ((ViewerSession) -> Pointered?)? = null,
    @Volatile var extraTagResolver: ((ViewerSession) -> TagResolver?)? = null,
    maxCacheSize: Int = 2048,
) {
    private val miniMessage: MiniMessage = MiniMessage.miniMessage()

    private val maxCacheSize: Int = maxCacheSize.coerceAtLeast(16)
    private val templateCache = ConcurrentHashMap<String, Template>(128)

    fun compile(raw: String): Template {
        templateCache[raw]?.let { return it }
        var normalized = if (legacyAmpersandSupport) LegacyToMiniMessage.convert(raw) else raw
        normalized = PERCENT_PLACEHOLDER.replace(normalized) { "<ph:${it.groupValues[1]}>" }
        val hasDynamic = DYNAMIC_HINT.containsMatchIn(normalized) ||
            (extraTagResolver != null && EXTERNAL_TAG_HINT.containsMatchIn(normalized))
        val compiled = if (!hasDynamic) {
            StaticTemplate(raw, miniMessage.deserialize(normalized))
        } else {
            val segments = parseSegments(normalized)
            val memoPlan = buildMemoPlan(normalized, segments)
            DynamicTemplate(raw, segments, this, memoPlan)
        }
        if (templateCache.size >= maxCacheSize) {
            templateCache.clear()
        }
        return templateCache.putIfAbsent(raw, compiled) ?: compiled
    }

    fun clearCache() {
        templateCache.clear()
    }

    fun evictViewer(uuid: UUID) {
        for (template in templateCache.values) {
            if (template is DynamicTemplate) {
                template.evictViewer(uuid)
            }
        }
    }

    internal fun renderMemoized(
        segments: List<TemplateSegment>,
        context: RenderContext,
        plan: MemoPlan,
        template: DynamicTemplate,
    ): Component {
        if (extraTagResolver != null && plan.hasExternalTags) {
            return renderDynamic(segments, context)
        }

        if (plan.isGlobalCandidate) {
            val global = template.globalEntry
            if (global != null && global.tick == context.tick) {
                return global.component
            }
            val renderedGlobal = renderGlobalMemo(segments, context, plan, global)
            if (renderedGlobal != null) {
                template.globalEntry = renderedGlobal
                return renderedGlobal.component
            }
        }

        val subject = resolveSubject(context)

        if (plan.singlePhKey != null) {
            val resolved = placeholders.resolve(subject, plan.singlePhKey)?.text
            if (!plan.hasExternalTags) {
                val valueKey = resolved ?: NULL_SENTINEL
                val valueCache = template.valueCache
                if (valueCache != null) {
                    valueCache[valueKey]?.let { return it }
                    if (valueCache.size < MAX_VALUE_CACHE) {
                        val rendered = renderDynamic(segments, context)
                        if (template.valueCache === valueCache && valueCache.size < MAX_VALUE_CACHE) {
                            return valueCache.putIfAbsent(valueKey, rendered) ?: rendered
                        }
                        return rendered
                    }
                    template.disableValueCache()
                }
            }
            val cache = template.getOrCreateMemoCache()
            val prev = cache[subject.uuid]
            if (prev != null && prev.key == resolved) {
                return prev.component
            }
            val rendered = renderDynamic(segments, context)
            val stable = if (prev != null && prev.component == rendered) prev.component else rendered
            val cap = maxOf(MAX_MEMO_VIEWERS, allViewers().size * 2)
            if (cache.size >= cap) {
                cache.clear()
            }
            cache[subject.uuid] = MemoEntry(resolved, stable)
            return stable
        }

        val cache = template.getOrCreateMemoCache()
        val prev = cache[subject.uuid]
        val total = plan.phKeys.size + plan.animIds.size
        val prevValues = prev?.key as? Array<*>
        if (prev != null && prevValues != null && prevValues.size == total) {
            var unchanged = true
            var idx = 0
            for (phKey in plan.phKeys) {
                val resolved = placeholders.resolve(subject, phKey)?.text
                if (prevValues[idx] != resolved) {
                    unchanged = false
                    break
                }
                idx++
            }
            if (unchanged) {
                for (animId in plan.animIds) {
                    val frame = animations.get(animId)?.frameAt(context.tick)
                    if (frame != null && (frame.contains("<ph") || frame.contains('%'))) {
                        unchanged = false
                        break
                    }
                    if (prevValues[idx] != frame) {
                        unchanged = false
                        break
                    }
                    idx++
                }
            }
            if (unchanged) {
                return prev.component
            }
        }

        val currentValues = arrayOfNulls<String>(total)
        var idx = 0
        for (phKey in plan.phKeys) {
            currentValues[idx++] = placeholders.resolve(subject, phKey)?.text
        }
        for (animId in plan.animIds) {
            currentValues[idx++] = animations.get(animId)?.frameAt(context.tick)
        }

        val rendered = renderDynamic(segments, context)
        val stable = if (prev != null && prev.component == rendered) prev.component else rendered
        val cap = maxOf(MAX_MEMO_VIEWERS, allViewers().size * 2)
        if (cache.size >= cap) {
            cache.clear()
        }
        cache[subject.uuid] = MemoEntry(currentValues, stable)
        return stable
    }

    private fun renderGlobalMemo(
        segments: List<TemplateSegment>,
        context: RenderContext,
        plan: MemoPlan,
        prev: GlobalMemoEntry?,
    ): GlobalMemoEntry? {
        val total = plan.phKeys.size + plan.animIds.size
        val values = arrayOfNulls<String>(total)
        var idx = 0
        for (phKey in plan.phKeys) {
            values[idx++] = placeholders.resolve(context.viewer, phKey)?.text
        }
        for (animId in plan.animIds) {
            val frame = animations.get(animId)?.frameAt(context.tick)
            if (frame != null && (frame.contains("<ph") || frame.contains('%'))) {
                return null
            }
            values[idx++] = frame
        }
        if (prev != null && prev.values.contentEquals(values)) {
            return GlobalMemoEntry(context.tick, prev.values, prev.component)
        }
        val rendered = renderDynamic(segments, context)
        val stable = if (prev != null && prev.component == rendered) prev.component else rendered
        return GlobalMemoEntry(context.tick, values, stable)
    }

    private fun buildMemoPlan(normalized: String, segments: List<TemplateSegment>): MemoPlan? {
        if (segments.size != 1 || segments[0] !is TemplateSegment.Literal) return null
        if (normalized.contains("<icon:")) return null
        val phKeys = PH_TAG_REGEX.findAll(normalized).map { it.groupValues[1] }.distinct().toList()
        val animIds = ANIM_TAG_REGEX.findAll(normalized).map { it.groupValues[1] }.distinct().toList()
        if (phKeys.isEmpty() && animIds.isEmpty()) return null
        val hasExternal = EXTERNAL_TAG_HINT.containsMatchIn(normalized)
        val isGlobalCandidate = !hasExternal && phKeys.all { placeholders.isGlobalKey(it) }
        val singlePh = if (phKeys.size == 1 && animIds.isEmpty()) phKeys[0] else null
        return MemoPlan(
            phKeys = phKeys.toTypedArray(),
            animIds = animIds.toTypedArray(),
            hasExternalTags = hasExternal,
            isGlobalCandidate = isGlobalCandidate,
            singlePhKey = singlePh,
        )
    }

    internal fun renderDynamic(segments: List<TemplateSegment>, context: RenderContext): Component {
        val subject = resolveSubject(context)
        val evaluated = if (segments.size == 1 && segments[0] is TemplateSegment.Literal) {
            (segments[0] as TemplateSegment.Literal).text
        } else {
            buildString {
                appendSegments(segments, context, subject, this)
            }
        }
        val resolver = buildResolver(context, subject)
        val pointered = audienceProvider?.invoke(subject)
        return if (pointered != null) {
            miniMessage.deserialize(evaluated, pointered, resolver)
        } else {
            miniMessage.deserialize(evaluated, resolver)
        }
    }

    private fun resolveSubject(context: RenderContext): ViewerSession =
        context.targetUuid?.let(viewerLookup) ?: context.viewer

    private fun buildResolver(context: RenderContext, subject: ViewerSession): TagResolver {
        val builder = TagResolver.builder()
            .resolver(TagResolver.resolver("ph") { args, _ -> resolvePlaceholder(args, subject, raw = false) })
            .resolver(TagResolver.resolver("ph_raw") { args, _ -> resolvePlaceholder(args, subject, raw = true) })
            .resolver(TagResolver.resolver("icon") { args, _ -> resolveIcon(args, context, subject) })
            .resolver(TagResolver.resolver("anim") { args, ctx -> resolveAnimation(args, ctx, context) })
        extraTagResolver?.invoke(subject)?.let(builder::resolver)
        return builder.build()
    }

    private fun resolvePlaceholder(args: ArgumentQueue, subject: ViewerSession, raw: Boolean): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val key = collectRemainingArgs(args)
        val resolved = placeholders.resolve(subject, key) ?: return Tag.selfClosingInserting(Component.empty())
        if (raw || resolved.trustedMiniMessage) {
            val text = if (legacyAmpersandSupport) LegacyToMiniMessage.convert(resolved.text) else resolved.text
            return Tag.selfClosingInserting(miniMessage.deserialize(text))
        }
        return Tag.selfClosingInserting(Component.text(resolved.text))
    }

    private fun resolveIcon(args: ArgumentQueue, context: RenderContext, subject: ViewerSession): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val alias = args.pop().value()
        val def = icons.get(alias) ?: return Tag.selfClosingInserting(Component.empty())

        if (!context.viewer.capabilities.supportsObjectComponents) {
            return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        }

        return when (def) {
            is IconDefinition.Sprite -> {
                val atlasKey = parseKeyOrNull(def.atlas) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
                val spriteKey = parseKeyOrNull(def.sprite) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
                Tag.selfClosingInserting(Component.`object`(ObjectContents.sprite(atlasKey, spriteKey)))
            }
            is IconDefinition.Head -> {
                val resolvedSource = expandInlinePlaceholders(def.source, subject)
                val cached = skinResolver.resolveOrSchedule(resolvedSource) {
                    markSkinSurfacesDirty(context.viewer)
                    for (viewer in allViewers()) {
                        markSkinSurfacesDirty(viewer)
                    }
                }
                if (cached == null) {
                    return Tag.selfClosingInserting(miniMessage.deserialize(headLoadingFallback))
                }
                val builder = ObjectContents.playerHead().hat(def.hat)
                if (cached.uuid != null) builder.id(cached.uuid)
                if (cached.name != null) builder.name(cached.name)
                if (cached.textureValue != null) {
                    val prop = if (cached.textureSignature != null) {
                        PlayerHeadObjectContents.property("textures", cached.textureValue, cached.textureSignature)
                    } else {
                        PlayerHeadObjectContents.property("textures", cached.textureValue)
                    }
                    builder.profileProperty(prop)
                }
                Tag.selfClosingInserting(Component.`object`(builder.build()))
            }
        }
    }

    private fun resolveAnimation(args: ArgumentQueue, ctx: Context, context: RenderContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val id = args.pop().value()
        val anim = animations.get(id) ?: return Tag.selfClosingInserting(Component.empty())
        var frame = anim.frameAt(context.tick)
        if (legacyAmpersandSupport) {
            frame = LegacyToMiniMessage.convert(frame)
        }
        if (frame.indexOf('%') >= 0) {
            frame = PERCENT_PLACEHOLDER.replace(frame) { "<ph:${it.groupValues[1]}>" }
        }
        return Tag.selfClosingInserting(ctx.deserialize(frame))
    }

    private fun markSkinSurfacesDirty(viewer: ViewerSession) {
        viewer.markDirty("nametag")
        viewer.markDirty("sidebar")
        viewer.markDirty("tablist")
        viewer.markDirty("hologram")
        viewer.markDirty("bossbar")
        viewer.markDirty("belowname")
    }

    private fun appendSegments(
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

    private fun parseSegments(input: String, start: Int = 0, end: Int = input.length): List<TemplateSegment> {
        val segments = mutableListOf<TemplateSegment>()
        var pos = start
        while (pos < end) {
            val nextCond = input.indexOf("<cond:", pos).takeIf { it in pos until end } ?: -1
            val nextFallback = input.indexOf("<fallback>", pos).takeIf { it in pos until end } ?: -1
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
                    segments += TemplateSegment.Fallback(parseSegments(input, bodyStart, closeIdx))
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
                        segments = parseSegments(input, gtIdx + 1, closeIdx),
                    )
                    pos = closeIdx + COND_CLOSE.length
                }
            }
        }
        return segments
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

    private fun expandInlinePlaceholders(source: String, subject: ViewerSession): String {
        val phMatch = INLINE_PH.matchEntire(source.trim()) ?: return source
        val key = phMatch.groupValues[1]
        return placeholders.resolve(subject, key)?.text ?: source
    }

    private fun collectRemainingArgs(args: ArgumentQueue): String {
        val parts = mutableListOf<String>()
        while (args.hasNext()) {
            parts.add(args.pop().value())
        }
        return parts.joinToString(":")
    }

    private fun parseKeyOrNull(raw: String): Key? =
        runCatching { Key.key(raw) }.getOrNull()

    internal sealed interface TemplateSegment {
        data class Literal(val text: String) : TemplateSegment
        data class Fallback(val segments: List<TemplateSegment>) : TemplateSegment
        data class Conditional(val condition: Condition, val segments: List<TemplateSegment>) : TemplateSegment
    }

    private class StaticTemplate(
        override val raw: String,
        private val cached: Component,
    ) : Template {
        override val isStatic: Boolean = true
        override fun render(context: RenderContext): Component = cached
    }

    internal class MemoPlan(
        val phKeys: Array<String>,
        val animIds: Array<String>,
        val hasExternalTags: Boolean,
        val isGlobalCandidate: Boolean,
        val singlePhKey: String?,
    )

    internal class MemoEntry(
        val key: Any?,
        val component: Component,
    )

    internal class GlobalMemoEntry(
        val tick: Long,
        val values: Array<String?>,
        val component: Component,
    )

    internal class DynamicTemplate(
        override val raw: String,
        private val segments: List<TemplateSegment>,
        private val engine: TemplateEngine,
        private val memoPlan: MemoPlan?,
    ) : Template {
        @Volatile
        private var memoCache: ConcurrentHashMap<UUID, MemoEntry>? = null

        @Volatile
        var valueCache: ConcurrentHashMap<String, Component>? =
            if (memoPlan != null && !memoPlan.isGlobalCandidate && memoPlan.singlePhKey != null && !memoPlan.hasExternalTags) {
                ConcurrentHashMap(16)
            } else {
                null
            }
            private set

        @Volatile
        var globalEntry: GlobalMemoEntry? = null

        fun getOrCreateMemoCache(): ConcurrentHashMap<UUID, MemoEntry> {
            val current = memoCache
            if (current != null) return current
            synchronized(this) {
                val again = memoCache
                if (again != null) return again
                val created = ConcurrentHashMap<UUID, MemoEntry>(32)
                memoCache = created
                return created
            }
        }

        fun disableValueCache() {
            val prev = valueCache
            valueCache = null
            prev?.clear()
        }

        override val isStatic: Boolean = false
        override fun render(context: RenderContext): Component {
            val plan = memoPlan
            return if (plan != null) {
                engine.renderMemoized(segments, context, plan, this)
            } else {
                engine.renderDynamic(segments, context)
            }
        }

        fun evictViewer(uuid: UUID) {
            memoCache?.remove(uuid)
        }
    }

    private companion object {
        const val MAX_MEMO_VIEWERS = 2048
        const val MAX_VALUE_CACHE = 512
        const val NULL_SENTINEL = "\u0000"
        const val COND_OPEN = "<cond:"
        const val COND_CLOSE = "</cond>"
        const val FALLBACK_OPEN = "<fallback>"
        const val FALLBACK_CLOSE = "</fallback>"
        val DYNAMIC_HINT = Regex("<(ph|ph_raw|icon|anim|cond|fallback)(:|>)")
        val EXTERNAL_TAG_HINT = Regex("<[a-z0-9-]+_[a-z0-9_-]+(:|>)")
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")
        val INLINE_PH = Regex("^<ph:([^>]+)>$")
        val PH_TAG_REGEX = Regex("<ph(?:_raw)?:([^>]+)>")
        val ANIM_TAG_REGEX = Regex("<anim:([^>]+)>")
    }
}
