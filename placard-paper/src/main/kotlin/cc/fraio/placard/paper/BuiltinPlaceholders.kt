package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import org.bukkit.Bukkit
import org.bukkit.attribute.Attribute
import kotlin.math.roundToInt

object BuiltinPlaceholders {
    fun registerAll(registry: PlaceholderRegistryImpl) {
        registry.register(provider("player_name", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.name)
        })
        registry.register(provider("player", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.name)
        })
        registry.register(provider("player_uuid", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.uuid.toString())
        })
        registry.register(provider("online", ThreadAffinity.ANY) { _, _ ->
            PlaceholderValue(Bukkit.getOnlinePlayers().size.toString())
        })
        registry.register(provider("ping", ThreadAffinity.ANY) { viewer, _ ->
            val ping = Bukkit.getPlayer(viewer.uuid)?.ping ?: 0
            PlaceholderValue(ping.toString())
        })
        registry.register(provider("world", ThreadAffinity.ENTITY) { viewer, _ ->
            val world = Bukkit.getPlayer(viewer.uuid)?.world?.name ?: ""
            PlaceholderValue(world)
        })
        registry.register(provider("health", ThreadAffinity.ENTITY) { viewer, _ ->
            val hp = Bukkit.getPlayer(viewer.uuid)?.health?.roundToInt() ?: 0
            PlaceholderValue(hp.toString())
        })
        registry.register(provider("max_health", ThreadAffinity.ENTITY) { viewer, _ ->
            val player = Bukkit.getPlayer(viewer.uuid)
            val max = player?.getAttribute(Attribute.MAX_HEALTH)?.value?.roundToInt() ?: 20
            PlaceholderValue(max.toString())
        })
        registry.register(provider("level", ThreadAffinity.ENTITY) { viewer, _ ->
            val lvl = Bukkit.getPlayer(viewer.uuid)?.level ?: 0
            PlaceholderValue(lvl.toString())
        })
        registry.register(provider("x", ThreadAffinity.ENTITY) { viewer, _ ->
            val x = Bukkit.getPlayer(viewer.uuid)?.location?.blockX ?: 0
            PlaceholderValue(x.toString())
        })
        registry.register(provider("y", ThreadAffinity.ENTITY) { viewer, _ ->
            val y = Bukkit.getPlayer(viewer.uuid)?.location?.blockY ?: 0
            PlaceholderValue(y.toString())
        })
        registry.register(provider("z", ThreadAffinity.ENTITY) { viewer, _ ->
            val z = Bukkit.getPlayer(viewer.uuid)?.location?.blockZ ?: 0
            PlaceholderValue(z.toString())
        })
    }

    private fun provider(
        id: String,
        affinity: ThreadAffinity,
        fn: (ViewerSession, String) -> PlaceholderValue?,
    ): PlaceholderProvider = object : PlaceholderProvider {
        override val id: String = id
        override val affinity: ThreadAffinity = affinity
        override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue? = fn(viewer, args)
    }
}
