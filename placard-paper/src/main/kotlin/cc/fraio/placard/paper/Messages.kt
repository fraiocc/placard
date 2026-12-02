package cc.fraio.placard.paper

import cc.fraio.placard.core.PlacardEngine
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

    fun get(key: String, vararg args: Pair<String, Any>): Component {
        val raw = engine.messages[key] ?: return Component.text(key)
        val palette = palette()
        val builder = TagResolver.builder().resolver(palette)
        engine.messages["prefix"]?.let { builder.tag("prefix", Tag.inserting(miniMessage.deserialize(it, palette))) }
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

    private fun palette(): TagResolver {
        val colors = engine.mainConfig.colors
        return TagResolver.resolver(
            colorTag("primary", colors.primary),
            colorTag("secondary", colors.secondary),
            colorTag("error", colors.error),
        )
    }

    private fun colorTag(name: String, hex: String): TagResolver =
        TagResolver.resolver(name, Tag.styling(TextColor.fromHexString(hex) ?: TextColor.color(0xFFFFFF)))
}
