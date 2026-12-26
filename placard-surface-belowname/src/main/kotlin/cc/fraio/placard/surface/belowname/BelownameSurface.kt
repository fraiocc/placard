package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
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

class BelownameSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "belowname"

    private val states = ConcurrentHashMap<UUID, BelownameState>()
    private val batchCache = ScoreObjectiveBatchCache(engine, id)
    private val renderer = ScoreboardObjectiveRenderer(engine.packetBackend.scoreboard, OBJECTIVE_NAME, BELOW_NAME_SLOT)

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { BelownameState() }
        batchCache.markStale()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        batchCache.markStale()
        if (state != null) {
            synchronized(state) {
                renderer.removeIfCreated(viewer.uuid, state.objective)
            }
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.objective.requestDisplayResync()
                state.lastConfig = null
                state.objective.lastTitle = null
            }
        }
        viewer.markDirty(id)
    }

    override fun onExternalBelowNameConflict(viewer: UUID, pluginHint: String?) {
        renderer.onExternalConflict(
            state = states[viewer]?.objective,
            pluginHint = pluginHint,
            viewer = engine.viewers.get(viewer),
            surfaceId = id,
        )
    }

    fun clearCaches() {
        batchCache.invalidate()
        for (state in states.values) {
            synchronized(state) {
                state.lastConfig = null
            }
        }
    }

    fun cleanupAll() {
        val snapshot = ArrayList(states.entries)
        states.clear()
        for ((uuid, state) in snapshot) {
            synchronized(state) {
                renderer.removeIfCreated(uuid, state.objective)
            }
        }
        batchCache.invalidate()
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            states.computeIfAbsent(viewer.uuid) { BelownameState() }
        }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                renderer.removeIfCreated(viewer.uuid, state.objective)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? BelownameConfig
            if (config == null || !config.condition.evaluate(viewer)) {
                renderer.removeIfCreated(viewer.uuid, state.objective)
                return
            }

            if (state.lastConfig !== config) {
                state.lastConfig = config
                state.objective.lastTitle = null
                state.compiledText = engine.templates.compile(config.text)
                state.compiledNumber = engine.templates.compile(config.number)
                val parsedFormat = ScoreNumberFormatParser.parse(config.numberFormat, engine.templates)
                state.staticNumberFormat = parsedFormat.staticFormat
                state.fixedFormatTemplate = parsedFormat.fixedTemplate
            }

            val compiledText = state.compiledText ?: return
            val compiledNumber = state.compiledNumber ?: return
            val tick = engine.currentTick()
            val supportsNumberFormat = viewer.capabilities.supportsNumberFormat
            val useFixedDisplay = supportsNumberFormat && state.fixedFormatTemplate != null
            val renderedTitle = if (useFixedDisplay) {
                Component.empty()
            } else {
                state.objective.lastTitle?.takeIf { state.objective.created && compiledText.isStatic }
                    ?: compiledText.render(RenderContext(viewer, tick))
            }
            val objectiveFormat = if (!supportsNumberFormat) {
                ScoreNumberFormat.Default
            } else {
                state.staticNumberFormat ?: ScoreNumberFormat.Default
            }

            renderer.ensureObjective(viewer.uuid, state.objective, renderedTitle, objectiveFormat)

            val batch = batchCache.getBatch(
                viewer = viewer,
                valueSpec = config.number,
                numberFormatSpec = config.numberFormat,
                compiledValue = compiledNumber,
                staticFormat = state.staticNumberFormat,
                fixedFormatTemplate = state.fixedFormatTemplate,
                supportsObjects = viewer.capabilities.supportsObjectComponents,
                supportsNumberFormat = supportsNumberFormat,
                tick = tick,
            )
            renderer.applyBatch(viewer.uuid, state.objective, batch)
        }
    }

    private class BelownameState(
        val objective: ScoreboardObjectiveRenderer.ViewerState = ScoreboardObjectiveRenderer.ViewerState(),
        var lastConfig: BelownameConfig? = null,
        var compiledText: Template? = null,
        var compiledNumber: Template? = null,
        var staticNumberFormat: ScoreNumberFormat? = null,
        var fixedFormatTemplate: Template? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_bn"
        const val BELOW_NAME_SLOT = 2
    }
}
