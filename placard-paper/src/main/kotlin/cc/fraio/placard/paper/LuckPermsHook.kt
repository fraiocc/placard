package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import net.luckperms.api.LuckPerms
import net.luckperms.api.LuckPermsProvider
import net.luckperms.api.event.EventSubscription
import net.luckperms.api.event.group.GroupDataRecalculateEvent
import net.luckperms.api.event.user.UserDataRecalculateEvent
import net.luckperms.api.model.user.User
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PlayerRankSnapshot(
    val primaryGroup: String = "default",
    val inheritedGroups: Set<String> = emptySet(),
    val prefix: String = "",
    val suffix: String = "",
    val weight: Int = 0,
    val meta: Map<String, String> = emptyMap(),
) {
    val primaryGroupValue: PlaceholderValue = PlaceholderValue(primaryGroup)
    val prefixValue: PlaceholderValue = PlaceholderValue(prefix, trustedMiniMessage = true)
    val suffixValue: PlaceholderValue = PlaceholderValue(suffix, trustedMiniMessage = true)
    val weightValue: PlaceholderValue = PlaceholderValue(weight.toString())
    val metaValues: Map<String, PlaceholderValue> = if (meta.isEmpty()) emptyMap() else meta.mapValues { PlaceholderValue(it.value) }
}

class LuckPermsHook private constructor(
    private val luckPerms: LuckPerms,
    private val engine: PlacardEngine,
) {
    private val snapshots = ConcurrentHashMap<UUID, PlayerRankSnapshot>()
    private val subscriptions = mutableListOf<EventSubscription<*>>()

    fun install() {
        registerPlaceholders()

        subscriptions += luckPerms.eventBus.subscribe(UserDataRecalculateEvent::class.java) { event ->
            val uuid = event.user.uniqueId
            if (engine.viewers.get(uuid) == null) {
                snapshots.remove(uuid)
                return@subscribe
            }
            val next = buildSnapshot(event.user)
            val prev = snapshots.put(uuid, next)
            if (prev != next) {
                notifyViewerUpdated(uuid)
            }
        }

        subscriptions += luckPerms.eventBus.subscribe(GroupDataRecalculateEvent::class.java) { _ ->
            for (viewer in engine.viewers.all()) {
                val user = luckPerms.userManager.getUser(viewer.uuid) ?: continue
                val next = buildSnapshot(user)
                val prev = snapshots.put(viewer.uuid, next)
                if (prev != next) {
                    notifyViewerUpdated(viewer.uuid)
                }
            }
        }
    }

    fun refreshPlayer(uuid: UUID) {
        val user = luckPerms.userManager.getUser(uuid)
        if (user != null) {
            snapshots[uuid] = buildSnapshot(user)
        }
    }

    fun snapshot(uuid: UUID): PlayerRankSnapshot? {
        snapshots[uuid]?.let { return it }
        val user = luckPerms.userManager.getUser(uuid) ?: return null
        val built = buildSnapshot(user)
        snapshots[uuid] = built
        return built
    }

    fun clear(uuid: UUID) {
        snapshots.remove(uuid)
    }

    fun uninstall() {
        for (sub in subscriptions) {
            runCatching { sub.close() }
        }
        subscriptions.clear()
        snapshots.clear()
    }

    private fun registerPlaceholders() {
        val reg = engine.placeholders
        reg.register(provider("group") { viewer, _ ->
            snapshot(viewer.uuid)?.primaryGroupValue ?: EMPTY_GROUP
        })
        reg.register(provider("primary_group") { viewer, _ ->
            snapshot(viewer.uuid)?.primaryGroupValue ?: EMPTY_GROUP
        })
        reg.register(provider("prefix") { viewer, _ ->
            snapshot(viewer.uuid)?.prefixValue ?: EMPTY_VALUE
        })
        reg.register(provider("lp_prefix") { viewer, _ ->
            snapshot(viewer.uuid)?.prefixValue ?: EMPTY_VALUE
        })
        reg.register(provider("suffix") { viewer, _ ->
            snapshot(viewer.uuid)?.suffixValue ?: EMPTY_VALUE
        })
        reg.register(provider("lp_suffix") { viewer, _ ->
            snapshot(viewer.uuid)?.suffixValue ?: EMPTY_VALUE
        })
        reg.register(provider("group_weight") { viewer, _ ->
            snapshot(viewer.uuid)?.weightValue ?: ZERO_VALUE
        })
        reg.register(provider("weight") { viewer, _ ->
            snapshot(viewer.uuid)?.weightValue ?: ZERO_VALUE
        })
        reg.register(provider("meta") { viewer, args ->
            if (args.isBlank()) return@provider EMPTY_VALUE
            snapshot(viewer.uuid)?.metaValues?.get(args.lowercase()) ?: EMPTY_VALUE
        })
    }

    private fun buildSnapshot(user: User): PlayerRankSnapshot {
        val cachedMeta = user.cachedData.metaData
        val primary = user.primaryGroup.lowercase()
        val queryOptions = luckPerms.contextManager.getQueryOptions(user).orElseGet {
            luckPerms.contextManager.staticQueryOptions
        }
        val inherited = user.getInheritedGroups(queryOptions)
        val groupNames = HashSet<String>(inherited.size + 1)
        groupNames.add(primary)
        var maxWeight = 0
        for (group in inherited) {
            groupNames.add(group.name.lowercase())
            val w = group.weight.orElse(0)
            if (w > maxWeight) maxWeight = w
        }
        val primaryWeight = luckPerms.groupManager.getGroup(primary)?.weight?.orElse(0) ?: 0
        val weight = if (primaryWeight > 0) primaryWeight else maxWeight

        val rawMeta = cachedMeta.meta
        val flatMeta = if (rawMeta.isEmpty()) {
            emptyMap()
        } else {
            val map = HashMap<String, String>(rawMeta.size)
            for ((k, values) in rawMeta) {
                val first = values.firstOrNull()
                if (first != null) {
                    map[k.lowercase()] = first
                }
            }
            map
        }

        return PlayerRankSnapshot(
            primaryGroup = primary,
            inheritedGroups = groupNames,
            prefix = cachedMeta.prefix ?: "",
            suffix = cachedMeta.suffix ?: "",
            weight = weight,
            meta = flatMeta,
        )
    }

    private fun notifyViewerUpdated(uuid: UUID) {
        engine.scheduler.runPlayer(uuid) {
            val session = engine.viewers.get(uuid) ?: return@runPlayer
            engine.reevaluateProfile(session)
            for (surface in engine.registeredSurfaces()) {
                session.markDirty(surface.id)
            }
        }
    }

    private fun provider(
        id: String,
        fn: (ViewerSession, String) -> PlaceholderValue?,
    ): PlaceholderProvider = object : PlaceholderProvider {
        override val id: String = id
        override val affinity: ThreadAffinity = ThreadAffinity.ANY
        override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue? = fn(viewer, args)
    }

    companion object {
        private val EMPTY_VALUE = PlaceholderValue("")
        private val EMPTY_GROUP = PlaceholderValue("default")
        private val ZERO_VALUE = PlaceholderValue("0")

        fun tryCreate(engine: PlacardEngine): LuckPermsHook? {
            val api = runCatching { LuckPermsProvider.get() }.getOrNull() ?: return null
            return LuckPermsHook(api, engine)
        }
    }
}
