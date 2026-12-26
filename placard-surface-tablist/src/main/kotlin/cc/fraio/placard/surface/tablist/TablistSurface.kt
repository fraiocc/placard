package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.scoreboard.ScoreNumberFormatParser
import cc.fraio.placard.core.scoreboard.ScoreObjectiveBatchCache
import cc.fraio.placard.core.scoreboard.ScoreboardObjectiveRenderer
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TablistSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "tablist"

    private val states = ConcurrentHashMap<UUID, TabState>()
    private val batchCache = TablistBatchCache(engine, surfaceId = id)
    private val headerFooterRenderer = TabHeaderFooterRenderer(engine)
    private val playerListRenderer = TabPlayerListRenderer(engine, batchCache)
    private val objectiveCache = ScoreObjectiveBatchCache(engine, surfaceId = id)
    private val objectiveRenderer = ScoreboardObjectiveRenderer(engine.packetBackend.scoreboard, OBJECTIVE_NAME, PLAYER_LIST_SLOT)
    private val layoutRenderer = TabLayoutRenderer(engine, surfaceId = id)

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
                headerFooterRenderer.onProfileChange(state.headerFooter)
                state.objective.requestDisplayResync()
                state.lastObjectiveConfig = null
            }
        }
        batchCache.markStale()
        layoutRenderer.onRosterChange()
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
                headerFooterRenderer.clearCache(state.headerFooter)
                state.lastObjectiveConfig = null
            }
        }
    }

    override fun onExternalPlayerListObjectiveConflict(viewer: UUID, pluginHint: String?) {
        objectiveRenderer.onExternalConflict(states[viewer]?.objective, pluginHint, engine.viewers.get(viewer), id)
    }

    override fun onPlayerInfoAdded(viewer: UUID, targets: List<UUID>) {
        val state = states[viewer] ?: return
        val pending = state.pendingResync
        val viewerSession = engine.viewers.get(viewer)
        val layoutActive = state.layoutState?.active == true ||
            (state.layoutState == null && (viewerSession?.activeProfile?.surfaceConfig(id) as? TablistConfig)?.layouts?.isNotEmpty() == true)
        var added = false
        for (target in targets) {
            if (target in TabLayoutRenderer.SLOT_UUID_SET) continue
            if (!layoutActive && engine.viewers.get(target) == null) continue
            if (pending.size >= MAX_PENDING_RESYNC) break
            if (pending.add(target)) {
                added = true
            }
        }
        if (added) {
            viewerSession?.markDirty(id)
        }
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            val created = states.computeIfAbsent(viewer.uuid) { TabState() }
            if (engine.viewers.get(viewer.uuid) !== viewer) {
                states.remove(viewer.uuid, created)
                return
            }
            created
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

            headerFooterRenderer.tick(viewer, config, state.headerFooter, tick)

            val activeLayout = layoutRenderer.selectLayout(viewer, config)
            if (activeLayout != null) {
                objectiveRenderer.removeIfCreated(viewer.uuid, state.objective)
                playerListRenderer.clearForLayout(viewer.uuid, state.playerList)
                val layoutState = state.layoutState ?: TabLayoutRenderer.LayoutViewerState().also { state.layoutState = it }
                layoutRenderer.tick(viewer, config, activeLayout, layoutState, state.pendingResync, tick)
                return
            } else {
                val layoutState = state.layoutState
                if (layoutState != null && layoutState.active) {
                    layoutRenderer.deactivate(viewer, layoutState, restoreListed = true)
                }
            }

            tickObjective(viewer, state, config.objective, tick)
            playerListRenderer.tick(viewer, config, state.playerList, state.pendingResync, tick)
        }
    }

    private fun tickObjective(
        viewer: ViewerSession,
        state: TabState,
        objectiveConfig: TabObjectiveConfig?,
        tick: Long,
    ) {
        if (objectiveConfig == null || !objectiveConfig.condition.evaluate(viewer)) {
            objectiveRenderer.removeIfCreated(viewer.uuid, state.objective)
            return
        }

        if (state.lastObjectiveConfig !== objectiveConfig) {
            state.lastObjectiveConfig = objectiveConfig
            state.compiledObjectiveValue = engine.templates.compile(objectiveConfig.value)
            val parsedFormat = ScoreNumberFormatParser.parse(objectiveConfig.numberFormat, engine.templates)
            state.staticObjectiveFormat = parsedFormat.staticFormat
            state.fixedObjectiveFormatTemplate = parsedFormat.fixedTemplate
        }

        val compiledValue = state.compiledObjectiveValue ?: return
        val supportsNumberFormat = viewer.capabilities.supportsNumberFormat
        val objectiveFormat = if (!supportsNumberFormat) {
            ScoreNumberFormat.Default
        } else {
            state.staticObjectiveFormat ?: ScoreNumberFormat.Default
        }

        objectiveRenderer.ensureObjective(
            viewerUuid = viewer.uuid,
            state = state.objective,
            title = Component.empty(),
            objectiveFormat = objectiveFormat,
            renderType = objectiveConfig.renderType,
        )

        val batch = objectiveCache.getBatch(
            viewer = viewer,
            valueSpec = objectiveConfig.value,
            numberFormatSpec = objectiveConfig.numberFormat,
            compiledValue = compiledValue,
            staticFormat = state.staticObjectiveFormat,
            fixedFormatTemplate = state.fixedObjectiveFormatTemplate,
            supportsObjects = viewer.capabilities.supportsObjectComponents,
            supportsNumberFormat = supportsNumberFormat,
            tick = tick,
        )
        objectiveRenderer.applyBatch(viewer.uuid, state.objective, batch)
    }

    private fun clearViewerState(viewer: ViewerSession, state: TabState, restoreListed: Boolean = true) {
        headerFooterRenderer.clear(viewer.uuid, state.headerFooter)
        playerListRenderer.clear(viewer, state.playerList, state.pendingResync)
        state.layoutState?.let { layoutRenderer.deactivate(viewer, it, restoreListed = restoreListed) }
        objectiveRenderer.removeIfCreated(viewer.uuid, state.objective)
        state.lastObjectiveConfig = null
    }

    private class TabState(
        val headerFooter: TabHeaderFooterRenderer.ViewerState = TabHeaderFooterRenderer.ViewerState(),
        val playerList: TabPlayerListRenderer.ViewerState = TabPlayerListRenderer.ViewerState(),
        val pendingResync: ConcurrentHashMap.KeySetView<UUID, Boolean> = ConcurrentHashMap.newKeySet(4),
        @Volatile var layoutState: TabLayoutRenderer.LayoutViewerState? = null,
        val objective: ScoreboardObjectiveRenderer.ViewerState = ScoreboardObjectiveRenderer.ViewerState(),
        var lastObjectiveConfig: TabObjectiveConfig? = null,
        var compiledObjectiveValue: Template? = null,
        var staticObjectiveFormat: ScoreNumberFormat? = null,
        var fixedObjectiveFormatTemplate: Template? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_tab"
        const val PLAYER_LIST_SLOT = 0
        const val MAX_PENDING_RESYNC = 512
    }
}
