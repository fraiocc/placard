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
        val text = resolved.text
        if (legacyAmpersandSupport() && (text.indexOf('§') >= 0 || text.indexOf('&') >= 0)) {
            return Tag.selfClosingInserting(miniMessage.deserialize(LegacyToMiniMessage.convert(miniMessage.escapeTags(text))))
        }
        return Tag.selfClosingInserting(Component.text(text))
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
            val glyphs = collectStyledCodePoints(current)
            val baseStyle = current.style()
            val windowSize = if (glyphs.size <= width) glyphs.size else width
            val len = glyphs.size + gap
            val start = if (glyphs.size <= width) 0 else Math.floorMod(step, len.toLong()).toInt()
            val builder = Component.text()
            var runStyle: net.kyori.adventure.text.format.Style? = null
            val runBuf = StringBuilder(windowSize)
            for (i in 0 until windowSize) {
                val pos = if (glyphs.size <= width) i else (start + i) % len
                val cp = if (pos < glyphs.size) glyphs[pos].codePoint else ' '.code
                val st = if (pos < glyphs.size) glyphs[pos].style else baseStyle
                if (runStyle != null && runStyle != st && runBuf.isNotEmpty()) {
                    builder.append(Component.text(runBuf.toString(), runStyle))
                    runBuf.setLength(0)
                }
                runStyle = st
                runBuf.appendCodePoint(cp)
            }
            if (runBuf.isNotEmpty() && runStyle != null) {
                builder.append(Component.text(runBuf.toString(), runStyle))
            }
            builder.build()
        }
    }

    private fun resolveAnimGradient(args: ArgumentQueue, tick: Long): Tag {
        var period = 40
        var c0: TextColor? = null
        var c1: TextColor? = null
        var extraColors: ArrayList<TextColor>? = null
        var lastToken: String? = null
        var tokenCount = 0
        while (args.hasNext()) {
            val tok = args.pop().value()
            if (lastToken != null) {
                parseColor(lastToken)?.let { col ->
                    when {
                        c0 == null -> c0 = col
                        c1 == null -> c1 = col
                        else -> (extraColors ?: ArrayList<TextColor>(4).also { extraColors = it }).add(col)
                    }
                }
            }
            lastToken = tok
            tokenCount++
        }
        if (lastToken != null) {
            val maybeSpeed = if (tokenCount >= 3) lastToken.toIntOrNull() else null
            if (maybeSpeed != null) {
                period = maybeSpeed.coerceIn(4, 400)
            } else {
                parseColor(lastToken)?.let { col ->
                    when {
                        c0 == null -> c0 = col
                        c1 == null -> c1 = col
                        else -> (extraColors ?: ArrayList<TextColor>(4).also { extraColors = it }).add(col)
                    }
                }
            }
        }
        val colors = when {
            extraColors != null -> ArrayList<TextColor>(2 + extraColors.size).apply {
                c0?.let(::add); c1?.let(::add); addAll(extraColors)
            }
            c0 != null && c1 != null -> listOf(c0, c1)
            else -> DEFAULT_GRADIENT_COLORS
        }
        val phase = Math.floorMod(tick, period.toLong()).toFloat() / period.toFloat()

        return Modifying { current, depth ->
            if (depth != 0) return@Modifying Component.empty()
            val glyphs = collectStyledCodePoints(current)
            if (glyphs.isEmpty()) return@Modifying Component.empty()
            val builder = Component.text()
            val n = glyphs.size
            val segCount = colors.size
            val cpBuf = StringBuilder(2)
            for (i in 0 until n) {
                val t = ((i.toFloat() / n.coerceAtLeast(1).toFloat()) + phase) % 1.0f
                val scaled = t * segCount
                val idx = scaled.toInt().coerceIn(0, segCount - 1)
                val nextIdx = (idx + 1) % segCount
                val localT = scaled - idx
                val c = TextColor.lerp(localT, colors[idx], colors[nextIdx])
                cpBuf.setLength(0)
                cpBuf.appendCodePoint(glyphs[i].codePoint)
                builder.append(Component.text(cpBuf.toString(), glyphs[i].style.color(c)))
            }
            builder.build()
        }
    }

    private class StyledCodePoint(
        val codePoint: Int,
        val style: net.kyori.adventure.text.format.Style,
    )

    private fun collectStyledCodePoints(root: Component): List<StyledCodePoint> {
        val out = ArrayList<StyledCodePoint>()
        fun walk(comp: Component, parentStyle: net.kyori.adventure.text.format.Style) {
            val merged = comp.style().merge(parentStyle, net.kyori.adventure.text.format.Style.Merge.Strategy.IF_ABSENT_ON_TARGET)
            if (comp is net.kyori.adventure.text.TextComponent) {
                val content = comp.content()
                var idx = 0
                while (idx < content.length) {
                    val cp = content.codePointAt(idx)
                    out.add(StyledCodePoint(cp, merged))
                    idx += Character.charCount(cp)
                }
            }
            for (child in comp.children()) {
                walk(child, merged)
            }
        }
        walk(root, net.kyori.adventure.text.format.Style.empty())
        return out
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
        if (!args.hasNext()) return ""
        val first = args.pop().value()
        if (!args.hasNext()) return first
        val sb = StringBuilder(first)
        while (args.hasNext()) {
            sb.append(':').append(args.pop().value())
        }
        return sb.toString()
    }

    private fun parseKeyOrNull(raw: String): Key? =
        runCatching { Key.key(raw) }.getOrNull()

    private companion object {
        const val MAX_ANIM_DEPTH = 4
        val DEFAULT_GRADIENT_COLORS = listOf(TextColor.color(0x8FA8FF), TextColor.color(0x9AD1C4))
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")
        val INLINE_PH = Regex("^<ph:([^>]+)>$", RegexOption.IGNORE_CASE)
        val INLINE_PERCENT_PH = Regex("^%([a-zA-Z0-9_.:-]+)%$")
    }
}
