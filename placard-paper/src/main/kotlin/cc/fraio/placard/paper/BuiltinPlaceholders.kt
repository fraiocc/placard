package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.surface.nametag.TargetPlayerState
import org.bukkit.Bukkit
import org.bukkit.attribute.Attribute
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToInt

object BuiltinPlaceholders {
    fun registerAll(
        registry: PlaceholderRegistryImpl,
        snapshotLookup: (UUID) -> TargetPlayerState? = { null },
    ) {
        registry.register(provider("player_name", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.name)
        })
        registry.register(provider("player", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.name)
        })
        registry.register(provider("player_uuid", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.uuid.toString())
        })
        registry.register(provider("online", ThreadAffinity.ANY, perViewer = false) { _, _ ->
            PlaceholderValue(Bukkit.getOnlinePlayers().size.toString())
        })
        registry.register(provider("ping", ThreadAffinity.ANY) { viewer, _ ->
            val ping = Bukkit.getPlayer(viewer.uuid)?.ping ?: 0
            PlaceholderValue(ping.toString())
        })
        registry.register(provider("world", ThreadAffinity.ANY) { viewer, _ ->
            val world = snapshotLookup(viewer.uuid)?.world
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.world?.name
                ?: ""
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
        registry.register(provider("x", ThreadAffinity.ANY) { viewer, _ ->
            val x = snapshotLookup(viewer.uuid)?.let { floor(it.x).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockX
                ?: 0
            PlaceholderValue(x.toString())
        })
        registry.register(provider("y", ThreadAffinity.ANY) { viewer, _ ->
            val y = snapshotLookup(viewer.uuid)?.let { floor(it.y).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockY
                ?: 0
            PlaceholderValue(y.toString())
        })
        registry.register(provider("z", ThreadAffinity.ANY) { viewer, _ ->
            val z = snapshotLookup(viewer.uuid)?.let { floor(it.z).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockZ
                ?: 0
            PlaceholderValue(z.toString())
        })
    }

    private fun provider(
        id: String,
        affinity: ThreadAffinity,
        perViewer: Boolean = true,
        fn: (ViewerSession, String) -> PlaceholderValue?,
    ): PlaceholderProvider = object : PlaceholderProvider {
        override val id: String = id
        override val affinity: ThreadAffinity = affinity
        override val perViewer: Boolean = perViewer
        override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue? = fn(viewer, args)
    }
}
