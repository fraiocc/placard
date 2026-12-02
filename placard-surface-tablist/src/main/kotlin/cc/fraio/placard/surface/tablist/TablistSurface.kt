package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class TablistSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "tablist"

    private val states = ConcurrentHashMap<UUID, TabState>()
    private val renderedNameCache = ConcurrentHashMap<UUID, CachedName>()
    private val sortedListCache = ConcurrentHashMap<SortCacheKey, CachedOrder>()
    private val renderedBatchCache = ConcurrentHashMap<RenderedBatchKey, CachedRenderedBatch>()
    private val buildingBatch = AtomicBoolean(false)

    @Volatile
    private var hotBatch: CachedRenderedBatch? = null

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { TabState() }
        invalidateBatchCaches()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        renderedNameCache.remove(viewer.uuid)
        invalidateBatchCaches()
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
        invalidateBatchCaches()
        viewer.markDirty(id)
    }

    fun clearCaches() {
        renderedNameCache.clear()
        invalidateBatchCaches()
    }

    private fun invalidateBatchCaches() {
        hotBatch = null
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
        val hot = hotBatch
        if (hot != null && hot.matches(config, supportsObjects)) {
            if (hot.tick == tick) return hot
            if (!buildingBatch.compareAndSet(false, true)) {
                return hot
            }
            return try {
                val rebuilt = buildRenderedBatch(viewer, config, supportsObjects, tick, hot)
                hotBatch = rebuilt
                renderedBatchCache[RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)] = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }

        val key = RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
        val fast = renderedBatchCache[key]
        if (fast != null && fast.tick == tick) {
            hotBatch = fast
            return fast
        }
        if (fast != null && !buildingBatch.compareAndSet(false, true)) {
            return fast
        }
        if (fast != null) {
            return try {
                val rebuilt = buildRenderedBatch(viewer, config, supportsObjects, tick, fast)
                renderedBatchCache[key] = rebuilt
                hotBatch = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }
        if (renderedBatchCache.size >= 64) {
            renderedBatchCache.clear()
        }
        val created = renderedBatchCache.compute(key) { _, existing ->
            if (existing != null && existing.tick == tick) {
                return@compute existing
            }
            buildRenderedBatch(viewer, config, supportsObjects, tick, existing)
        }!!
        hotBatch = created
        return created
    }

    private fun buildRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
        existing: CachedRenderedBatch?,
    ): CachedRenderedBatch {
        val entries = getSortedEntries(config, tick)
        val compiledFormat = engine.templates.compile(config.playerFormat)
        val cacheCap = maxOf(MIN_NAME_CACHE_SIZE, entries.size * 2)
        val names = ArrayList<Component>(entries.size)
        for (target in entries) {
            names.add(getRenderedPlayerName(viewer, target, config.playerFormat, compiledFormat, supportsObjects, tick, cacheCap))
        }
        return if (existing != null && existing.sortMode == config.sortMode && sameBatchContent(existing, entries, names)) {
            existing.tick = tick
            existing
        } else {
            val indexByUuid = HashMap<UUID, Int>(entries.size * 2)
            for (i in entries.indices) {
                indexByUuid[entries[i].uuid] = i
            }
            CachedRenderedBatch(
                tick = tick,
                sortMode = config.sortMode,
                sortPlaceholder = config.sortPlaceholder,
                format = config.playerFormat,
                supportsObjects = supportsObjects,
                entries = entries,
                names = names,
                indexByUuid = indexByUuid,
            )
        }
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
        compiledFormat: Template,
        supportsObjects: Boolean,
        tick: Long,
        cacheCap: Int,
    ): Component {
        val cached = renderedNameCache[target.uuid]
        if (cached != null &&
            cached.tick == tick &&
            cached.supportsObjects == supportsObjects &&
            (cached.format === format || cached.format == format)
        ) {
            return cached.component
        }
        val rendered = compiledFormat.render(RenderContext(viewer, tick, target.uuid))
        val sameKey = cached != null && cached.supportsObjects == supportsObjects && (cached.format === format || cached.format == format)
        val stableComponent = if (sameKey && cached.component == rendered) cached.component else rendered
        if (renderedNameCache.size >= cacheCap) {
            renderedNameCache.clear()
        }
        renderedNameCache[target.uuid] = CachedName(tick, format, supportsObjects, stableComponent)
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

    private fun lowerNameOf(session: ViewerSession): String =
        (session as? ViewerSessionImpl)?.nameLower ?: session.name.lowercase()

    private fun sortEntries(all: Collection<ViewerSession>, config: TablistConfig): List<ViewerSession> =
        when (config.sortMode) {
            TabSortMode.NONE -> all.toList()
            TabSortMode.ALPHABETICAL -> {
                val indexed = ArrayList<Pair<ViewerSession, String>>(all.size)
                for (session in all) indexed.add(session to lowerNameOf(session))
                indexed.sortBy { it.second }
                indexed.map { it.first }
            }
            TabSortMode.PROFILE_PRIORITY -> {
                val indexed = ArrayList<Triple<ViewerSession, Int, String>>(all.size)
                for (session in all) {
                    indexed.add(Triple(session, session.activeProfile?.priority ?: 0, lowerNameOf(session)))
                }
                indexed.sortWith(compareByDescending<Triple<ViewerSession, Int, String>> { it.second }.thenBy { it.third })
                indexed.map { it.first }
            }
            TabSortMode.PLACEHOLDER -> {
                val phKey = config.sortPlaceholder.trim().removePrefix("%").removeSuffix("%")
                val scored = ArrayList<ScoredEntry>(all.size)
                for (session in all) {
                    val score = engine.placeholders.resolve(session, phKey)?.text?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                    scored.add(ScoredEntry(session, score, lowerNameOf(session)))
                }
                scored.sortWith(
                    compareByDescending<ScoredEntry> { it.score }
                        .thenBy { it.lowerName },
                )
                val result = ArrayList<ViewerSession>(scored.size)
                for (entry in scored) result.add(entry.session)
                result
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
            list.add(lastLines[i]!!)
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

    private class CachedName(
        val tick: Long,
        val format: String,
        val supportsObjects: Boolean,
        val component: Component,
    )

    private class ScoredEntry(
        val session: ViewerSession,
        val score: Double,
        val lowerName: String,
    )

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
        val sortPlaceholder: String,
        val format: String,
        val supportsObjects: Boolean,
        val entries: List<ViewerSession>,
        val names: List<Component>,
        val indexByUuid: Map<UUID, Int>,
    ) {
        fun matches(config: TablistConfig, supportsObjects: Boolean): Boolean =
            this.supportsObjects == supportsObjects &&
                this.sortMode == config.sortMode &&
                (this.format === config.playerFormat || this.format == config.playerFormat) &&
                (this.sortPlaceholder === config.sortPlaceholder || this.sortPlaceholder == config.sortPlaceholder)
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
        var lastConfig: TablistConfig? = null,
        var compiledHeader: Array<Template> = emptyArray(),
        var compiledFooter: Array<Template> = emptyArray(),
        var lastHeaderLines: Array<Component?> = emptyArray(),
        var lastFooterLines: Array<Component?> = emptyArray(),
        var lastBatch: CachedRenderedBatch? = null,
        var pendingResync: MutableSet<UUID>? = null,
        var lastSortTeams: MutableMap<UUID, String>? = null,
    )

    private companion object {
        const val MIN_NAME_CACHE_SIZE = 4096
    }
}
