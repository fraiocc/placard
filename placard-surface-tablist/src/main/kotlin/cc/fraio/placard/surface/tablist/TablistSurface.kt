package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveRenderType
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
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
    private val objectiveCache = TabObjectiveBatchCache(engine)
    private val layoutRenderer = TabLayoutRenderer(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { TabState() }
        batchCache.markStale()
        objectiveCache.markStale()
        layoutRenderer.onRosterChange()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        batchCache.onViewerQuit(viewer.uuid)
        objectiveCache.markStale()
        layoutRenderer.onRosterChange()
        if (state != null) {
            synchronized(state) {
                clearViewerState(viewer, state, restoreListed = false)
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
                state.objectiveNeedsDisplayResync = true
                state.lastObjectiveConfig = null
            }
        }
        batchCache.invalidateBatches()
        viewer.markDirty(id)
    }

    fun cleanupAll() {
        for ((uuid, state) in states) {
            val viewer = engine.viewers.get(uuid)
            synchronized(state) {
                if (viewer != null) {
                    clearViewerState(viewer, state)
                }
            }
        }
        states.clear()
        clearCaches()
    }

    fun clearCaches() {
        batchCache.clearAll()
        objectiveCache.invalidate()
        layoutRenderer.clearCaches()
        for (state in states.values) {
            synchronized(state) {
                state.lastConfig = null
                state.lastObjectiveConfig = null
            }
        }
    }

    override fun onExternalPlayerListObjectiveConflict(viewer: UUID, pluginHint: String?) {
        if (pluginHint == OBJECTIVE_NAME) return
        var resync = false
        states[viewer]?.let { state ->
            synchronized(state) {
                if (state.objectiveCreated) {
                    state.objectiveNeedsDisplayResync = true
                    resync = true
                }
            }
        }
        if (resync) {
            engine.viewers.get(viewer)?.markDirty(id)
        }
    }

    override fun onPlayerInfoAdded(viewer: UUID, targets: List<UUID>) {
        val state = states[viewer] ?: return
        val pending = state.pendingResync
        val layoutActive = state.layoutState?.active == true
        for (target in targets) {
            if (target in TabLayoutRenderer.SLOT_UUID_SET) continue
            if (!layoutActive && engine.viewers.get(target) == null) continue
            if (pending.size >= MAX_PENDING_RESYNC) break
            pending.add(target)
        }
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
            var ctx: RenderContext? = null

            if (state.lastConfig !== config) {
                state.lastConfig = config
                val compiled = config.compiledHeaderFooter(engine.templates)
                state.compiledHeader = compiled.header
                state.compiledFooter = compiled.footer
                state.lastHeaderLines = arrayOfNulls(compiled.header.size)
                state.lastFooterLines = arrayOfNulls(compiled.footer.size)
                state.lastHeader = null
                state.lastFooter = null
            }

            val nextHeader = renderLinesIfChanged(state.compiledHeader, state.lastHeaderLines, state.lastHeader) {
                ctx ?: RenderContext(viewer, tick).also { ctx = it }
            }
            val nextFooter = renderLinesIfChanged(state.compiledFooter, state.lastFooterLines, state.lastFooter) {
                ctx ?: RenderContext(viewer, tick).also { ctx = it }
            }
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

            tickObjective(viewer, state, config.objective, tick)

            val activeLayout = layoutRenderer.selectLayout(viewer, config)
            if (activeLayout != null) {
                if (state.lastBatch != null) {
                    state.lastBatch = null
                    clearSortTeams(viewer, state)
                }
                val layoutState = state.layoutState ?: TabLayoutRenderer.LayoutViewerState().also { state.layoutState = it }
                layoutRenderer.tick(viewer, config, activeLayout, layoutState, state.pendingResync, tick)
                return
            } else {
                val layoutState = state.layoutState
                if (layoutState != null && layoutState.active) {
                    layoutRenderer.deactivate(viewer, layoutState, restoreListed = true)
                }
            }

            if (!config.hasPlayerFormat && config.sortMode == TabSortMode.NONE) {
                state.lastBatch = null
                state.pendingResync.clear()
                return
            }

            val supportsObjects = viewer.capabilities.supportsObjectComponents
            val batch = batchCache.getRenderedBatch(viewer, config, supportsObjects, tick)
            val prevBatch = state.lastBatch
            val pending = state.pendingResync

            if (prevBatch === batch && pending.isEmpty()) {
                return
            }

            if (prevBatch === batch && pending.isNotEmpty()) {
                val hasFormat = batch.names.isNotEmpty()
                val sendOrder = config.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
                if (!hasFormat && !sendOrder) {
                    pending.clear()
                    return
                }
                val resyncUpdates = ArrayList<TabPlayerUpdate>(pending.size)
                val total = batch.entries.size
                val iter = pending.iterator()
                while (iter.hasNext()) {
                    val targetUuid = iter.next()
                    iter.remove()
                    val idx = batch.indexByUuid[targetUuid] ?: continue
                    resyncUpdates += TabPlayerUpdate(
                        target = targetUuid,
                        displayName = if (hasFormat) batch.names[idx] else null,
                        updateDisplayName = hasFormat,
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
            val nametagOwnsTeams = viewer.isSurfaceEnabled("nametag") && viewer.activeProfile?.surfaceConfig("nametag") != null
            val useLegacySortTeams = config.sortMode != TabSortMode.NONE && !viewer.capabilities.supportsListOrder && !nametagOwnsTeams
            if (!useLegacySortTeams) {
                clearSortTeams(viewer, state)
            }

            if (prevBatch == null && !useLegacySortTeams) {
                val full = batch.fullUpdates(useListOrder)
                if (full.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, full)
                }
                pending.clear()
                state.lastBatch = batch
                return
            }

            if (prevBatch != null && prevBatch.id == batch.prevBatchId && pending.isEmpty() && !useLegacySortTeams) {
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
            var legacyTeamCreates: ArrayList<Pair<String, String>>? = null

            val hasFormat = names.isNotEmpty()
            val prevHasFormat = prevBatch != null && prevBatch.names.isNotEmpty()
            for (i in entries.indices) {
                val target = entries[i]
                val displayName = if (hasFormat) names[i] else null
                val forced = pending.remove(target.uuid)
                val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
                val prevName = if (prevHasFormat && prevIdx != null) prevBatch.names[prevIdx] else null
                val nameChanged = hasFormat && (forced || prevName == null || (prevName !== displayName && prevName != displayName))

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
                        if (legacyTeamCreates == null) legacyTeamCreates = ArrayList(4)
                        legacyTeamCreates.add(teamName to target.name)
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

            pruneOfflineSortTeams(viewer, state, batch)
            if (legacyTeamCreates != null) {
                for ((teamName, playerName) in legacyTeamCreates) {
                    engine.packetBackend.scoreboard.sendTeam(
                        viewer.uuid,
                        TeamSpec(
                            name = teamName,
                            action = TeamAction.CREATE,
                            entries = listOf(playerName),
                        ),
                    )
                }
            }

            if (updates.isNotEmpty()) {
                engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, updates)
            }

            pending.clear()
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
        ctxProvider: () -> RenderContext,
    ): Component? {
        if (templates.isEmpty()) {
            return if (lastJoined == null) Component.empty() else null
        }
        if (templates.size == 1) {
            if (lastJoined != null && templates[0].isStatic && lastLines[0] != null) return null
            val rendered = templates[0].render(ctxProvider())
            if (lastJoined != null && (lastLines[0] === rendered || lastLines[0] == rendered)) return null
            lastLines[0] = rendered
            return rendered
        }
        var changed = lastJoined == null
        for (i in templates.indices) {
            if (lastJoined != null && templates[i].isStatic && lastLines[i] != null) continue
            val rendered = templates[i].render(ctxProvider())
            if (lastLines[i] !== rendered && lastLines[i] != rendered) {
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

    private fun tickObjective(
        viewer: ViewerSession,
        state: TabState,
        objectiveConfig: TabObjectiveConfig?,
        tick: Long,
    ) {
        if (objectiveConfig == null || !objectiveConfig.condition.evaluate(viewer)) {
            removeObjectiveIfCreated(viewer, state)
            return
        }

        if (state.lastObjectiveConfig !== objectiveConfig) {
            state.lastObjectiveConfig = objectiveConfig
            state.compiledObjectiveValue = engine.templates.compile(objectiveConfig.value)
            val trimmedFormat = objectiveConfig.numberFormat.trim()
            if (trimmedFormat.startsWith("fixed:", ignoreCase = true)) {
                state.staticObjectiveFormat = null
                state.fixedObjectiveFormatTemplate = engine.templates.compile(trimmedFormat.substringAfter(':'))
            } else {
                state.fixedObjectiveFormatTemplate = null
                state.staticObjectiveFormat = when {
                    trimmedFormat.equals("blank", ignoreCase = true) -> ScoreNumberFormat.Blank
                    else -> ScoreNumberFormat.Default
                }
            }
        }

        val compiledValue = state.compiledObjectiveValue ?: return
        val supportsNumberFormat = viewer.capabilities.supportsNumberFormat
        val objectiveFormat = if (!supportsNumberFormat) {
            ScoreNumberFormat.Default
        } else {
            state.staticObjectiveFormat ?: ScoreNumberFormat.Default
        }
        val renderType = objectiveConfig.renderType

        if (!state.objectiveCreated) {
            engine.packetBackend.scoreboard.sendObjective(
                viewer.uuid,
                ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.CREATE, Component.empty(), objectiveFormat, renderType),
            )
            engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, PLAYER_LIST_SLOT)
            state.objectiveCreated = true
            state.objectiveNeedsDisplayResync = false
            state.lastObjectiveFormat = objectiveFormat
            state.lastObjectiveRenderType = renderType
        } else {
            if (state.lastObjectiveFormat != objectiveFormat || state.lastObjectiveRenderType != renderType) {
                state.lastObjectiveFormat = objectiveFormat
                state.lastObjectiveRenderType = renderType
                engine.packetBackend.scoreboard.sendObjective(
                    viewer.uuid,
                    ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.UPDATE, Component.empty(), objectiveFormat, renderType),
                )
            }
            if (state.objectiveNeedsDisplayResync) {
                state.objectiveNeedsDisplayResync = false
                engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, PLAYER_LIST_SLOT)
            }
        }

        val batch = objectiveCache.getBatch(
            viewer = viewer,
            config = objectiveConfig,
            compiledValue = compiledValue,
            staticFormat = state.staticObjectiveFormat,
            fixedFormatTemplate = state.fixedObjectiveFormatTemplate,
            supportsObjects = viewer.capabilities.supportsObjectComponents,
            supportsNumberFormat = supportsNumberFormat,
            tick = tick,
        )
        val prevBatch = state.lastObjectiveBatch
        if (prevBatch === batch) return

        if (prevBatch != null && prevBatch.id == batch.prevBatchId && batch.deltaScores != null) {
            for (delta in batch.deltaScores) {
                engine.packetBackend.scoreboard.sendScore(
                    viewer.uuid,
                    ScoreSpec(
                        objective = OBJECTIVE_NAME,
                        entry = delta.entry,
                        score = delta.score,
                        displayName = null,
                        numberFormat = delta.format,
                    ),
                )
            }
            batch.removedFromPrev?.forEach { removedName ->
                engine.packetBackend.scoreboard.resetScore(viewer.uuid, OBJECTIVE_NAME, removedName)
            }
            state.lastObjectiveBatch = batch
            return
        }

        for (i in batch.entries.indices) {
            val target = batch.entries[i]
            val score = batch.scores[i]
            val format = batch.formats[i]
            val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
            val changed = prevIdx == null ||
                prevBatch.scores[prevIdx] != score ||
                (prevBatch.formats[prevIdx] !== format && prevBatch.formats[prevIdx] != format)
            if (changed) {
                engine.packetBackend.scoreboard.sendScore(
                    viewer.uuid,
                    ScoreSpec(
                        objective = OBJECTIVE_NAME,
                        entry = target.name,
                        score = score,
                        displayName = null,
                        numberFormat = format,
                    ),
                )
            }
        }

        if (prevBatch != null) {
            for (prevTarget in prevBatch.entries) {
                if (prevTarget.uuid !in batch.indexByUuid) {
                    engine.packetBackend.scoreboard.resetScore(viewer.uuid, OBJECTIVE_NAME, prevTarget.name)
                }
            }
        }

        state.lastObjectiveBatch = batch
    }

    private fun removeObjectiveIfCreated(viewer: ViewerSession, state: TabState) {
        if (!state.objectiveCreated) return
        state.objectiveCreated = false
        state.objectiveNeedsDisplayResync = false
        state.lastObjectiveFormat = null
        state.lastObjectiveRenderType = null
        state.lastObjectiveBatch = null
        engine.packetBackend.scoreboard.sendObjective(
            viewer.uuid,
            ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
        )
    }

    private fun clearViewerState(viewer: ViewerSession, state: TabState, restoreListed: Boolean = true) {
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
        state.pendingResync.clear()
        clearSortTeams(viewer, state)
        state.layoutState?.let { layoutRenderer.deactivate(viewer, it, restoreListed = restoreListed) }
        removeObjectiveIfCreated(viewer, state)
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
        val pendingResync: ConcurrentHashMap.KeySetView<UUID, Boolean> = ConcurrentHashMap.newKeySet(4),
        var lastSortTeams: MutableMap<UUID, String>? = null,
        @Volatile var layoutState: TabLayoutRenderer.LayoutViewerState? = null,
        var objectiveCreated: Boolean = false,
        var objectiveNeedsDisplayResync: Boolean = false,
        var lastObjectiveFormat: ScoreNumberFormat? = null,
        var lastObjectiveRenderType: ObjectiveRenderType? = null,
        var lastObjectiveConfig: TabObjectiveConfig? = null,
        var compiledObjectiveValue: Template? = null,
        var staticObjectiveFormat: ScoreNumberFormat? = null,
        var fixedObjectiveFormatTemplate: Template? = null,
        var lastObjectiveBatch: CachedTabObjectiveBatch? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_tab"
        const val PLAYER_LIST_SLOT = 0
        const val MAX_PENDING_RESYNC = 512
    }
}
