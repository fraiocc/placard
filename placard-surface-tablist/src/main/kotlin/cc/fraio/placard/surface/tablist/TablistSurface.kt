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
            val pending = state.pendingResync ?: HashSet<UUID>(targets.size).also { state.pendingResync = it }
            pending.addAll(targets)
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
            if (state.lastHeader !== header && state.lastHeader != header ||
                state.lastFooter !== footer && state.lastFooter != footer
            ) {
                state.lastHeader = header
                state.lastFooter = footer
                engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, header, footer)
            }

            if (config.sortMode == TabSortMode.NONE) {
                clearSortTeams(viewer, state)
            }

            val supportsObjects = viewer.capabilities.supportsObjectComponents
            val batch = getRenderedBatch(viewer, config, supportsObjects, tick)
            val prevBatch = state.lastBatch
            val pending = state.pendingResync

            if (prevBatch === batch && pending.isNullOrEmpty()) {
                return
            }

            if (prevBatch === batch && !pending.isNullOrEmpty()) {
                val resyncUpdates = ArrayList<TabPlayerUpdate>(pending.size)
                val total = batch.entries.size
                val sendOrder = config.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
                for (targetUuid in pending) {
                    val idx = batch.indexByUuid[targetUuid] ?: continue
                    resyncUpdates += TabPlayerUpdate(
                        target = targetUuid,
                        displayName = batch.names[idx],
                        updateDisplayName = true,
                        listOrder = if (sendOrder) total - idx else 0,
                        updateListOrder = sendOrder,
                    )
                }
                pending.clear()
                if (resyncUpdates.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resyncUpdates)
                }
                return
            }

            val total = batch.entries.size
            val supportsListOrder = viewer.capabilities.supportsListOrder
            val sendOrder = config.sortMode != TabSortMode.NONE && supportsListOrder

            if (prevBatch == null && supportsListOrder) {
                val full = batch.fullUpdates(sendOrder)
                if (full.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, full)
                }
                pending?.clear()
                state.lastBatch = batch
                return
            }

            val updates = ArrayList<TabPlayerUpdate>()
            for (index in batch.entries.indices) {
                val target = batch.entries[index]
                val displayName = batch.names[index]
                val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
                val force = pending != null && pending.contains(target.uuid)

                val nameChanged = force ||
                    prevIdx == null ||
                    (prevBatch.names[prevIdx] !== displayName && prevBatch.names[prevIdx] != displayName)

                var orderChanged = false
                var newOrder = 0
                if (config.sortMode != TabSortMode.NONE) {
                    if (supportsListOrder) {
                        newOrder = total - index
                        val prevOrder = if (prevIdx != null && prevBatch.sortMode != TabSortMode.NONE) {
                            prevBatch.entries.size - prevIdx
                        } else {
                            -1
                        }
                        if (force || prevOrder != newOrder) {
                            orderChanged = true
                        }
                    } else {
                        val sortTeams = state.lastSortTeams ?: HashMap<UUID, String>().also { state.lastSortTeams = it }
                        val teamName = "plcd_%04d_%06x".format(index, target.uuid.hashCode() and 0xFFFFFF)
                        if (sortTeams[target.uuid] != teamName) {
                            sortTeams[target.uuid]?.let { oldTeam ->
                                engine.packetBackend.scoreboard.sendTeam(
                                    viewer.uuid,
                                    TeamSpec(name = oldTeam, action = TeamAction.REMOVE),
                                )
                            }
                            sortTeams[target.uuid] = teamName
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
                    updates += TabPlayerUpdate(
                        target = target.uuid,
                        displayName = if (nameChanged) displayName else null,
                        updateDisplayName = nameChanged,
                        listOrder = newOrder,
                        updateListOrder = orderChanged,
                    )
                }
            }

            if (updates.isNotEmpty()) {
                engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, updates)
            }

            pruneOfflineSortTeams(viewer, state, batch)
            pending?.clear()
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
            if (existing != null && existing.sortMode == config.sortMode && sameBatchContent(existing, entries, names)) {
                existing.tick = tick
                existing
            } else {
                val indexByUuid = HashMap<UUID, Int>(entries.size * 2)
                for (i in entries.indices) {
                    indexByUuid[entries[i].uuid] = i
                }
                CachedRenderedBatch(tick, config.sortMode, entries, names, indexByUuid)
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
        val cap = maxOf(MIN_NAME_CACHE_SIZE, engine.viewers.all().size * 2)
        if (renderedNameCache.size >= cap) {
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

    private fun pruneOfflineSortTeams(viewer: ViewerSession, state: TabState, batch: CachedRenderedBatch) {
        val sortTeams = state.lastSortTeams ?: return
        if (sortTeams.isEmpty()) return
        val iterator = sortTeams.entries.iterator()
        while (iterator.hasNext()) {
            val (uuid, teamName) = iterator.next()
            if (uuid !in batch.indexByUuid) {
                iterator.remove()
                engine.packetBackend.scoreboard.sendTeam(
                    viewer.uuid,
                    TeamSpec(name = teamName, action = TeamAction.REMOVE),
                )
            }
        }
    }

    private fun clearSortTeams(viewer: ViewerSession, state: TabState) {
        val sortTeams = state.lastSortTeams ?: return
        if (sortTeams.isEmpty()) return
        for (oldTeam in sortTeams.values) {
            engine.packetBackend.scoreboard.sendTeam(
                viewer.uuid,
                TeamSpec(name = oldTeam, action = TeamAction.REMOVE),
            )
        }
        sortTeams.clear()
    }

    private fun renderLines(lines: List<String>, ctx: RenderContext): Component {
        if (lines.isEmpty()) return Component.empty()
        if (lines.size == 1) return engine.templates.compile(lines[0]).render(ctx)
        val rendered = ArrayList<Component>(lines.size)
        for (line in lines) {
            rendered.add(engine.templates.compile(line).render(ctx))
        }
        return Component.join(JoinConfiguration.newlines(), rendered)
    }

    private fun clearViewerState(viewer: ViewerSession, state: TabState) {
        if (state.lastHeader != null || state.lastFooter != null) {
            state.lastHeader = null
            state.lastFooter = null
            engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, Component.empty(), Component.empty())
        }
        val prevEntries = state.lastBatch?.entries
        if (!prevEntries.isNullOrEmpty()) {
            val resetUpdates = prevEntries.map { target ->
                TabPlayerUpdate(target = target.uuid, displayName = null, updateDisplayName = true)
            }
            engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resetUpdates)
        }
        state.lastBatch = null
        state.pendingResync?.clear()
        clearSortTeams(viewer, state)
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
        val sortMode: TabSortMode,
        val entries: List<ViewerSession>,
        val names: List<Component>,
        val indexByUuid: Map<UUID, Int>,
    ) {
        @Volatile
        private var cachedFullWithOrder: List<TabPlayerUpdate>? = null

        @Volatile
        private var cachedFullNoOrder: List<TabPlayerUpdate>? = null

        fun fullUpdates(includeOrder: Boolean): List<TabPlayerUpdate> {
            val existing = if (includeOrder) cachedFullWithOrder else cachedFullNoOrder
            if (existing != null) return existing
            val total = entries.size
            val built = ArrayList<TabPlayerUpdate>(total)
            for (i in entries.indices) {
                built.add(
                    TabPlayerUpdate(
                        target = entries[i].uuid,
                        displayName = names[i],
                        updateDisplayName = true,
                        listOrder = if (includeOrder) total - i else 0,
                        updateListOrder = includeOrder,
                    ),
                )
            }
            if (includeOrder) cachedFullWithOrder = built else cachedFullNoOrder = built
            return built
        }
    }

    private class TabState(
        var lastHeader: Component? = null,
        var lastFooter: Component? = null,
        var lastBatch: CachedRenderedBatch? = null,
        var pendingResync: MutableSet<UUID>? = null,
        var lastSortTeams: MutableMap<UUID, String>? = null,
    )

    private companion object {
        const val MIN_NAME_CACHE_SIZE = 4096
    }
}
