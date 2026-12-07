package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import cc.fraio.placard.surface.nametag.TargetPlayerState
import org.bukkit.Bukkit
import org.bukkit.attribute.Attribute
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.roundToInt

object BuiltinPlaceholders {
    fun registerAll(
        registry: PlaceholderRegistryImpl,
        snapshotLookup: (UUID) -> TargetPlayerState? = { null },
        pingLookup: (UUID) -> Int? = { null },
    ) {
        registry.register(provider("player_name", ThreadAffinity.ANY) { viewer, _ ->
            (viewer as? ViewerSessionImpl)?.namePlaceholderValue ?: PlaceholderValue(viewer.name)
        })
        registry.register(provider("player", ThreadAffinity.ANY) { viewer, _ ->
            (viewer as? ViewerSessionImpl)?.namePlaceholderValue ?: PlaceholderValue(viewer.name)
        })
        registry.register(provider("player_uuid", ThreadAffinity.ANY) { viewer, _ ->
            PlaceholderValue(viewer.uuid.toString())
        })
        registry.register(provider("online", ThreadAffinity.ANY, perViewer = false) { _, _ ->
            intValue(Bukkit.getOnlinePlayers().size)
        })
        registry.register(provider("ping", ThreadAffinity.ANY) { viewer, _ ->
            intValue(pingLookup(viewer.uuid) ?: Bukkit.getPlayer(viewer.uuid)?.ping ?: 0)
        })
        registry.register(provider("world", ThreadAffinity.ANY) { viewer, _ ->
            val world = snapshotLookup(viewer.uuid)?.world
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.world?.name
                ?: ""
            worldValue(world)
        })
        registry.register(provider("health", ThreadAffinity.ENTITY) { viewer, _ ->
            intValue(Bukkit.getPlayer(viewer.uuid)?.health?.roundToInt() ?: 0)
        })
        registry.register(provider("max_health", ThreadAffinity.ENTITY) { viewer, _ ->
            val player = Bukkit.getPlayer(viewer.uuid)
            intValue(player?.getAttribute(Attribute.MAX_HEALTH)?.value?.roundToInt() ?: 20)
        })
        registry.register(provider("level", ThreadAffinity.ENTITY) { viewer, _ ->
            intValue(Bukkit.getPlayer(viewer.uuid)?.level ?: 0)
        })
        registry.register(provider("x", ThreadAffinity.ANY) { viewer, _ ->
            val x = snapshotLookup(viewer.uuid)?.let { floor(it.x).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockX
                ?: 0
            intValue(x)
        })
        registry.register(provider("y", ThreadAffinity.ANY) { viewer, _ ->
            val y = snapshotLookup(viewer.uuid)?.let { floor(it.y).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockY
                ?: 0
            intValue(y)
        })
        registry.register(provider("z", ThreadAffinity.ANY) { viewer, _ ->
            val z = snapshotLookup(viewer.uuid)?.let { floor(it.z).toInt() }
                ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.location?.blockZ
                ?: 0
            intValue(z)
        })
        registry.register(provider("group", ThreadAffinity.ANY) { _, _ -> DEFAULT_GROUP })
        registry.register(provider("primary_group", ThreadAffinity.ANY) { _, _ -> DEFAULT_GROUP })
        registry.register(provider("group_weight", ThreadAffinity.ANY) { _, _ -> INT_VALUES[0] })
        registry.register(provider("weight", ThreadAffinity.ANY) { _, _ -> INT_VALUES[0] })
    }

    private val DEFAULT_GROUP = PlaceholderValue("default")
    private val INT_VALUES = Array(1025) { PlaceholderValue(it.toString()) }
    private val WORLD_VALUES = ConcurrentHashMap<String, PlaceholderValue>(8)

    private fun intValue(value: Int): PlaceholderValue =
        if (value in 0 until INT_VALUES.size) INT_VALUES[value] else PlaceholderValue(value.toString())

    private fun worldValue(world: String): PlaceholderValue {
        WORLD_VALUES[world]?.let { return it }
        if (WORLD_VALUES.size >= 64) WORLD_VALUES.clear()
        val created = PlaceholderValue(world)
        return WORLD_VALUES.putIfAbsent(world, created) ?: created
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
