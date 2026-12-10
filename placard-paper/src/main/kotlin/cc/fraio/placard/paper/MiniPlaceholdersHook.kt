package cc.fraio.placard.paper

import cc.fraio.placard.api.viewer.ViewerSession
import io.github.miniplaceholders.api.MiniPlaceholders
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver

class MiniPlaceholdersHook {
    private val globalResolver: TagResolver = MiniPlaceholders.audienceGlobalPlaceholders()

    fun resolverFor(@Suppress("UNUSED_PARAMETER") viewer: ViewerSession): TagResolver = globalResolver
}
