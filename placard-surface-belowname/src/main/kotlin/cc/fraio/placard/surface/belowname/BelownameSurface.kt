package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class BelownameSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "belowname"

    private val states = ConcurrentHashMap<UUID, BelownameState>()
    private val batchCache = BelownameBatchCache(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { BelownameState() }
        batchCache.markStale()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        batchCache.markStale()
        if (state != null) {
            synchronized(state) {
                removeIfCreated(viewer, state)
            }
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.needsDisplayResync = true
                state.lastConfig = null
                state.lastTitle = null
            }
        }
        viewer.markDirty(id)
    }

    override fun onExternalBelowNameConflict(viewer: UUID, pluginHint: String?) {
        if (pluginHint == OBJECTIVE_NAME) return
        var resync = false
        states[viewer]?.let { state ->
            synchronized(state) {
                if (state.created) {
                    state.needsDisplayResync = true
                    resync = true
                }
            }
        }
        if (resync) {
            engine.viewers.get(viewer)?.markDirty(id)
        }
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
        for ((uuid, state) in states) {
            val viewer = engine.viewers.get(uuid)
            synchronized(state) {
                if (viewer != null) {
                    removeIfCreated(viewer, state)
                } else {
                    state.created = false
                    state.lastBatch = null
                }
            }
        }
        states.clear()
        batchCache.invalidate()
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            states.computeIfAbsent(viewer.uuid) { BelownameState() }
        }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                removeIfCreated(viewer, state)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? BelownameConfig
            if (config == null || !config.condition.evaluate(viewer)) {
                removeIfCreated(viewer, state)
                return
            }

            if (state.lastConfig !== config) {
                state.lastConfig = config
                state.lastTitle = null
                state.compiledText = engine.templates.compile(config.text)
                state.compiledNumber = engine.templates.compile(config.number)
                val trimmedFormat = config.numberFormat.trim()
                if (trimmedFormat.startsWith("fixed:", ignoreCase = true)) {
                    state.staticNumberFormat = null
                    state.fixedFormatTemplate = engine.templates.compile(trimmedFormat.substringAfter(':'))
                } else {
                    state.fixedFormatTemplate = null
                    state.staticNumberFormat = when {
                        trimmedFormat.equals("blank", ignoreCase = true) -> ScoreNumberFormat.Blank
                        else -> ScoreNumberFormat.Default
                    }
                }
            }

            val compiledText = state.compiledText ?: return
            val compiledNumber = state.compiledNumber ?: return
            val tick = engine.currentTick()
            val renderedTitle = state.lastTitle?.takeIf { state.created && compiledText.isStatic }
                ?: compiledText.render(RenderContext(viewer, tick))
            val supportsNumberFormat = viewer.capabilities.supportsNumberFormat
            val objectiveFormat = if (!supportsNumberFormat) {
                ScoreNumberFormat.Default
            } else {
                state.staticNumberFormat ?: ScoreNumberFormat.Default
            }

            if (!state.created) {
                engine.packetBackend.scoreboard.sendObjective(
                    viewer.uuid,
                    ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.CREATE, renderedTitle, objectiveFormat),
                )
                engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, BELOW_NAME_SLOT)
                state.created = true
                state.needsDisplayResync = false
                state.lastTitle = renderedTitle
                state.lastObjectiveFormat = objectiveFormat
            } else {
                val titleChanged = state.lastTitle !== renderedTitle && state.lastTitle != renderedTitle
                if (titleChanged || state.lastObjectiveFormat != objectiveFormat) {
                    state.lastTitle = renderedTitle
                    state.lastObjectiveFormat = objectiveFormat
                    engine.packetBackend.scoreboard.sendObjective(
                        viewer.uuid,
                        ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.UPDATE, renderedTitle, objectiveFormat),
                    )
                }
                if (state.needsDisplayResync) {
                    state.needsDisplayResync = false
                    engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, BELOW_NAME_SLOT)
                }
            }

            val batch = batchCache.getBatch(
                viewer = viewer,
                config = config,
                compiledNumber = compiledNumber,
                staticFormat = state.staticNumberFormat,
                fixedFormatTemplate = state.fixedFormatTemplate,
                supportsObjects = viewer.capabilities.supportsObjectComponents,
                supportsNumberFormat = supportsNumberFormat,
                tick = tick,
            )
            val prevBatch = state.lastBatch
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
                state.lastBatch = batch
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

            state.lastBatch = batch
        }
    }

    private fun removeIfCreated(viewer: ViewerSession, state: BelownameState) {
        if (!state.created) return
        state.created = false
        state.needsDisplayResync = false
        state.lastTitle = null
        state.lastObjectiveFormat = null
        state.lastBatch = null
        engine.packetBackend.scoreboard.sendObjective(
            viewer.uuid,
            ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
        )
    }

    private class BelownameState(
        var created: Boolean = false,
        var needsDisplayResync: Boolean = false,
        var lastTitle: Component? = null,
        var lastObjectiveFormat: ScoreNumberFormat? = null,
        var lastConfig: BelownameConfig? = null,
        var compiledText: Template? = null,
        var compiledNumber: Template? = null,
        var staticNumberFormat: ScoreNumberFormat? = null,
        var fixedFormatTemplate: Template? = null,
        var lastBatch: CachedBelownameBatch? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_bn"
        const val BELOW_NAME_SLOT = 2
    }
}
