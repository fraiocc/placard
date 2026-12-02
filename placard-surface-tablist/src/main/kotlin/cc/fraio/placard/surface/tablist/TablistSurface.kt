package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TablistSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "tablist"

    private val states = ConcurrentHashMap<UUID, TabState>()
    private val renderedNameCache = ConcurrentHashMap<FormatCacheKey, CachedName>()
    private val sortedListCache = ConcurrentHashMap<SortCacheKey, CachedOrder>()
    private val renderedBatchCache = ConcurrentHashMap<RenderedBatchKey, CachedRenderedBatch>()

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { TabState() }
        sortedListCache.clear()
        renderedBatchCache.clear()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        renderedNameCache.keys.removeIf { it.targetUuid == viewer.uuid }
        sortedListCache.clear()
        renderedBatchCache.clear()
        if (state != null) {
            synchronized(state) {
                clearViewerState(viewer, state)
            }
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.lastHeader = null
                state.lastFooter = null
            }
        }
        sortedListCache.clear()
        renderedBatchCache.clear()
        viewer.markDirty(id)
    }

    fun clearCaches() {
        renderedNameCache.clear()
        sortedListCache.clear()
        renderedBatchCache.clear()
    }

    override fun onPlayerInfoAdded(viewer: UUID, targets: List<UUID>) {
        val state = states[viewer] ?: return
        synchronized(state) {
            state.lastBatch = null
            for (target in targets) {
                state.lastNames.remove(target)
                state.lastOrders.remove(target)
            }
        }
    }

    override fun tick(viewer: ViewerSession) {
        val state = states.computeIfAbsent(viewer.uuid) { TabState() }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                clearViewerState(viewer, state)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? TablistConfig
            if (config == null) {
                clearViewerState(viewer, state)
                return
            }
            val tick = engine.currentTick()
            val ctx = RenderContext(viewer, tick)

            val header = renderLines(config.header, ctx)
            val footer = renderLines(config.footer, ctx)
            if (state.lastHeader != header || state.lastFooter != footer) {
                state.lastHeader = header
                state.lastFooter = footer
                engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, header, footer)
            }

            if (config.sortMode == TabSortMode.NONE && state.lastSortTeams.isNotEmpty()) {
                for (oldTeam in state.lastSortTeams.values) {
                    engine.packetBackend.scoreboard.sendTeam(
                        viewer.uuid,
                        TeamSpec(name = oldTeam, action = TeamAction.REMOVE),
                    )
                }
                state.lastSortTeams.clear()
            }

            val supportsObjects = viewer.capabilities.supportsObjectComponents
            val batch = getRenderedBatch(viewer, config, supportsObjects, tick)
            if (state.lastBatch === batch) {
                return
            }
            val entries = batch.entries
            val names = batch.names
            val activeUuids = state.scratchActiveUuids
            activeUuids.clear()
            val batchUpdates = state.scratchBatchUpdates
            batchUpdates.clear()
            val total = entries.size

            for (index in entries.indices) {
                val target = entries[index]
                activeUuids.add(target.uuid)
                val displayName = names[index]

                val prevName = state.lastNames[target.uuid]
                val nameChanged = prevName !== displayName && prevName != displayName
                if (nameChanged) {
                    state.lastNames[target.uuid] = displayName
                }

                var orderChanged = false
                var newOrder = 0
                if (config.sortMode != TabSortMode.NONE) {
                    if (viewer.capabilities.supportsListOrder) {
                        newOrder = total - index
                        if (state.lastOrders[target.uuid] != newOrder) {
                            state.lastOrders[target.uuid] = newOrder
                            orderChanged = true
                        }
                    } else {
                        val teamName = "plcd_%04d_%06x".format(index, target.uuid.hashCode() and 0xFFFFFF)
                        if (state.lastSortTeams[target.uuid] != teamName) {
                            state.lastSortTeams[target.uuid]?.let { oldTeam ->
                                engine.packetBackend.scoreboard.sendTeam(
                                    viewer.uuid,
                                    TeamSpec(name = oldTeam, action = TeamAction.REMOVE),
                                )
                            }
                            state.lastSortTeams[target.uuid] = teamName
                            engine.packetBackend.scoreboard.sendTeam(
                                viewer.uuid,
                                TeamSpec(
                                    name = teamName,
                                    action = TeamAction.CREATE,
                                    entries = listOf(target.name),
                                ),
                            )
                        }
                    }
                }

                if (nameChanged || orderChanged) {
                    batchUpdates += TabPlayerUpdate(
                        target = target.uuid,
                        displayName = if (nameChanged) displayName else null,
                        updateDisplayName = nameChanged,
                        listOrder = newOrder,
                        updateListOrder = orderChanged,
                    )
                }
            }

            if (batchUpdates.isNotEmpty()) {
                engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, batchUpdates.toList())
            }

            pruneOfflineTargets(viewer, state, activeUuids)
            state.lastBatch = batch
        }
    }

    private fun getRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
    ): CachedRenderedBatch {
        val key = RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
        val fast = renderedBatchCache[key]
        if (fast != null && fast.tick == tick) {
            return fast
        }
        if (renderedBatchCache.size >= 64) {
            renderedBatchCache.clear()
        }
        return renderedBatchCache.compute(key) { _, existing ->
            if (existing != null && existing.tick == tick) {
                return@compute existing
            }
            val entries = getSortedEntries(config, tick)
            val names = ArrayList<Component>(entries.size)
            for (target in entries) {
                names.add(getRenderedPlayerName(viewer, target, config.playerFormat, supportsObjects, tick))
            }
            if (existing != null && sameBatchContent(existing, entries, names)) {
                existing.tick = tick
                existing
            } else {
                CachedRenderedBatch(tick, entries, names)
            }
        }!!
    }

    private fun sameBatchContent(
        existing: CachedRenderedBatch,
        entries: List<ViewerSession>,
        names: List<Component>,
    ): Boolean {
        if (existing.entries.size != entries.size) return false
        for (i in entries.indices) {
            if (existing.entries[i].uuid != entries[i].uuid) return false
            if (existing.names[i] !== names[i] && existing.names[i] != names[i]) return false
        }
        return true
    }

    private fun getRenderedPlayerName(
        viewer: ViewerSession,
        target: ViewerSession,
        format: String,
        supportsObjects: Boolean,
        tick: Long,
    ): Component {
        val key = FormatCacheKey(target.uuid, format, supportsObjects)
        val cached = renderedNameCache[key]
        if (cached != null && cached.tick == tick) {
            return cached.component
        }
        val rendered = engine.templates.compile(format).render(RenderContext(viewer, tick, target.uuid))
        val stableComponent = if (cached != null && cached.component == rendered) cached.component else rendered
        if (renderedNameCache.size >= MAX_NAME_CACHE_SIZE) {
            renderedNameCache.clear()
        }
        renderedNameCache[key] = CachedName(tick, stableComponent)
        return stableComponent
    }

    private fun getSortedEntries(config: TablistConfig, tick: Long): List<ViewerSession> {
        val key = SortCacheKey(config.sortMode, config.sortPlaceholder)
        val cached = sortedListCache[key]
        if (cached != null && cached.tick == tick) {
            return cached.entries
        }
        val sorted = sortEntries(engine.viewers.all(), config)
        sortedListCache[key] = CachedOrder(tick, sorted)
        return sorted
    }

    private fun sortEntries(all: Collection<ViewerSession>, config: TablistConfig): List<ViewerSession> =
        when (config.sortMode) {
            TabSortMode.NONE -> all.toList()
            TabSortMode.ALPHABETICAL -> all.sortedBy { it.name.lowercase() }
            TabSortMode.PROFILE_PRIORITY -> all.sortedWith(
                compareByDescending<ViewerSession> { it.activeProfile?.priority ?: 0 }
                    .thenBy { it.name.lowercase() },
            )
            TabSortMode.PLACEHOLDER -> {
                val phKey = config.sortPlaceholder.trim().removePrefix("%").removeSuffix("%")
                val scored = all.map { session ->
                    val score = engine.placeholders.resolve(session, phKey)?.text?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                    session to score
                }
                scored.sortedWith(
                    compareByDescending<Pair<ViewerSession, Double>> { it.second }
                        .thenBy { it.first.name.lowercase() },
                ).map { it.first }
            }
        }

    private fun pruneOfflineTargets(viewer: ViewerSession, state: TabState, activeUuids: Set<UUID>) {
        if (state.lastNames.size == activeUuids.size && state.lastOrders.size <= activeUuids.size && state.lastSortTeams.isEmpty()) {
            return
        }
        state.lastNames.keys.removeIf { it !in activeUuids }
        state.lastOrders.keys.removeIf { it !in activeUuids }
        val staleTeams = state.lastSortTeams.entries.filter { it.key !in activeUuids }
        for ((uuid, teamName) in staleTeams) {
            state.lastSortTeams.remove(uuid)
            engine.packetBackend.scoreboard.sendTeam(
                viewer.uuid,
                TeamSpec(name = teamName, action = TeamAction.REMOVE),
            )
        }
    }

    private fun renderLines(lines: List<String>, ctx: RenderContext): Component {
        if (lines.isEmpty()) return Component.empty()
        return Component.join(
            JoinConfiguration.newlines(),
            lines.map { engine.templates.compile(it).render(ctx) },
        )
    }

    private fun clearViewerState(viewer: ViewerSession, state: TabState) {
        state.lastBatch = null
        if (state.lastHeader != null || state.lastFooter != null) {
            state.lastHeader = null
            state.lastFooter = null
            engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, Component.empty(), Component.empty())
        }
        val resetUpdates = state.lastNames.keys.map { uuid ->
            TabPlayerUpdate(target = uuid, displayName = null, updateDisplayName = true)
        }
        if (resetUpdates.isNotEmpty()) {
            engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resetUpdates)
        }
        state.lastNames.clear()
        state.lastOrders.clear()
        for (teamName in state.lastSortTeams.values) {
            engine.packetBackend.scoreboard.sendTeam(
                viewer.uuid,
                TeamSpec(name = teamName, action = TeamAction.REMOVE),
            )
        }
        state.lastSortTeams.clear()
    }

    private data class FormatCacheKey(
        val targetUuid: UUID,
        val format: String,
        val supportsObjects: Boolean,
    )

    private class CachedName(val tick: Long, val component: Component)

    private data class SortCacheKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
    )

    private class CachedOrder(val tick: Long, val entries: List<ViewerSession>)

    private data class RenderedBatchKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val format: String,
        val supportsObjects: Boolean,
    )

    private class CachedRenderedBatch(
        @Volatile var tick: Long,
        val entries: List<ViewerSession>,
        val names: List<Component>,
    )

    private class TabState(
        var lastHeader: Component? = null,
        var lastFooter: Component? = null,
        var lastBatch: CachedRenderedBatch? = null,
        val lastNames: MutableMap<UUID, Component> = HashMap(),
        val lastOrders: MutableMap<UUID, Int> = HashMap(),
        val lastSortTeams: MutableMap<UUID, String> = HashMap(),
        val scratchActiveUuids: MutableSet<UUID> = HashSet(),
        val scratchBatchUpdates: MutableList<TabPlayerUpdate> = ArrayList(),
    )

    private companion object {
        const val MAX_NAME_CACHE_SIZE = 4096
    }
}
