package cc.fraio.placard.core.text

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.text.TemplateCompiler
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import net.kyori.adventure.pointer.Pointered
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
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
) : TemplateCompiler {
    private val miniMessage: MiniMessage = MiniMessage.miniMessage()
    private val segmentParser = TemplateSegmentParser(conditions)
    private val tagResolver = TemplateTagResolver(
        miniMessage = miniMessage,
        icons = icons,
        animations = animations,
        placeholders = placeholders,
        skinResolver = skinResolver,
        allViewers = allViewers,
        legacyAmpersandSupport = { legacyAmpersandSupport },
        headLoadingFallback = { headLoadingFallback },
        extraTagResolver = { extraTagResolver },
    )

    private val maxCacheSize: Int = maxCacheSize.coerceAtLeast(16)
    private val templateCache = ConcurrentHashMap<String, Template>(128)

    override fun compile(raw: String): Template {
        templateCache[raw]?.let { return it }
        val compiled = compileUncached(raw)
        if (templateCache.size >= maxCacheSize) {
            templateCache.clear()
        }
        return templateCache.putIfAbsent(raw, compiled) ?: compiled
    }

    override fun renderUncached(raw: String, context: RenderContext): Component =
        compileUncached(raw).render(context)

    private fun compileUncached(raw: String): Template {
        if (raw.isEmpty()) return StaticTemplate("", Component.empty())
        var normalized = if (legacyAmpersandSupport) LegacyToMiniMessage.convert(raw) else raw
        normalized = replacePercentOutsideCond(normalized)
        val hasDynamic = DYNAMIC_HINT.containsMatchIn(normalized) ||
            (extraTagResolver != null && EXTERNAL_TAG_HINT.containsMatchIn(normalized))
        return if (!hasDynamic) {
            StaticTemplate(raw, miniMessage.deserialize(normalized))
        } else {
            val segments = segmentParser.parse(normalized)
            val memoPlan = buildMemoPlan(normalized, segments)
            DynamicTemplate(raw, segments, this, memoPlan)
        }
    }

    private fun replacePercentOutsideCond(input: String): String {
        if (input.indexOf('%') < 0) return input
        if (!input.contains("<cond:", ignoreCase = true)) {
            return PERCENT_PLACEHOLDER.replace(input) { "<ph:${it.groupValues[1]}>" }
        }
        val sb = StringBuilder(input.length + 16)
        var i = 0
        var inCondHeader = false
        while (i < input.length) {
            if (!inCondHeader && input.regionMatches(i, "<cond:", 0, 6, ignoreCase = true)) {
                inCondHeader = true
                sb.append(input, i, i + 6)
                i += 6
                continue
            }
            if (inCondHeader && input[i] == '>') {
                inCondHeader = false
                sb.append('>')
                i++
                continue
            }
            if (!inCondHeader && input[i] == '%') {
                val match = PERCENT_PLACEHOLDER.matchAt(input, i)
                if (match != null) {
                    sb.append("<ph:").append(match.groupValues[1]).append('>')
                    i = match.range.last + 1
                    continue
                }
            }
            sb.append(input[i])
            i++
        }
        return sb.toString()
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
        val validPrev = (prev?.key as? Array<*>)?.takeIf { it.size == total }
        var currentValues: Array<String?>? = if (validPrev != null) null else arrayOfNulls(total)
        var idx = 0

        for (phKey in plan.phKeys) {
            val resolved = placeholders.resolve(subject, phKey)?.text
            if (currentValues == null && validPrev != null) {
                if (validPrev[idx] != resolved) {
                    currentValues = arrayOfNulls(total)
                    for (j in 0 until idx) {
                        currentValues[j] = validPrev[j] as? String
                    }
                    currentValues[idx] = resolved
                }
            } else {
                currentValues?.set(idx, resolved)
            }
            idx++
        }

        for (animId in plan.animIds) {
            val frame = animations.get(animId)?.frameAt(context.tick)
            if (currentValues == null && validPrev != null) {
                val dynamicFrame = frame != null && isDynamicAnimFrame(frame)
                if (dynamicFrame || validPrev[idx] != frame) {
                    currentValues = arrayOfNulls(total)
                    for (j in 0 until idx) {
                        currentValues[j] = validPrev[j] as? String
                    }
                    currentValues[idx] = frame
                }
            } else {
                currentValues?.set(idx, frame)
            }
            idx++
        }

        if (currentValues == null && prev != null) {
            return prev.component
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
            if (frame != null && isDynamicAnimFrame(frame)) {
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
        if (normalized.contains("<icon:", ignoreCase = true) ||
            normalized.contains("<scroll", ignoreCase = true) ||
            normalized.contains("<anim_gradient", ignoreCase = true) ||
            normalized.contains("<agradient", ignoreCase = true)
        ) {
            return null
        }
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
                segmentParser.appendSegments(segments, context, subject, this)
            }
        }
        val resolver = tagResolver.build(context, subject)
        val pointered = audienceProvider?.invoke(subject)
        return if (pointered != null) {
            miniMessage.deserialize(evaluated, pointered, resolver)
        } else {
            miniMessage.deserialize(evaluated, resolver)
        }
    }

    private fun isDynamicAnimFrame(frame: String): Boolean =
        frame.contains("<ph", ignoreCase = true) ||
            frame.contains('%') ||
            frame.contains("<icon:", ignoreCase = true) ||
            frame.contains("<anim:", ignoreCase = true) ||
            frame.contains("<scroll", ignoreCase = true) ||
            frame.contains("<anim_gradient", ignoreCase = true) ||
            frame.contains("<agradient", ignoreCase = true) ||
            frame.contains("<cond:", ignoreCase = true) ||
            frame.contains("<fallback>", ignoreCase = true) ||
            (extraTagResolver != null && EXTERNAL_TAG_HINT.containsMatchIn(frame))

    private fun resolveSubject(context: RenderContext): ViewerSession =
        context.targetUuid?.let(viewerLookup) ?: context.viewer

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
        val DYNAMIC_HINT = Regex("<(ph|ph_raw|icon|anim|cond|fallback|scroll|anim_gradient|agradient)(:|>)", RegexOption.IGNORE_CASE)
        val EXTERNAL_TAG_HINT = Regex("<[a-z0-9-]+_[a-z0-9_-]+(:|>)", RegexOption.IGNORE_CASE)
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")
        val PH_TAG_REGEX = Regex("<ph(?:_raw)?:([^>]+)>")
        val ANIM_TAG_REGEX = Regex("<anim:([^>]+)>")
    }
}
