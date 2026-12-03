package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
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
    private val batchCache = TablistBatchCache(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { TabState() }
        batchCache.markStale()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        batchCache.onViewerQuit(viewer.uuid)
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
                state.lastConfig = null
                state.lastHeaderLines = emptyArray()
                state.lastFooterLines = emptyArray()
            }
        }
        batchCache.invalidateBatches()
        viewer.markDirty(id)
    }

    fun clearCaches() {
        batchCache.clearAll()
    }

    override fun onPlayerInfoAdded(viewer: UUID, targets: List<UUID>) {
        val state = states[viewer] ?: return
        val pending = state.pendingResync ?: ConcurrentHashMap.newKeySet<UUID>(targets.size).also { state.pendingResync = it }
        pending.addAll(targets)
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            states.computeIfAbsent(viewer.uuid) { TabState() }
        }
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

            if (state.lastConfig !== config) {
                state.lastConfig = config
                state.compiledHeader = Array(config.header.size) { engine.templates.compile(config.header[it]) }
                state.compiledFooter = Array(config.footer.size) { engine.templates.compile(config.footer[it]) }
                state.lastHeaderLines = arrayOfNulls(config.header.size)
                state.lastFooterLines = arrayOfNulls(config.footer.size)
                state.lastHeader = null
                state.lastFooter = null
            }

            val nextHeader = renderLinesIfChanged(state.compiledHeader, state.lastHeaderLines, state.lastHeader, ctx)
            val nextFooter = renderLinesIfChanged(state.compiledFooter, state.lastFooterLines, state.lastFooter, ctx)
            if (nextHeader != null || nextFooter != null) {
                val resolvedHeader = nextHeader ?: state.lastHeader ?: Component.empty()
                val resolvedFooter = nextFooter ?: state.lastFooter ?: Component.empty()
                if (state.lastHeader !== resolvedHeader && state.lastHeader != resolvedHeader ||
                    state.lastFooter !== resolvedFooter && state.lastFooter != resolvedFooter
                ) {
                    state.lastHeader = resolvedHeader
                    state.lastFooter = resolvedFooter
                    engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, resolvedHeader, resolvedFooter)
                }
            }

            if (config.sortMode == TabSortMode.NONE) {
                clearSortTeams(viewer, state)
            }

            val supportsObjects = viewer.capabilities.supportsObjectComponents
            val batch = batchCache.getRenderedBatch(viewer, config, supportsObjects, tick)
            val prevBatch = state.lastBatch
            val pending = state.pendingResync

            if (prevBatch === batch && pending.isNullOrEmpty()) {
                return
            }

            if (prevBatch === batch && !pending.isNullOrEmpty()) {
                val resyncUpdates = ArrayList<TabPlayerUpdate>(pending.size)
                val total = batch.entries.size
                val sendOrder = config.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
                val iter = pending.iterator()
                while (iter.hasNext()) {
                    val targetUuid = iter.next()
                    iter.remove()
                    val idx = batch.indexByUuid[targetUuid] ?: continue
                    resyncUpdates += TabPlayerUpdate(
                        target = targetUuid,
                        displayName = batch.names[idx],
                        updateDisplayName = true,
                        listOrder = if (sendOrder) total - idx else 0,
                        updateListOrder = sendOrder,
                    )
                }
                if (resyncUpdates.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resyncUpdates)
                }
                return
            }

            val entries = batch.entries
            val names = batch.names
            val total = entries.size
            val useListOrder = config.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
            val useLegacySortTeams = config.sortMode != TabSortMode.NONE && !viewer.capabilities.supportsListOrder

            if (prevBatch == null && !useLegacySortTeams) {
                val full = batch.fullUpdates(useListOrder)
                if (full.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, full)
                }
                if (pending != null && pending.isNotEmpty()) {
                    for (entry in entries) {
                        pending.remove(entry.uuid)
                    }
                }
                state.lastBatch = batch
                return
            }

            if (prevBatch != null && prevBatch.id == batch.prevBatchId && pending.isNullOrEmpty() && !useLegacySortTeams) {
                val delta = batch.deltaUpdates(useListOrder)
                if (delta != null) {
                    if (delta.isNotEmpty()) {
                        engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, delta)
                    }
                    state.lastBatch = batch
                    return
                }
            }

            val prevTotal = prevBatch?.entries?.size ?: 0
            val prevHadOrder = prevBatch != null && prevBatch.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
            val updates = ArrayList<TabPlayerUpdate>()

            for (i in entries.indices) {
                val target = entries[i]
                val displayName = names[i]
                val forced = pending != null && pending.remove(target.uuid)
                val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
                val prevName = if (prevIdx != null) prevBatch.names[prevIdx] else null
                val nameChanged = forced || prevName == null || (prevName !== displayName && prevName != displayName)

                var orderChanged = false
                var newOrder = 0
                if (useListOrder) {
                    newOrder = total - i
                    val prevOrder = if (prevIdx != null && prevHadOrder) prevTotal - prevIdx else Int.MIN_VALUE
                    if (forced || prevOrder != newOrder) {
                        orderChanged = true
                    }
                } else if (useLegacySortTeams) {
                    val teamName = "plcd_s_${i.toString().padStart(4, '0')}"
                    val sortTeams = state.lastSortTeams ?: HashMap<UUID, String>().also { state.lastSortTeams = it }
                    val prevTeam = sortTeams[target.uuid]
                    if (prevTeam != teamName) {
                        if (prevTeam != null) {
                            engine.packetBackend.scoreboard.sendTeam(
                                viewer.uuid,
                                TeamSpec(name = prevTeam, action = TeamAction.REMOVE),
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
            state.lastBatch = batch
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

    private fun renderLinesIfChanged(
        templates: Array<Template>,
        lastLines: Array<Component?>,
        lastJoined: Component?,
        ctx: RenderContext,
    ): Component? {
        if (templates.isEmpty()) {
            return if (lastJoined == null) Component.empty() else null
        }
        if (templates.size == 1) {
            val rendered = templates[0].render(ctx)
            if (lastJoined != null && lastLines[0] === rendered) return null
            lastLines[0] = rendered
            return rendered
        }
        var changed = lastJoined == null
        for (i in templates.indices) {
            val rendered = templates[i].render(ctx)
            if (lastLines[i] !== rendered) {
                lastLines[i] = rendered
                changed = true
            }
        }
        if (!changed) return null
        val list = ArrayList<Component>(templates.size)
        for (i in templates.indices) {
            list.add(lastLines[i] ?: Component.empty())
        }
        return Component.join(JoinConfiguration.newlines(), list)
    }

    private fun clearViewerState(viewer: ViewerSession, state: TabState) {
        if (state.lastHeader != null || state.lastFooter != null) {
            state.lastHeader = null
            state.lastFooter = null
            state.lastHeaderLines.fill(null)
            state.lastFooterLines.fill(null)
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

    private class TabState(
        var lastHeader: Component? = null,
        var lastFooter: Component? = null,
        var lastConfig: TablistConfig? = null,
        var compiledHeader: Array<Template> = emptyArray(),
        var compiledFooter: Array<Template> = emptyArray(),
        var lastHeaderLines: Array<Component?> = emptyArray(),
        var lastFooterLines: Array<Component?> = emptyArray(),
        var lastBatch: CachedRenderedBatch? = null,
        @Volatile var pendingResync: ConcurrentHashMap.KeySetView<UUID, Boolean>? = null,
        var lastSortTeams: MutableMap<UUID, String>? = null,
    )
}
