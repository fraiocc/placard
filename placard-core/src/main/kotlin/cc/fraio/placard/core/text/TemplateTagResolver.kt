package cc.fraio.placard.core.text

import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Modifying
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.`object`.ObjectContents
import net.kyori.adventure.text.`object`.PlayerHeadObjectContents

internal class TemplateTagResolver(
    private val miniMessage: MiniMessage,
    private val icons: IconRegistryImpl,
    private val animations: AnimationRegistryImpl,
    private val placeholders: PlaceholderRegistryImpl,
    private val skinResolver: SkinResolver,
    private val allViewers: () -> Collection<ViewerSession>,
    private val legacyAmpersandSupport: () -> Boolean,
    private val headLoadingFallback: () -> String,
    private val extraTagResolver: () -> ((ViewerSession) -> TagResolver?)?,
) {
    fun build(context: RenderContext, subject: ViewerSession): TagResolver {
        var animDepth = 0
        val builder = TagResolver.builder()
            .resolver(TagResolver.resolver("ph") { args, _ -> resolvePlaceholder(args, subject, raw = false) })
            .resolver(TagResolver.resolver("ph_raw") { args, _ -> resolvePlaceholder(args, subject, raw = true) })
            .resolver(TagResolver.resolver("icon") { args, _ -> resolveIcon(args, context, subject) })
            .resolver(TagResolver.resolver("anim") { args, ctx ->
                if (animDepth >= MAX_ANIM_DEPTH) {
                    Tag.selfClosingInserting(Component.empty())
                } else {
                    animDepth++
                    try {
                        resolveAnimation(args, ctx, context)
                    } finally {
                        animDepth--
                    }
                }
            })
            .resolver(TagResolver.resolver("scroll") { args, _ -> resolveScroll(args, context.tick) })
            .resolver(TagResolver.resolver("anim_gradient") { args, _ -> resolveAnimGradient(args, context.tick) })
            .resolver(TagResolver.resolver("agradient") { args, _ -> resolveAnimGradient(args, context.tick) })
        extraTagResolver()?.invoke(subject)?.let(builder::resolver)
        return builder.build()
    }

    private fun resolvePlaceholder(args: ArgumentQueue, subject: ViewerSession, raw: Boolean): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val key = collectRemainingArgs(args)
        val resolved = placeholders.resolve(subject, key) ?: return Tag.selfClosingInserting(Component.empty())
        if (raw || resolved.trustedMiniMessage) {
            val text = if (legacyAmpersandSupport()) LegacyToMiniMessage.convert(resolved.text) else resolved.text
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
                Tag.selfClosingInserting(Component.`object`(ObjectContents.sprite(atlasKey, spriteKey)).color(NamedTextColor.WHITE))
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
                    return Tag.selfClosingInserting(miniMessage.deserialize(headLoadingFallback()))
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
                Tag.selfClosingInserting(Component.`object`(builder.build()).color(NamedTextColor.WHITE))
            }
        }
    }

    private fun resolveAnimation(args: ArgumentQueue, ctx: Context, context: RenderContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val id = args.pop().value()
        val anim = animations.get(id) ?: return Tag.selfClosingInserting(Component.empty())
        var frame = anim.frameAt(context.tick)
        if (legacyAmpersandSupport()) {
            frame = LegacyToMiniMessage.convert(frame)
        }
        if (frame.indexOf('%') >= 0) {
            frame = PERCENT_PLACEHOLDER.replace(frame) { "<ph:${it.groupValues[1]}>" }
        }
        return Tag.selfClosingInserting(ctx.deserialize(frame))
    }

    private fun resolveScroll(args: ArgumentQueue, tick: Long): Tag {
        val width = if (args.hasNext()) args.pop().value().toIntOrNull()?.coerceIn(1, 128) ?: 16 else 16
        val speed = if (args.hasNext()) args.pop().value().toIntOrNull()?.coerceIn(1, 200) ?: 4 else 4
        val gap = if (args.hasNext()) args.pop().value().toIntOrNull()?.coerceIn(0, 32) ?: 3 else 3
        val step = Math.floorDiv(tick, speed.toLong())
        return Modifying { current, depth ->
            if (depth != 0) return@Modifying Component.empty()
            val plain = current.plainText()
            if (plain.length <= width) return@Modifying Component.text(plain).style(current.style())
            val padded = plain + " ".repeat(gap)
            val len = padded.length
            val start = Math.floorMod(step, len.toLong()).toInt()
            val window = buildString(width) {
                for (i in 0 until width) {
                    append(padded[(start + i) % len])
                }
            }
            Component.text(window).style(current.style())
        }
    }

    private fun resolveAnimGradient(args: ArgumentQueue, tick: Long): Tag {
        val rawArgs = mutableListOf<String>()
        while (args.hasNext()) rawArgs.add(args.pop().value())
        var period = 40
        if (rawArgs.size >= 3) {
            val maybeSpeed = rawArgs.last().toIntOrNull()
            if (maybeSpeed != null) {
                period = maybeSpeed.coerceIn(4, 400)
                rawArgs.removeAt(rawArgs.lastIndex)
            }
        }
        val parsedColors = rawArgs.mapNotNull(::parseColor)
        val colors = if (parsedColors.size >= 2) parsedColors else DEFAULT_GRADIENT_COLORS
        val phase = Math.floorMod(tick, period.toLong()).toFloat() / period.toFloat()

        return Modifying { current, depth ->
            if (depth != 0) return@Modifying Component.empty()
            val plain = current.plainText()
            if (plain.isEmpty()) return@Modifying Component.empty()
            val style = current.style()
            val builder = Component.text().style(style)
            val n = plain.length
            val segCount = colors.size
            for (i in 0 until n) {
                val t = ((i.toFloat() / n.coerceAtLeast(1).toFloat()) + phase) % 1.0f
                val scaled = t * segCount
                val idx = scaled.toInt().coerceIn(0, segCount - 1)
                val nextIdx = (idx + 1) % segCount
                val localT = scaled - idx
                val c = TextColor.lerp(localT, colors[idx], colors[nextIdx])
                builder.append(Component.text(plain[i].toString(), style.color(c)))
            }
            builder.build()
        }
    }

    private fun parseColor(raw: String): TextColor? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("#")) return TextColor.fromHexString(trimmed)
        return NamedTextColor.NAMES.value(trimmed.lowercase()) ?: TextColor.fromHexString("#$trimmed")
    }

    private fun markSkinSurfacesDirty(viewer: ViewerSession) {
        viewer.markDirty("nametag")
        viewer.markDirty("sidebar")
        viewer.markDirty("tablist")
        viewer.markDirty("hologram")
        viewer.markDirty("bossbar")
        viewer.markDirty("belowname")
    }

    private fun expandInlinePlaceholders(source: String, subject: ViewerSession): String {
        val trimmed = source.trim()
        val phMatch = INLINE_PH.matchEntire(trimmed)
        if (phMatch != null) {
            return placeholders.resolve(subject, phMatch.groupValues[1])?.text.orEmpty()
        }
        val pctMatch = INLINE_PERCENT_PH.matchEntire(trimmed)
        if (pctMatch != null) {
            return placeholders.resolve(subject, pctMatch.groupValues[1])?.text.orEmpty()
        }
        return source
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

    private companion object {
        const val MAX_ANIM_DEPTH = 4
        val DEFAULT_GRADIENT_COLORS = listOf(TextColor.color(0x8FA8FF), TextColor.color(0x9AD1C4))
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")
        val INLINE_PH = Regex("^<ph:([^>]+)>$")
        val INLINE_PERCENT_PH = Regex("^%([a-zA-Z0-9_.:-]+)%$")
    }
}
