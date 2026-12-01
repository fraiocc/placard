package cc.fraio.placard.core.text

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
import java.util.Collections
import java.util.UUID

class TemplateEngine(
    private val icons: IconRegistryImpl,
    private val animations: AnimationRegistryImpl,
    private val placeholders: PlaceholderRegistryImpl,
    private val conditions: ConditionRegistryImpl,
    private val skinResolver: SkinResolver,
    private val viewerLookup: (UUID) -> ViewerSession? = { null },
    @Volatile var legacyAmpersandSupport: Boolean = true,
    @Volatile var headLoadingFallback: String = "<gray>[?]</gray>",
    @Volatile var audienceProvider: ((ViewerSession) -> Pointered?)? = null,
    @Volatile var extraTagResolver: ((ViewerSession) -> TagResolver?)? = null,
    maxCacheSize: Int = 2048,
) {
    private val miniMessage: MiniMessage = MiniMessage.miniMessage()

    private val templateCache: MutableMap<String, Template> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Template>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Template>?): Boolean =
                size > maxCacheSize
        },
    )

    fun compile(raw: String): Template =
        templateCache.getOrPut(raw) {
            var normalized = if (legacyAmpersandSupport) LegacyToMiniMessage.convert(raw) else raw
            normalized = PERCENT_PLACEHOLDER.replace(normalized) { "<ph:${it.groupValues[1]}>" }
            val hasDynamic = DYNAMIC_HINT.containsMatchIn(normalized) ||
                (extraTagResolver != null && EXTERNAL_TAG_HINT.containsMatchIn(normalized))
            if (!hasDynamic) {
                StaticTemplate(raw, miniMessage.deserialize(normalized))
            } else {
                DynamicTemplate(raw, normalized, this)
            }
        }

    fun clearCache() {
        templateCache.clear()
    }

    internal fun renderDynamic(normalized: String, context: RenderContext): Component {
        val subject = resolveSubject(context)
        val evaluated = evaluateBlocks(normalized, context, subject)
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
                    context.viewer.markDirty("nametag")
                    context.viewer.markDirty("sidebar")
                    context.viewer.markDirty("tablist")
                    context.viewer.markDirty("hologram")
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
        val frame = anim.frameAt(context.tick)
        return Tag.selfClosingInserting(ctx.deserialize(frame))
    }

    private fun evaluateBlocks(input: String, context: RenderContext, subject: ViewerSession): String {
        var text = FALLBACK_BLOCK.replace(input) { match ->
            if (!context.viewer.capabilities.supportsObjectComponents) match.groupValues[1] else ""
        }
        text = COND_BLOCK.replace(text) { match ->
            val expr = match.groupValues[1]
            if (conditions.parse(expr).evaluate(subject)) match.groupValues[2] else ""
        }
        return text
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

    private class StaticTemplate(
        override val raw: String,
        private val cached: Component,
    ) : Template {
        override val isStatic: Boolean = true
        override fun render(context: RenderContext): Component = cached
    }

    private class DynamicTemplate(
        override val raw: String,
        private val normalized: String,
        private val engine: TemplateEngine,
    ) : Template {
        override val isStatic: Boolean = false
        override fun render(context: RenderContext): Component = engine.renderDynamic(normalized, context)
    }

    private companion object {
        val DYNAMIC_HINT = Regex("<(ph|ph_raw|icon|anim|cond|fallback)(:|>)")
        val EXTERNAL_TAG_HINT = Regex("<[a-z0-9-]+_[a-z0-9_-]+(:|>)")
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")
        val INLINE_PH = Regex("^<ph:([^>]+)>$")
        val FALLBACK_BLOCK = Regex("<fallback>(.*?)</fallback>", RegexOption.DOT_MATCHES_ALL)
        val COND_BLOCK = Regex("<cond:([^>]+)>(.*?)</cond>", RegexOption.DOT_MATCHES_ALL)
    }
}
