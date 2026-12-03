package cc.fraio.placard.paper

import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.config.MessageColors
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver

class Messages(private val engine: PlacardEngine) {
    private val miniMessage = MiniMessage.miniMessage()

    @Volatile
    private var cachedBase: CachedBase? = null

    fun get(key: String, vararg args: Pair<String, Any>): Component {
        val raw = engine.messages[key] ?: return Component.text(key)
        val base = baseResolver()
        if (args.isEmpty()) {
            return miniMessage.deserialize(raw, base)
        }
        val builder = TagResolver.builder().resolver(base)
        for ((name, value) in args) {
            builder.resolver(
                when (value) {
                    is ComponentLike -> Placeholder.component(name, value)
                    else -> Placeholder.unparsed(name, value.toString())
                },
            )
        }
        return miniMessage.deserialize(raw, builder.build())
    }

    fun send(audience: Audience, key: String, vararg args: Pair<String, Any>) {
        audience.sendMessage(get(key, *args))
    }

    private fun baseResolver(): TagResolver {
        val colors = engine.mainConfig.colors
        val prefixRaw = engine.messages["prefix"]
        val current = cachedBase
        if (current != null && current.colors == colors && current.prefixRaw == prefixRaw) {
            return current.resolver
        }
        val palette = TagResolver.resolver(
            colorTag("primary", colors.primary),
            colorTag("secondary", colors.secondary),
            colorTag("error", colors.error),
        )
        val combined = if (prefixRaw != null) {
            TagResolver.builder()
                .resolver(palette)
                .tag("prefix", Tag.inserting(miniMessage.deserialize(prefixRaw, palette)))
                .build()
        } else {
            palette
        }
        cachedBase = CachedBase(colors, prefixRaw, combined)
        return combined
    }

    private fun colorTag(name: String, hex: String): TagResolver =
        TagResolver.resolver(name, Tag.styling(TextColor.fromHexString(hex) ?: TextColor.color(0xFFFFFF)))

    private class CachedBase(
        val colors: MessageColors,
        val prefixRaw: String?,
        val resolver: TagResolver,
    )
}
